import io
import json
import sys
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

import targets
from targets import DESCRIPTORS, TARGETS, asset_name, release_plan, validate_artifact


VERSION = "3.1.0"
BETA = "3.1.0-Beta.1"



def fixture(root, branch, *, version=VERSION, descriptor_version=None, descriptor_minecraft=None,
            bytecode_java=None, foreign_descriptor=None):
    minecraft, platform, java = TARGETS[branch]
    descriptor_minecraft = descriptor_minecraft or minecraft
    descriptor_version = descriptor_version or version
    props = {"minecraft_version": minecraft, "mod_version": version, "mod_id": "fireflymc"}
    metadata = {"version": version, "platform": platform, "toolchain": java, "compiler": java, "runnerJava": java,
                "properties": props}
    name = f"fireflymc-{version}.jar" if platform == "neoforge" else f"FireflyMC-{branch}-{version}.jar"
    metadata["jar"] = f"build/libs/{name}"
    jar = root / metadata["jar"]
    jar.parent.mkdir(parents=True, exist_ok=True)
    with ZipFile(jar, "w") as archive:
        if platform == "neoforge":
            props["neo_version"] = metadata["neoForgeVersion"] = "21.1.264"
            content = f'''modLoader="javafml"
[[mods]]
modId="fireflymc"
version="{descriptor_version}"
[[dependencies.fireflymc]]
modId="neoforge"
type="required"
versionRange="[21.1.264,)"
[[dependencies.fireflymc]]
modId="minecraft"
type="required"
versionRange="[{descriptor_minecraft}]"
'''
            for entry in ("NOTICE.md", "licenses/jlayer-LGPL-2.1.txt", "licenses/jsoup-MIT.txt"):
                archive.writestr(entry, "test")
        elif platform == "fabric":
            loader = props["loader_version"] = "0.20.1"
            api = props["fabric_api_version"] = f"0.169.0+{minecraft}"
            metadata["dependencies"] = [["com.mojang", "minecraft", minecraft], ["net.fabricmc", "fabric-loader", loader],
                                        ["net.fabricmc.fabric-api", "fabric-api", api]]
            content = json.dumps({"id": "fireflymc", "version": descriptor_version,
                                  "depends": {"minecraft": descriptor_minecraft, "fabricloader": f">={loader}",
                                              "fabric-api": f">={api}", "java": f">={java}"},
                                  "entrypoints": {"main": ["firefly520.fireflymc.FireflyMCMod"],
                                                  "client": ["firefly520.fireflymc.FireflyMCMod"]}})
        else:
            channel = "ALPHA" if minecraft == "26.4" else "STABLE"
            props["paper_branch"] = branch
            props["paper_channel"] = channel
            api = props["paper_api_version"] = metadata["paperApiVersion"] = f"{minecraft}.build.61-{channel.lower()}"
            content = f"name: FireflyMC\nversion: '{descriptor_version}'\napi-version: '{descriptor_minecraft}'\nmain: firefly520.fireflymc.FireflyMCMod\n"
            archive.writestr("META-INF/MANIFEST.MF", f"Minecraft-Version: {minecraft}\nPaper-API-Version: {api}\nPaper-Channel: {channel}\n")
        archive.writestr(DESCRIPTORS[platform], content)
        if foreign_descriptor:
            archive.writestr(foreign_descriptor, "unexpected platform")
        archive.writestr("firefly520/fireflymc/FireflyMCMod.class", b"\xca\xfe\xba\xbe\x00\x00" + ((bytecode_java or java) + 44).to_bytes(2, "big"))
    return metadata


class TargetPolicyTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def test_five_targets_share_one_tag_and_produce_unique_asset_names(self):
        for version in (VERSION, BETA):
            assets = set()
            for branch in TARGETS:
                with self.subTest(branch=branch, version=version):
                    metadata = fixture(self.root, branch, version=version)
                    jar = validate_artifact(branch, metadata, self.root, expected_version=version)
                    self.assertEqual(release_plan(version), {"tag": f"v{version}", "preview": version == BETA})
                    self.assertNotEqual(jar.name, asset_name(branch, version))
                    assets.add(asset_name(branch, version))
            self.assertEqual(len(assets), 5)

    def test_reject_unsupported_branch_wrong_gradle_metadata_and_invalid_version(self):
        metadata = fixture(self.root, "26.4-paper")
        with self.assertRaisesRegex(ValueError, "Unsupported"):
            validate_artifact("main", metadata, self.root)
        with self.assertRaisesRegex(ValueError, "Expected Minecraft 26.3"):
            validate_artifact("26.3-paper", metadata, self.root)
        for key, value, error in (("compiler", 21, "Java 25"), ("platform", "fabric", "Expected paper"),
                                  ("jar", "build/libs/dev.jar", "production archive"), ("version", "3.1.1", "project version")):
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, error):
                validate_artifact("26.4-paper", {**metadata, key: value}, self.root)
        metadata["properties"]["paper_channel"] = "STABLE"
        with self.assertRaisesRegex(ValueError, "channel mismatch"):
            validate_artifact("26.4-paper", metadata, self.root)
        for version in ("v3.1.0", "3.1.0\nlatest=true", "3.1.0-beta\n", "03.1.0", "3.01.0-Beta.1",
                        "3.1.0-Beta.01", "3.1.0-Beta..1", "3.1.0-", "3.1.0-beta/1", "3.1.0+build"):
            with self.subTest(version=version), self.assertRaisesRegex(ValueError, "Invalid release version"):
                release_plan(version)

    def test_reject_wrong_descriptor_bytecode_or_frozen_version_for_every_platform(self):
        for branch in TARGETS:
            foreign_descriptor = "fabric.mod.json" if branch.endswith("-paper") else "plugin.yml"
            for changes, error in (({"descriptor_minecraft": "9.9"}, "mismatch"),
                                   ({"descriptor_version": "2.0.0"}, "version"),
                                   ({"bytecode_java": 17}, "not compiled"),
                                   ({"foreign_descriptor": foreign_descriptor}, "exactly the target platform descriptor")):
                with self.subTest(branch=branch, changes=changes), self.assertRaisesRegex(ValueError, error):
                    validate_artifact(branch, fixture(self.root, branch, **changes), self.root)
            with self.assertRaisesRegex(ValueError, "frozen version"):
                validate_artifact(branch, fixture(self.root, branch, version=BETA), self.root, expected_version=VERSION)

    def test_stage_preserves_jar_bytes_and_public_name(self):
        for branch in TARGETS:
            with self.subTest(branch=branch):
                metadata = fixture(self.root, branch, version=BETA)
                built = validate_artifact(branch, metadata, self.root)
                metadata_path = self.root / "build/firefly-release/metadata.json"
                metadata_path.parent.mkdir(exist_ok=True)
                metadata_path.write_text(json.dumps(metadata), encoding="utf-8")
                stage = self.root / branch
                asset = stage / asset_name(branch, BETA)
                content = built.read_bytes()
                argv = ["targets.py", branch, "--root", str(self.root), "--stage", str(stage)]
                with patch.object(sys, "argv", argv), redirect_stdout(io.StringIO()) as staged:
                    targets.main()
                self.assertIn(f"asset={asset.name}", staged.getvalue())
                self.assertEqual([item.name for item in stage.iterdir()], [asset.name])
                self.assertEqual(asset.read_bytes(), content)


if __name__ == "__main__":
    unittest.main()
