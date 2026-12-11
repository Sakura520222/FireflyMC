import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path
from zipfile import BadZipFile

from targets import NEOFORGE, TARGETS, asset_name, release_plan, require, target, validate_artifact


def git(*args, root=None):
    result = subprocess.run(["git", *args], cwd=root, capture_output=True, text=True, encoding="utf-8")
    require(result.returncode == 0, f"git {' '.join(args)} failed: {result.stderr.strip()}")
    return result.stdout.strip()


def full_sha(value):
    require(isinstance(value, str) and re.fullmatch(r"[a-f0-9]{40}", value), "Expected a full commit SHA")
    return value


def release_event(env, event):
    require(env["GITHUB_REF"] == "refs/heads/main", "The central workflow must run on main")
    if env["GITHUB_EVENT_NAME"] == "workflow_dispatch":
        publish = event.get("inputs", {}).get("publish", "false")
        require(publish in ("true", "false"), "Expected publish=true or publish=false")
        return None, publish == "true"
    require(env["GITHUB_EVENT_NAME"] == "pull_request_target" and event.get("action") == "closed",
            "Release requires a merged PR or a manual dispatch on main")
    pr = event["pull_request"]
    require(pr["merged"] is True and pr["base"]["repo"]["full_name"].lower() == env["GITHUB_REPOSITORY"].lower(),
            "Release requires a PR merged into this repository")
    target(pr["base"]["ref"])
    full_sha(pr["merge_commit_sha"])
    return pr, True


def read_mod_version(properties):
    versions = re.findall(r"^[ \t]*mod_version(?:[ \t]*[=:][ \t]*|[ \t]+)([^\r\n]*)$", properties, re.MULTILINE)
    require(len(versions) == 1, "gradle.properties must define mod_version exactly once")
    version = versions[0].strip()
    release_plan(version)
    return version


def freeze_sources(pr, run_id, attempt):
    # Checkout fetch-depth: 0 has fetched all refs together. Read this local snapshot only.
    listing = git("for-each-ref", "--format=%(refname:strip=3) %(objectname)", "refs/remotes/origin")
    tips = dict(line.split() for line in listing.splitlines())
    require(TARGETS.keys() <= tips.keys(), f"Missing release branches: {sorted(TARGETS.keys() - tips.keys())}")
    sources = {branch: full_sha(tips[branch]) for branch in TARGETS}
    if pr:
        branch, merged = pr["base"]["ref"], full_sha(pr["merge_commit_sha"])
        tip = sources[branch]
        require(subprocess.run(["git", "merge-base", "--is-ancestor", merged, tip], capture_output=True).returncode == 0,
                f"Merged commit {merged} is not in the frozen history of {branch} ({tip})")
        sources[branch] = merged
    versions = {branch: read_mod_version(git("show", f"{sha}:gradle.properties")) for branch, sha in sources.items()}
    version = versions[NEOFORGE]
    require(all(value == version for value in versions.values()), f"Release branches have different mod_version values: {versions}")
    return {"version": version, "sources": sources, "run_id": run_id, "attempt": attempt}


def artifact_prefix(run_id, attempt):
    require(run_id.isascii() and run_id.isdecimal() and attempt.isascii() and attempt.isdecimal(), "Invalid Actions run or attempt")
    return f"release-jar-{run_id}-{attempt}-"


def artifact_name(run_id, attempt, branch, sha):
    target(branch)
    return f"{artifact_prefix(run_id, attempt)}{branch}-{full_sha(sha)}"


def asset_record(branch, version, sha, jar):
    with jar.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    return {"branch": branch, "sha": full_sha(sha), "name": asset_name(branch, version),
            "size": jar.stat().st_size, "digest": f"sha256:{digest}"}


def stage_asset(source, staging, branch, version, sha, run_id, attempt):
    require(git("rev-parse", "HEAD", root=source) == full_sha(sha), f"{branch}: checkout differs from frozen SHA")
    metadata = json.loads((source / "build/firefly-release/metadata.json").read_text(encoding="utf-8"))
    jar = validate_artifact(branch, metadata, source, expected_version=version)
    record = asset_record(branch, version, sha, jar)
    key = artifact_name(run_id, attempt, branch, sha)
    folder = staging / key
    folder.mkdir(parents=True)
    shutil.copyfile(jar, folder / record["name"])
    (folder / "manifest.json").write_text(json.dumps({**record, "artifact": key, "gradle": metadata}), encoding="utf-8")
    return key


def read_bundle(snapshot, staging):
    version, sources = snapshot["version"], snapshot["sources"]
    release_plan(version)
    require(sources.keys() == TARGETS.keys(), "Snapshot must contain exactly the five release branches")
    keys = {branch: artifact_name(snapshot["run_id"], snapshot["attempt"], branch, sources[branch]) for branch in TARGETS}
    require(set(keys.values()) == {path.name for path in staging.iterdir()}, "Expected exactly one artifact for each frozen branch")
    assets = []
    for branch, key in keys.items():
        folder = staging / key
        jar = folder / asset_name(branch, version)
        require({path.name for path in folder.iterdir()} == {"manifest.json", jar.name}, f"{branch}: invalid artifact contents")
        manifest = json.loads((folder / "manifest.json").read_text(encoding="utf-8"))
        record = asset_record(branch, version, sources[branch], jar)
        metadata = manifest["gradle"]
        require(manifest == {**record, "artifact": key, "gradle": metadata}, f"{branch}: artifact provenance or digest mismatch")
        validate_artifact(branch, metadata, folder, staged_jar=jar, expected_version=version)
        assets.append((record, jar))
    require(len({record["digest"] for record, _ in assets}) == len(TARGETS), "JAR contents must be distinct")
    return assets


def actions_output(name, value):
    with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="utf-8") as output:
        print(f"{name}={value}", file=output)


def main():
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("snapshot")
    stage = commands.add_parser("stage")
    stage.add_argument("source", type=Path)
    stage.add_argument("staging", type=Path)
    stage.add_argument("branch")
    stage.add_argument("version")
    stage.add_argument("sha")
    stage.add_argument("attempt")
    args = parser.parse_args()
    env = os.environ
    if args.command == "snapshot":
        event = json.loads(Path(env["GITHUB_EVENT_PATH"]).read_text(encoding="utf-8"))
        pr, publish = release_event(env, event)
        snapshot = freeze_sources(pr, env["GITHUB_RUN_ID"], env["GITHUB_RUN_ATTEMPT"])
        matrix = {"include": [{"branch": branch, "sha": snapshot["sources"][branch], "java": TARGETS[branch][2]}
                              for branch in TARGETS]}
        actions_output("snapshot", json.dumps(snapshot))
        actions_output("matrix", json.dumps(matrix))
        actions_output("prefix", artifact_prefix(snapshot["run_id"], snapshot["attempt"]))
        actions_output("publish", str(publish).lower())
    else:
        key = stage_asset(args.source, args.staging, args.branch, args.version, args.sha, env["GITHUB_RUN_ID"], args.attempt)
        actions_output("artifact", key)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, TypeError, BadZipFile) as error:
        sys.exit(str(error))
