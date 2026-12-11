import argparse
import json
import re
import shutil
import sys
import tomllib
from pathlib import Path
from zipfile import BadZipFile, ZipFile


NEOFORGE = "1.21.1-neoforge"
TARGETS = {
    NEOFORGE: ("1.21.1", "neoforge", 21),
    "26.3-fabric": ("26.3", "fabric", 25),
    "26.4-fabric": ("26.4", "fabric", 25),
    "26.3-paper": ("26.3", "paper", 25),
    "26.4-paper": ("26.4", "paper", 25),
}
DESCRIPTORS = {
    "neoforge": "META-INF/neoforge.mods.toml",
    "fabric": "fabric.mod.json",
    "paper": "plugin.yml",
}
SEMVER_CORE = r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)"
SEMVER_PRERELEASE_ID = r"(?:0|[1-9][0-9]*|[0-9]*[A-Za-z-][0-9A-Za-z-]*)"
# Exclude +build metadata so the planned asset name uses only GitHub-safe characters.
SEMVER_PRERELEASE = re.compile(rf"{SEMVER_CORE}-{SEMVER_PRERELEASE_ID}(?:\.{SEMVER_PRERELEASE_ID})*")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def target(branch):
    require(branch in TARGETS, f"Unsupported FireflyMC target: {branch!r}")
    return TARGETS[branch]


def release_plan(version):
    stable = re.fullmatch(SEMVER_CORE, version) is not None
    require(stable or SEMVER_PRERELEASE.fullmatch(version), f"Invalid release version: {version!r}")
    return {"tag": f"v{version}", "preview": not stable}


def asset_name(branch, version):
    target(branch)
    release_plan(version)
    return f"fireflymc-{branch}-{version}.jar"


