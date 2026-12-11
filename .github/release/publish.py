import json
import os
import re
import subprocess
import sys
import tempfile
from datetime import date
from pathlib import Path

from targets import require, resolve_release


HEADINGS = {
    "feat": "新增功能", "fix": "问题修复", "docs": "文档更新", "style": "代码风格",
    "refactor": "重构", "perf": "性能优化", "test": "测试相关", "build": "构建系统",
    "ci": "持续集成", "chore": "其他变更", "i18n": "国际化",
}
CHINESE_TYPES = {"新增": "feat", "添加": "feat", "修复": "fix", "更新文档": "docs", "重构": "refactor", "优化": "perf"}


def render_notes(tag, today, previous, title, commits, pr_number, labels):
    groups = {kind: [] for kind in HEADINGS}
    headings = {f"### {heading}": kind for kind, heading in HEADINGS.items()}
    extra = []
    kind = None
    for line in previous.splitlines():
        if line in headings:
            kind = headings[line]
        elif line.startswith("### "):
            kind = None
            extra.append(line)
        elif kind and line.startswith("- "):
            groups[kind].append(line)
        elif line != "---" and not line.startswith(f"## 🎉 Release {tag} - "):
            extra.append(line)

    for subject in dict.fromkeys((title, *commits)):
        if not subject.strip():
            continue
        match = re.match(r"^([a-zA-Z]+)(?:\([^)]+\))?!?:", subject)
        if match:
            kind = match[1].lower()
        else:
            kind = next((kind for prefix, kind in CHINESE_TYPES.items() if subject.startswith(prefix)), "chore")
        kind = kind if kind in groups else "chore"
        if pr_number and "(PR #" not in subject:
            subject += f" (PR #{pr_number})"
            if labels:
                subject += f" [{labels}]"
        entry = f"- {subject}"
        if entry not in groups[kind]:
            groups[kind].append(entry)

    blocks = [f"## 🎉 Release {tag} - {today}"]
    for kind, heading in HEADINGS.items():
        if groups[kind]:
            blocks.append(f"### {heading}\n\n" + "\n".join(groups[kind]))
    extra_text = "\n".join(extra).strip()
    if extra_text:
        blocks.append(extra_text)
    return "\n\n".join((*blocks, "---")) + "\n"


def gh(*args, allow_missing=False):
    result = subprocess.run(["gh", *args], capture_output=True, text=True, encoding="utf-8")
    if result.returncode:
        if allow_missing and result.stderr.strip().lower() == "release not found":
            return None
        raise RuntimeError(f"gh {' '.join(args[:2])}: {result.stderr.strip()}")
    return result.stdout


def pr_commits(repo, pr, checkout):
    if not pr:
        return []
    try:
        output = gh("api", "--paginate", f"repos/{repo}/pulls/{pr['number']}/commits",
                    "--jq", '.[].commit.message | split("\n")[0]')
        return output.splitlines()
    except RuntimeError as error:
        print(f"{error}; using git history")
        base, head = pr["base"]["sha"], pr["head"]["sha"]
        for ref in (base, head, checkout):
            require(re.fullmatch(r"[0-9a-f]{40}", ref), "Expected full commit SHA")
        if subprocess.run(["git", "cat-file", "-e", f"{head}^{{commit}}"], capture_output=True).returncode:
            subprocess.run(["git", "fetch", "--no-tags", "origin", f"refs/pull/{pr['number']}/head"], capture_output=True)
        result = subprocess.run(["git", "log", "--format=%s", f"{base}..{head}"], capture_output=True, text=True, encoding="utf-8")
        if result.returncode == 0 and result.stdout.strip():
            return result.stdout.splitlines()
        return subprocess.check_output(["git", "log", "-1", "--format=%s", checkout], encoding="utf-8").splitlines()


