import json
import os
import re
import sys
from datetime import date
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, urlopen
from zipfile import BadZipFile

from bundle import actions_output, full_sha, read_bundle, release_event
from targets import NEOFORGE, asset_name, release_plan, require


class GitHub:
    def __init__(self, repo, token):
        require(re.fullmatch(r"[\w.-]+/[\w.-]+", repo, re.ASCII), "Invalid GitHub repository")
        self.repo = repo
        self.headers = {"Authorization": f"Bearer {token}", "Accept": "application/vnd.github+json",
                        "X-GitHub-Api-Version": "2022-11-28"}

    def request(self, path, *, method="GET", data=None, missing=False, upload=False):
        host = "uploads.github.com" if upload else "api.github.com"
        headers = dict(self.headers)
        if upload:
            headers["Content-Type"] = "application/java-archive"
        elif data is not None:
            headers["Content-Type"] = "application/json"
            data = json.dumps(data).encode("utf-8")
        request = Request(f"https://{host}/repos/{self.repo}/{path}", data=data, method=method, headers=headers)
        try:
            with urlopen(request, timeout=180) as response:
                return None if response.status == 204 else json.load(response)
        except HTTPError as error:
            if missing and error.code == 404:
                return None
            raise RuntimeError(f"GitHub {method} {path} returned HTTP {error.code}") from error

    def pages(self, path):
        page = 1
        while True:
            items = self.request(f"{path}?per_page=100&page={page}")
            yield from items
            if len(items) < 100:
                return
            page += 1

    def tag_commit(self, tag):
        ref = self.request(f"git/ref/tags/{tag}", missing=True)
        if ref is None:
            return None
        require(ref["ref"] == f"refs/tags/{tag}", "GitHub returned an unexpected tag ref")
        obj = ref["object"]
        seen = set()
        while obj["type"] == "tag":
            sha = full_sha(obj["sha"])
            require(sha not in seen, "Cyclic annotated tag")
            seen.add(sha)
            obj = self.request(f"git/tags/{sha}")["object"]
        require(obj["type"] == "commit", f"Tag {tag} does not point to a commit")
        return full_sha(obj["sha"])


def release_info(snapshot, bundle):
    version = snapshot["version"]
    policy = release_plan(version)
    records = [record for record, _ in bundle]
    target = snapshot["sources"][NEOFORGE]
    contract = json.dumps({"tag": policy["tag"], "assets": records}, sort_keys=True, separators=(",", ":"))
    return policy, target, f"<!-- FireflyMC release bundle v1 {contract} -->"


def release_table(bundle):
    rows = ["| 构建分支 | 提交 | JAR | 字节数 | SHA-256 |", "| --- | --- | --- | ---: | --- |"]
    for record, _ in bundle:
        branch = record["branch"]
        channel = "（Paper Alpha API）" if branch == "26.4-paper" else ""
        rows.append(f"| `{branch}`{channel} | `{record['sha']}` | `{record['name']}` | {record['size']} | `{record['digest'][7:]}` |")
    return "\n".join(rows)


def render_notes(api, tag, bundle, contract, pr):
    lines = [f"## FireflyMC {tag} · {date.today().isoformat()}"]
    if pr:
        number = int(pr["number"])
        subjects = [item["commit"]["message"].split("\n", 1)[0] for item in api.pages(f"pulls/{number}/commits")]
        title = " ".join(pr["title"].splitlines())
        lines += [f"合并 PR #{number} · {title}"]
        lines += ["\n".join(f"- {subject}" for subject in dict.fromkeys(subjects) if subject and subject != title)]
    return "\n\n".join([*lines, release_table(bundle), contract]) + "\n"


def verify_assets(release, bundle, *, complete):
    records = {record["name"]: record for record, _ in bundle}
    assets = release["assets"]
    current = {asset["name"]: asset for asset in assets}
    require(len(current) == len(assets) and current.keys() <= records.keys(), "Release has duplicate or unexpected assets")
    for name, asset in current.items():
        if not complete and asset["state"] == "starter" and asset["size"] == 0:
            continue
        record = records[name]
        require(asset["state"] == "uploaded" and asset["size"] == record["size"] and asset.get("digest") == record["digest"],
                f"GitHub asset has unexpected state, size or SHA-256: {name}")
    if complete:
        require(current.keys() == records.keys(), "Release is missing one or more JARs")
    return current


def check_release_identity(release, policy, target, contract):
    require(release["tag_name"] == policy["tag"], "GitHub returned a different release tag")
    require((release.get("body") or "").rstrip().endswith(contract),
            f"Release {policy['tag']} exists with a different or historical bundle contract")
    require(release["prerelease"] == policy["preview"], "Release prerelease flag differs from the bundle")
    if release["draft"]:
        require(release["target_commitish"] == target, "Draft targets a different NeoForge commit")


