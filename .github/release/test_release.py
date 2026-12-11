import hashlib
import io
import json
import subprocess
import sys
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

import publish
import targets
from targets import DESCRIPTORS, TARGETS, release_plan, validate_artifact


VERSION = "3.1.0"
BETA = "3.1.0-Beta.1"
SHA = "a" * 40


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
            content = f"version: '{descriptor_version}'\napi-version: '{descriptor_minecraft}'\nmain: firefly520.fireflymc.FireflyMCMod\n"
            archive.writestr("META-INF/MANIFEST.MF", f"Minecraft-Version: {minecraft}\nPaper-API-Version: {api}\nPaper-Channel: {channel}\n")
        archive.writestr(DESCRIPTORS[platform], content)
        if foreign_descriptor:
            archive.writestr(foreign_descriptor, "unexpected platform")
        archive.writestr("firefly520/fireflymc/FireflyMCMod.class", b"\xca\xfe\xba\xbe\x00\x00" + ((bytecode_java or java) + 44).to_bytes(2, "big"))
    return metadata


class ReleasePolicyTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def test_five_targets_produce_unique_tag_and_asset_names(self):
        for version in (VERSION, BETA):
            tags, assets = set(), set()
            for branch in TARGETS:
                with self.subTest(branch=branch, version=version):
                    metadata = fixture(self.root, branch, version=version)
                    plan, jar = validate_artifact(branch, metadata, self.root)
                    neoforge = branch == "1.21.1-neoforge"
                    self.assertEqual(plan, {
                        "tag": f"v{version}" if neoforge else f"{branch}-v{version}",
                        "asset": f"fireflymc-{branch}-{version}.jar",
                        "preview": not neoforge or version == BETA,
                    })
                    self.assertTrue(jar.is_file())
                    self.assertNotEqual(jar.name, plan["asset"])
                    with self.assertRaisesRegex(ValueError, "production archive"):
                        validate_artifact(branch, {**metadata, "jar": f"build/libs/{plan['asset']}"}, self.root)
                    tags.add(plan["tag"])
                    assets.add(plan["asset"])
            self.assertEqual(len(tags), 5)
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
                        "3.1.0-Beta.01", "3.1.0-Beta..1", "3.1.0-", "3.1.0-beta/1", "3.1.0+build",
                        "3.1.0-Beta.1+build"):
            with self.subTest(version=version), self.assertRaisesRegex(ValueError, "Invalid release version"):
                release_plan("1.21.1-neoforge", version)

    def test_neoforge_prerelease_preserves_case_and_requires_matching_descriptor(self):
        branch = "1.21.1-neoforge"
        plan, jar = validate_artifact(branch, fixture(self.root, branch, version=BETA), self.root)
        self.assertEqual(plan, {"tag": "v3.1.0-Beta.1", "asset": "fireflymc-1.21.1-neoforge-3.1.0-Beta.1.jar", "preview": True})
        self.assertEqual(jar.name, "fireflymc-3.1.0-Beta.1.jar")
        for version in ("3.1.0-alpha", "3.1.0-0.3.z.01rc", "3.1.0-x-y.--"):
            with self.subTest(version=version):
                self.assertTrue(release_plan(branch, version)["preview"])
        with self.assertRaisesRegex(ValueError, "descriptor version"):
            validate_artifact(branch, fixture(self.root, branch, version=BETA, descriptor_version=VERSION), self.root)

    def test_fabric_and_paper_keep_legacy_preview_version_policy(self):
        version = "03.1.0-beta.01"
        for branch in TARGETS.keys() - {"1.21.1-neoforge"}:
            with self.subTest(branch=branch):
                self.assertEqual(release_plan(branch, version), {
                    "tag": f"{branch}-v{version}", "asset": f"fireflymc-{branch}-{version}.jar", "preview": True,
                })

    def test_reject_wrong_descriptor_or_bytecode_for_every_platform(self):
        for branch in TARGETS:
            with self.subTest(branch=branch):
                foreign_descriptor = "fabric.mod.json" if branch.endswith("-paper") else "plugin.yml"
                for changes, error in (({"descriptor_minecraft": "9.9"}, "mismatch"),
                                       ({"bytecode_java": 17}, "not compiled"),
                                       ({"foreign_descriptor": foreign_descriptor}, "exactly the target platform descriptor")):
                    with self.assertRaisesRegex(ValueError, error):
                        validate_artifact(branch, fixture(self.root, branch, **changes), self.root)

    def test_new_release_sets_target_and_keeps_previews_out_of_latest(self):
        cases = [(branch, version) for branch in TARGETS for version in (VERSION, BETA)]
        for branch, version in cases:
            with self.subTest(branch=branch, version=version):
                plan = release_plan(branch, version)
                asset = self.root / plan["asset"]
                asset.write_bytes(b"validated jar")
                with patch.object(publish, "gh", return_value=None) as gh, patch.object(
                    publish.subprocess, "run", return_value=subprocess.CompletedProcess([], 1, stdout=""),
                ):
                    publish.publish("owner/repo", branch, version, SHA, self.root, None)
                command = gh.call_args.args
                self.assertEqual(command[:4], ("release", "create", plan["tag"], str(asset)))
                self.assertEqual(command[4:6], ("--target", SHA))
                self.assertEqual("--latest" in command, not plan["preview"])
                self.assertEqual("--latest=false" in command, plan["preview"])
                self.assertEqual("--prerelease" in command, plan["preview"])

    def test_existing_preview_preserves_its_channel_and_other_assets(self):
        for branch, version in (("26.4-paper", VERSION), ("1.21.1-neoforge", BETA)):
            with self.subTest(branch=branch):
                plan = release_plan(branch, version)
                (self.root / plan["asset"]).write_bytes(b"validated jar")
                existing = json.dumps({"isDraft": False, "body": "### 新增功能\n\n- feat: existing", "assets": [
                    {"name": plan["asset"]}, {"name": "checksums.txt"},
                ]})
                with patch.object(publish, "gh", side_effect=[existing, "", "", ""]) as gh:
                    publish.publish("owner/repo", branch, version, SHA, self.root, None)
                self.assertEqual([call.args[1] for call in gh.call_args_list], ["view", "download", "upload", "edit"])
                self.assertTrue(all(call.args[2] == plan["tag"] for call in gh.call_args_list))
                self.assertIn("--clobber", gh.call_args_list[2].args)
                self.assertEqual(gh.call_args.args[-2:], ("--prerelease", "--latest=false"))

    def test_existing_release_rejects_a_second_jar(self):
        branch = "1.21.1-neoforge"
        (self.root / release_plan(branch, VERSION)["asset"]).write_bytes(b"validated jar")
        for filename in ("FireflyMC-3.1.0.jar", "fireflymc-26.4-paper-3.1.0.jar"):
            with self.subTest(filename=filename):
                existing = json.dumps({"isDraft": False, "body": "", "assets": [{"name": filename}]})
                with patch.object(publish, "gh", return_value=existing) as gh, self.assertRaisesRegex(ValueError, "other JARs"):
                    publish.publish("owner/repo", branch, VERSION, SHA, self.root, None)
                gh.assert_called_once()

    def test_failed_replacement_restores_the_previous_asset(self):
        asset = self.root / release_plan("1.21.1-neoforge", VERSION)["asset"]
        asset.write_bytes(b"new jar")
        existing = json.dumps({"isDraft": False, "body": "legacy", "assets": [{"name": asset.name}]})
        interrupted = json.dumps({"assets": [{"name": asset.name, "state": "starter"}]})
        responses = [existing, "", RuntimeError("upload failed"), interrupted, "", ""]
        with patch.object(publish, "gh", side_effect=responses) as gh, self.assertRaisesRegex(RuntimeError, "upload failed"):
            publish.publish("owner/repo", "1.21.1-neoforge", VERSION, SHA, self.root, None)
        restore = gh.call_args.args
        self.assertEqual(restore[:3], ("release", "upload", "v3.1.0"))
        self.assertEqual(Path(restore[3]).name, asset.name)
        self.assertNotEqual(Path(restore[3]), asset)
        self.assertNotIn("--clobber", restore)
        self.assertEqual(gh.call_args_list[-2].args[:4], ("release", "delete-asset", "v3.1.0", asset.name))

    def test_retry_publishes_draft_for_the_same_preview_sha(self):
        plan = release_plan("26.4-paper", VERSION)
        (self.root / plan["asset"]).write_bytes(b"validated jar")
        draft = json.dumps({"isDraft": True, "targetCommitish": SHA, "body": "", "assets": []})
        with patch.object(publish, "gh", side_effect=[draft, "", ""]) as gh, patch.object(
            publish.subprocess, "run", return_value=subprocess.CompletedProcess([], 1, stdout=""),
        ):
            publish.publish("owner/repo", "26.4-paper", VERSION, SHA, self.root, None)
        self.assertEqual([call.args[1] for call in gh.call_args_list], ["view", "upload", "edit"])
        self.assertEqual(gh.call_args.args[-3:], ("--prerelease", "--latest=false", "--draft=false"))

    def test_unmerged_pr_and_manual_tag_cannot_publish(self):
        event_path = self.root / "event.json"
        event_path.write_text(json.dumps({"pull_request": {"merged": False}}), encoding="utf-8")
        env = {"GITHUB_EVENT_PATH": str(event_path), "GITHUB_EVENT_NAME": "pull_request_target",
               "TARGET_BRANCH": "26.4-paper", "GITHUB_REF": "refs/tags/26.4-paper"}
        with patch.dict(publish.os.environ, env), patch.object(publish, "publish") as send:
            with self.assertRaisesRegex(ValueError, "merge commit"):
                publish.main()
            with patch.dict(publish.os.environ, {"GITHUB_EVENT_NAME": "workflow_dispatch"}):
                with self.assertRaisesRegex(ValueError, "branch ref"):
                    publish.main()
            send.assert_not_called()

    def test_manual_publish_requires_explicit_approval_for_dispatch_commit(self):
        event_path = self.root / "event.json"
        branch = "26.4-paper"
        env = {
            "GITHUB_EVENT_PATH": str(event_path), "GITHUB_EVENT_NAME": "workflow_dispatch",
            "TARGET_BRANCH": branch, "GITHUB_REF": f"refs/heads/{branch}", "GITHUB_SHA": SHA,
            "BUILD_SHA": SHA, "BUILD_VERSION": VERSION, "GITHUB_REPOSITORY": "owner/repo",
            "STAGING": str(self.root), "GITHUB_OUTPUT": str(self.root / "output"),
            "GITHUB_STEP_SUMMARY": str(self.root / "summary"), "GITHUB_SERVER_URL": "https://github.com",
        }
        with patch.dict(publish.os.environ, env), patch.object(publish, "publish") as send:
            for event in ({}, {"inputs": None}, {"inputs": {}}, *(
                {"inputs": {"publish": value}} for value in ("false", "", "TRUE", "1", True, False, 1)
            )):
                with self.subTest(event=event):
                    event_path.write_text(json.dumps(event), encoding="utf-8")
                    with self.assertRaisesRegex(ValueError, "explicit publish=true"):
                        publish.main()
            event_path.write_text(json.dumps({"inputs": {"publish": "true"}}), encoding="utf-8")
            with patch.dict(publish.os.environ, {"GITHUB_SHA": "b" * 40}):
                with self.assertRaisesRegex(ValueError, "dispatch commit"):
                    publish.main()
            send.assert_not_called()

            plan = release_plan(branch, VERSION)
            send.return_value = plan["tag"], plan["asset"], False, "notes"
            publish.main()
            send.assert_called_once_with("owner/repo", branch, VERSION, SHA, self.root, None)

    def test_stage_and_dry_run_use_public_name_and_preserve_jar_bytes(self):
        cases = [(branch, BETA) for branch in TARGETS] + [("1.21.1-neoforge", VERSION)]
        for branch, version in cases:
            with self.subTest(branch=branch, version=version):
                metadata = fixture(self.root, branch, version=version)
                plan, built = validate_artifact(branch, metadata, self.root)
                metadata_path = self.root / "build/firefly-release/metadata.json"
                metadata_path.parent.mkdir(exist_ok=True)
                metadata_path.write_text(json.dumps(metadata), encoding="utf-8")
                stage = self.root / branch / version
                asset = stage / plan["asset"]
                content = built.read_bytes()
                argv = ["targets.py", branch, "--root", str(self.root), "--stage", str(stage)]
                with patch.object(sys, "argv", argv), redirect_stdout(io.StringIO()) as staged:
                    targets.main()
                self.assertIn(f"asset={asset.name}", staged.getvalue())
                self.assertEqual([item.name for item in stage.iterdir()], [asset.name])
                self.assertEqual(built.read_bytes(), content)
                stdout = io.StringIO()
                argv = ["targets.py", branch, "--plan", str(stage), version, SHA]
                with patch.object(sys, "argv", argv), redirect_stdout(stdout), patch.object(
                    subprocess, "run", side_effect=AssertionError("dry run invoked a command")
                ):
                    targets.main()
                output = stdout.getvalue()
                self.assertIn(f"Branch: `{branch}`", output)
                self.assertIn(f"Version: `{version}`", output)
                self.assertIn(f"Commit: `{SHA}`", output)
                self.assertIn(f"SHA-256: `{hashlib.sha256(content).hexdigest()}`", output)
                self.assertIn(f"Proposed tag: `{plan['tag']}`", output)
                self.assertIn(f"Proposed asset: `{asset.name}`", output)
                self.assertIn("Preview: true" if plan["preview"] else "Preview: false", output)
                self.assertIn("Latest: false" if plan["preview"] else "Latest: true on creation", output)
                self.assertEqual(asset.read_bytes(), content)

    def test_notes_keep_order_pr_metadata_and_existing_entries_on_retry(self):
        previous = "## 🎉 Release v3.1.0 - 2026-12-01\n\n### 新增功能\n\n- feat: previous (PR #1)\n\n---\n"
        title = "fix(music)!: fix sync"
        commits = [title, "DOCS: update guide", "修复 播放", "other subject", "test: cover it (PR #77)"]
        notes = publish.render_notes("v3.1.0", "2026-12-11", previous, title, commits, 2, "enhancement,bug")
        self.assertIn("### 新增功能\n\n- feat: previous (PR #1)", notes)
        self.assertIn("### 问题修复\n\n- fix(music)!: fix sync (PR #2) [enhancement,bug]\n- 修复 播放", notes)
        self.assertIn("### 文档更新\n\n- DOCS: update guide", notes)
        self.assertIn("### 其他变更\n\n- other subject", notes)
        self.assertIn("### 测试相关\n\n- test: cover it (PR #77)\n", notes)
        self.assertEqual(notes.count(title), 1)
        self.assertEqual(notes, publish.render_notes("v3.1.0", "2026-12-11", notes, title, commits, 2, "enhancement,bug"))


if __name__ == "__main__":
    unittest.main()