def validate_artifact(branch, metadata, root, *, staged_jar=None, expected_version=None):
    minecraft, platform, java = target(branch)
    props = metadata["properties"]
    version = props["mod_version"]
    release_plan(version)
    require(expected_version is None or version == expected_version, f"{branch}: built version differs from the frozen version")
    require(metadata["version"] == version, "Gradle project version differs from mod_version")
    require(metadata["platform"] == platform, f"Expected {platform}, found {metadata['platform']}")
    require(props["minecraft_version"] == minecraft, f"Expected Minecraft {minecraft}")
    require(all(metadata[key] == java for key in ("toolchain", "compiler", "runnerJava")), f"Expected Java {java}")
    filename = f"fireflymc-{version}.jar" if platform == "neoforge" else f"FireflyMC-{branch}-{version}.jar"
    expected = f"build/libs/{filename}"
    require(metadata["jar"] == expected, f"Expected production archive {expected}, found {metadata['jar']}")
    jar = staged_jar if staged_jar is not None else root / expected

    with ZipFile(jar) as archive:
        entries = archive.namelist()
        names = set(entries)
        require(len(names) == len(entries), f"JAR contains duplicate entries: {jar}")
        require(archive.testzip() is None, f"JAR has a damaged ZIP entry: {jar}")
        descriptor = DESCRIPTORS[platform]
        require(names.intersection(DESCRIPTORS.values()) == {descriptor}, "JAR must have exactly the target platform descriptor")
        if platform == "neoforge":
            neo = props["neo_version"]
            require(neo == metadata["neoForgeVersion"] and re.fullmatch(r"21\.1\.\d+", neo, re.ASCII),
                    "Expected the configured NeoForge 21.1 platform for Minecraft 1.21.1")
            mod = tomllib.loads(archive.read(descriptor).decode("utf-8"))
            require(mod["modLoader"] == "javafml" and props["mod_id"] == "fireflymc", "Invalid NeoForge loader or mod ID")
            require(any(item["modId"] == "fireflymc" and item["version"] == version for item in mod["mods"]),
                    "NeoForge descriptor version or mod ID mismatch")
            required = {item["modId"]: item["versionRange"] for item in mod["dependencies"]["fireflymc"]
                        if item["type"] == "required"}
            require(required.get("neoforge") == f"[{neo},)" and required.get("minecraft") == f"[{minecraft}]",
                    "NeoForge descriptor dependency mismatch")
            require({"NOTICE.md", "licenses/jlayer-LGPL-2.1.txt", "licenses/jsoup-MIT.txt"} <= names,
                    "NeoForge JAR is missing distribution notices")
            main = "firefly520.fireflymc.FireflyMCMod"
        elif platform == "fabric":
            loader = props["loader_version"]
            api = props["fabric_api_version"]
            dependencies = metadata["dependencies"]
            require(["com.mojang", "minecraft", minecraft] in dependencies, "Fabric Gradle Minecraft dependency mismatch")
            require(loader and ["net.fabricmc", "fabric-loader", loader] in dependencies, "Fabric Gradle loader dependency mismatch")
            require(api and api.endswith(f"+{minecraft}") and ["net.fabricmc.fabric-api", "fabric-api", api] in dependencies,
                    "Fabric Gradle API dependency mismatch")
            mod = json.loads(archive.read(descriptor))
            require(mod["id"] == "fireflymc" and mod["version"] == version, "Fabric descriptor version or mod ID mismatch")
            expected_dependencies = {"minecraft": minecraft, "fabricloader": f">={loader}", "fabric-api": f">={api}", "java": f">={java}"}
            require(all(mod["depends"].get(key) == value for key, value in expected_dependencies.items()), "Fabric descriptor dependency mismatch")
            main = mod["entrypoints"]["main"][0]
            verify_java_class(archive, mod["entrypoints"]["client"][0], java)
        else:
            channel = "ALPHA" if minecraft == "26.4" else "STABLE"
            api = props["paper_api_version"]
            require(props["paper_branch"] == branch and props["paper_channel"] == channel
                    and api == metadata["paperApiVersion"] and re.fullmatch(rf"{re.escape(minecraft)}\.build\.\d+-{channel.lower()}", api, re.ASCII),
                    "Paper Gradle branch, API or channel mismatch")
            plugin = scalars(archive.read(descriptor))
            manifest = scalars(archive.read("META-INF/MANIFEST.MF"))
            require(plugin.get("name") == "FireflyMC" and plugin.get("version") == version and plugin.get("api-version") == minecraft,
                    "Paper plugin descriptor identity, version or Minecraft mismatch")
            require(manifest.get("Minecraft-Version") == minecraft and manifest.get("Paper-API-Version") == api
                    and manifest.get("Paper-Channel") == channel, "Paper JAR manifest Minecraft, API or channel mismatch")
            main = plugin["main"]
        verify_java_class(archive, main, java)
    return jar


def scalars(content):
    # Only read simple top-level fields from plugin.yml or the JAR manifest.
    fields = {}
    for line in content.decode("utf-8").splitlines():
        match = re.fullmatch(r"([\w-]+):\s*(.*?)\s*", line)
        if match:
            key, value = match.groups()
            fields[key] = value.strip("'\"")
    return fields


def verify_java_class(archive, main, java):
    path = main.replace(".", "/") + ".class"
    with archive.open(path) as source:
        header = source.read(8)
    require(header[:4] == b"\xca\xfe\xba\xbe" and int.from_bytes(header[6:8], "big") == java + 44,
            f"{main} was not compiled for Java {java}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("branch")
    parser.add_argument("--stage", type=Path)
    parser.add_argument("--root", type=Path, default=Path.cwd())
    args = parser.parse_args()
    try:
        _, _, java = target(args.branch)
        if args.stage is None:
            print(f"java={java}")
            return
        metadata = json.loads((args.root / "build/firefly-release/metadata.json").read_text(encoding="utf-8"))
        jar = validate_artifact(args.branch, metadata, args.root)
        args.stage.mkdir(parents=True, exist_ok=True)
        name = asset_name(args.branch, metadata["version"])
        shutil.copyfile(jar, args.stage / name)
        print(f"version={metadata['version']}\nasset={name}")
    except (OSError, ValueError, KeyError, TypeError, BadZipFile) as error:
        sys.exit(str(error))


if __name__ == "__main__":
    main()