def publish_bundle(api, snapshot, bundle, pr):
    policy, target, contract = release_info(snapshot, bundle)
    tag = policy["tag"]
    tagged = api.tag_commit(tag)
    require(tagged is None or tagged == target, f"Tag {tag} already points at a different commit")
    matches = [release for release in api.pages("releases") if release["tag_name"] == tag]
    require(len(matches) <= 1, f"Multiple GitHub releases claim tag {tag}")
    if matches:
        release = api.request(f"releases/{matches[0]['id']}")
        check_release_identity(release, policy, target, contract)
        if not release["draft"]:
            require(tagged == target, f"Published release {tag} is missing its NeoForge tag")
            verify_assets(release, bundle, complete=True)
            return release, False
    else:
        release = api.request("releases", method="POST", data={
            "tag_name": tag, "target_commitish": target, "name": f"Release {tag}",
            "body": render_notes(api, tag, bundle, contract, pr),
            "draft": True, "prerelease": policy["preview"], "make_latest": "false",
        })
        check_release_identity(release, policy, target, contract)
        require(release["draft"], "GitHub did not create a draft")

    endpoint = f"releases/{release['id']}"
    current = verify_assets(release, bundle, complete=False)
    # NeoForge is first in TARGETS, which also defines the upload order.
    for record, path in bundle:
        old = current.get(record["name"])
        if old and old["state"] == "uploaded":
            continue
        if old:
            api.request(f"releases/assets/{old['id']}", method="DELETE")
        api.request(f"{endpoint}/assets?{urlencode({'name': record['name']})}", method="POST", data=path.read_bytes(), upload=True)

    # Read the release object itself, matching the website's API response shape and asset order.
    release = api.request(endpoint)
    check_release_identity(release, policy, target, contract)
    require(release["draft"], "Release was opened before verification completed")
    verify_assets(release, bundle, complete=True)
    if not policy["preview"]:
        jars = release["assets"]  # verify_assets has established that these are exactly the five JARs.
        preferred = [asset for asset in jars if "mod" in asset["name"].lower()]
        selected = (preferred or jars)[0]
        require(selected["name"] == asset_name(NEOFORGE, snapshot["version"]) and selected.get("browser_download_url"),
                "GitHub API asset order would make the website select a non-NeoForge JAR")

    tagged = api.tag_commit(tag)
    if tagged is None:
        api.request("git/refs", method="POST", data={"ref": f"refs/tags/{tag}", "sha": target})
    require(api.tag_commit(tag) == target, f"Tag {tag} does not point at the frozen NeoForge commit")
    published = api.request(endpoint, method="PATCH", data={
        "draft": False, "prerelease": policy["preview"], "make_latest": "false" if policy["preview"] else "true",
    })
    check_release_identity(published, policy, target, contract)
    require(not published["draft"] and api.tag_commit(tag) == target, "Published release has an incorrect draft state or tag")
    verify_assets(published, bundle, complete=True)
    return published, True


def main():
    env = os.environ
    event = json.loads(Path(env["GITHUB_EVENT_PATH"]).read_text(encoding="utf-8"))
    pr, publish = release_event(env, event)
    snapshot = json.loads(env["RELEASE_SNAPSHOT"])
    require(snapshot["run_id"] == env["GITHUB_RUN_ID"], "Snapshot belongs to a different Actions run")
    if pr:
        require(snapshot["sources"][pr["base"]["ref"]] == pr["merge_commit_sha"], "Snapshot does not build the PR merge commit")
    bundle = read_bundle(snapshot, Path(env["STAGING"]))
    policy, target, _ = release_info(snapshot, bundle)
    summary = (f"## FireflyMC {policy['tag']}\n\nNeoForge tag target: `{target}`\n\n"
               f"Prerelease: `{str(policy['preview']).lower()}` · Latest: `{str(not policy['preview']).lower()}`\n\n"
               f"{release_table(bundle)}\n")
    if publish:
        release, created = publish_bundle(GitHub(env["GITHUB_REPOSITORY"], env["GH_TOKEN"]), snapshot, bundle, pr)
        actions_output("url", release["html_url"])
        actions_output("published", str(created).lower())
        summary += f"\n{'Published' if created else 'Already published'}: {release['html_url']}\n"
    else:
        summary += "\nDry run completed. GitHub tags, release and assets were not changed.\n"
    print(summary)
    with Path(env["GITHUB_STEP_SUMMARY"]).open("a", encoding="utf-8") as output:
        print(summary, file=output)


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, ValueError, KeyError, TypeError, BadZipFile) as error:
        sys.exit(str(error))