def publish(repo, branch, version, checkout, staging, pr):
    plan, asset = resolve_release(branch, version, checkout, staging)
    tag, filename = plan["tag"], asset.name
    existing_json = gh("release", "view", tag, "--repo", repo, "--json", "body,isDraft,targetCommitish,assets", allow_missing=True)
    existing = json.loads(existing_json) if existing_json is not None else None
    draft = existing is not None and existing["isDraft"]
    if existing is None or draft:
        # gh uses an existing tag in preference to --target. Only reuse a tag without
        # a published Release when it already points to this build's source.
        tagged = subprocess.run(["git", "rev-parse", "--verify", f"refs/tags/{tag}^{{commit}}"],
                                capture_output=True, text=True, encoding="utf-8")
        require(tagged.returncode != 0 or tagged.stdout.strip() == checkout, f"Tag {tag} already identifies a different commit")
        if draft:
            require(existing["targetCommitish"] == checkout, f"Draft {tag} targets a different revision")
    if existing is not None:
        foreign_jars = [item["name"] for item in existing["assets"]
                        if item["name"].lower().endswith(".jar") and item["name"] != filename]
        require(not foreign_jars, f"Release {tag} already contains other JARs: {foreign_jars}")

    notes = render_notes(tag, date.today().isoformat(), (existing or {}).get("body") or "",
                         (pr or {}).get("title", ""), pr_commits(repo, pr, checkout),
                         (pr or {}).get("number"), ",".join(label["name"] for label in (pr or {}).get("labels", [])))
    preview_flags = ["--prerelease", "--latest=false"] if plan["preview"] else []
    with tempfile.TemporaryDirectory() as temp:
        temp = Path(temp)
        notes_file = temp / "notes.md"
        notes_file.write_text(notes, encoding="utf-8")
        options = ["--repo", repo, "--notes-file", str(notes_file)]
        if existing is None:
            gh("release", "create", tag, str(asset), "--target", checkout, "--title", f"Release {tag}",
               *options, *(preview_flags or ["--latest"]))
        else:
            previous_asset = next((item for item in existing["assets"] if item["name"] == filename), None)
            backup = previous_asset is not None and previous_asset.get("state") != "starter"
            if backup:
                gh("release", "download", tag, "--repo", repo, "--pattern", filename, "--dir", str(temp))
            try:
                gh("release", "upload", tag, str(asset), "--repo", repo, *(["--clobber"] if previous_asset else []))
            except RuntimeError:
                # gh --clobber deletes the old asset before uploading. Restore it if
                # upload failed after deletion, without replacing a successful upload.
                if backup:
                    current = json.loads(gh("release", "view", tag, "--repo", repo, "--json", "assets"))
                    candidate = next((item for item in current["assets"] if item["name"] == filename), None)
                    if candidate and candidate.get("state") == "starter":
                        gh("release", "delete-asset", tag, filename, "--repo", repo, "--yes")
                        candidate = None
                    if candidate is None:
                        gh("release", "upload", tag, str(temp / filename), "--repo", repo)
                raise
            edit_flags = preview_flags or (["--latest"] if draft else [])
            gh("release", "edit", tag, *options, *edit_flags, *(["--draft=false"] if draft else []))
    return tag, filename, existing is not None and not draft, notes


def main():
    env = os.environ
    event = json.loads(Path(env["GITHUB_EVENT_PATH"]).read_text(encoding="utf-8"))
    pr = None
    if env["GITHUB_EVENT_NAME"] == "pull_request_target":
        pr = event["pull_request"]
        require(pr["merged"] is True and pr["base"]["ref"] == env["TARGET_BRANCH"] and pr["merge_commit_sha"] == env["BUILD_SHA"],
                "Release requires the merge commit of a PR into the target branch")
    else:
        require(env["GITHUB_EVENT_NAME"] == "workflow_dispatch" and env["GITHUB_REF"] == f"refs/heads/{env['TARGET_BRANCH']}",
                "Manual releases require a target branch ref")
        # GitHub converts boolean inputs to strings in the raw dispatch event.
        inputs = event.get("inputs")
        require(isinstance(inputs, dict) and inputs.get("publish") == "true",
                "Manual releases require explicit publish=true")
        require(env["GITHUB_SHA"] == env["BUILD_SHA"], "Manual release requires the dispatch commit")
    tag, filename, updated, notes = publish(env["GITHUB_REPOSITORY"], env["TARGET_BRANCH"], env["BUILD_VERSION"],
                                            env["BUILD_SHA"], Path(env["STAGING"]), pr)
    with open(env["GITHUB_OUTPUT"], "a", encoding="utf-8") as stream:
        stream.write(f"tag={tag}\nupdated={str(updated).lower()}\n")
    with open(env["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
        summary.write(f"# FireflyMC {tag}\n\n[{filename}]({env['GITHUB_SERVER_URL']}/{env['GITHUB_REPOSITORY']}/releases/tag/{tag})\n\n{notes}")


if __name__ == "__main__":
    try:
        main()
    except (KeyError, OSError, RuntimeError, ValueError) as error:
        sys.exit(str(error))
