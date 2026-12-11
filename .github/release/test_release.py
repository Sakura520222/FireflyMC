import copy
import hashlib
import json
import shutil
import tempfile
import unittest
from contextlib import chdir
from pathlib import Path
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit

import bundle
from publish import GitHub, publish_bundle
from targets import NEOFORGE, TARGETS, asset_name
from test_targets import BETA, VERSION, fixture


SHA = "a" * 40


class FakeGitHub:
    def __init__(self):
        self.release = None
        self.tag = None
        self.writes = []
        self.fail_asset = None
        self.reverse_read_order = False

    def pages(self, path):
        if path == "releases":
            return [self.release] if self.release else []
        raise AssertionError(path)

    def tag_commit(self, tag):
        return self.tag

    def request(self, path, *, method="GET", data=None, upload=False):
        if method != "GET":
            self.writes.append((method, path, None if upload else data))
        if method == "POST" and path == "releases":
            assert self.release is None and data["draft"] is True and data["make_latest"] == "false"
            self.release = {"id": 1, "assets": [], "html_url": "https://example.test/release", **data}
        elif method == "POST" and upload:
            assert self.release["draft"] and urlsplit(path).path == "releases/1/assets"
            name = parse_qs(urlsplit(path).query)["name"][0]
            assert all(asset["name"] != name for asset in self.release["assets"])
            asset = {"id": len(self.release["assets"]) + 1, "name": name, "browser_download_url": f"https://example.test/{name}"}
            if name == self.fail_asset:
                self.release["assets"].append({**asset, "state": "starter", "size": 0})
                raise RuntimeError("Upload interrupted")
            digest = hashlib.sha256(data).hexdigest()
            self.release["assets"].append({**asset, "state": "uploaded", "size": len(data), "digest": f"sha256:{digest}"})
        elif method == "DELETE":
            assert self.release["draft"] and path.startswith("releases/assets/")
            self.release["assets"] = [asset for asset in self.release["assets"] if asset["id"] != int(path.rsplit("/", 1)[1])]
        elif method == "POST" and path == "git/refs":
            assert self.release["draft"] and len(self.release["assets"]) == 5 and self.tag is None
            self.tag = data["sha"]
        elif method == "PATCH":
            assert self.release["draft"] and len(self.release["assets"]) == 5 and self.tag == self.release["target_commitish"]
            self.release.update(data)
        elif method == "GET" and path == "releases/1":
            value = copy.deepcopy(self.release)
            if self.reverse_read_order:
                value["assets"].reverse()
            return value
        else:
            raise AssertionError((method, path))
        return copy.deepcopy(self.release)


class BundleTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def make_bundle(self, version):
        snapshot = {"version": version, "sources": {branch: f"{index + 1:040x}" for index, branch in enumerate(TARGETS)},
                    "run_id": "8", "attempt": "1"}
        staging = self.root / "artifacts"
        for branch, sha in snapshot["sources"].items():
            source = self.root / branch
            metadata = fixture(source, branch, version=version)
            path = source / "build/firefly-release/metadata.json"
            path.parent.mkdir()
            path.write_text(json.dumps(metadata), encoding="utf-8")
            with patch.object(bundle, "git", return_value=sha):
                bundle.stage_asset(source, staging, branch, version, sha, "8", "1")
        return snapshot, staging

    def test_neoforge_first_complete_bundle_and_public_retry_is_read_only(self):
        snapshot, staging = self.make_bundle(VERSION)
        assets = bundle.read_bundle(snapshot, staging)
        api = FakeGitHub()
        release, created = publish_bundle(api, snapshot, assets, None)
        self.assertTrue(created)
        self.assertEqual(release["tag_name"], f"v{VERSION}")
        self.assertEqual(api.tag, snapshot["sources"][NEOFORGE])
        self.assertEqual(release["assets"][0]["name"], asset_name(NEOFORGE, VERSION))
        self.assertEqual([asset["name"] for asset in release["assets"]], [record["name"] for record, _ in assets])
        self.assertIn("Paper Alpha API", release["body"])
        self.assertEqual(api.writes[-1], ("PATCH", "releases/1", {"draft": False, "prerelease": False, "make_latest": "true"}))
        writes_before = list(api.writes)
        self.assertFalse(publish_bundle(api, snapshot, assets, None)[1])
        self.assertEqual(api.writes, writes_before)

    def test_beta_failed_upload_leaves_draft_and_retry_resumes_with_no_latest(self):
        snapshot, staging = self.make_bundle(BETA)
        assets = bundle.read_bundle(snapshot, staging)
        api = FakeGitHub()
        api.fail_asset = assets[2][0]["name"]
        with self.assertRaisesRegex(RuntimeError, "interrupted"):
            publish_bundle(api, snapshot, assets, None)
        self.assertTrue(api.release["draft"])
        self.assertIsNone(api.tag)
        self.assertFalse(any(method == "PATCH" for method, _, _ in api.writes))
        uploaded = api.release["assets"][0].copy()
        api.fail_asset = None
        release, created = publish_bundle(api, snapshot, assets, None)
        self.assertTrue(created)
        self.assertEqual(release["assets"][0], uploaded)
        self.assertEqual(release["tag_name"], f"v{BETA}")
        self.assertEqual(api.writes[-1], ("PATCH", "releases/1", {"draft": False, "prerelease": True, "make_latest": "false"}))

    def test_reject_incomplete_duplicate_wrong_run_corrupt_and_wrong_version_bundle(self):
        snapshot, staging = self.make_bundle(BETA)
        assets = bundle.read_bundle(snapshot, staging)
        record, jar = assets[0]
        raw = jar.read_bytes()
        hidden = self.root / "removed"
        jar.parent.rename(hidden)
        with self.assertRaisesRegex(ValueError, "one artifact"):
            bundle.read_bundle(snapshot, staging)
        hidden.rename(jar.parent)
        shutil.copytree(jar.parent, staging / "duplicate")
        with self.assertRaisesRegex(ValueError, "one artifact"):
            bundle.read_bundle(snapshot, staging)
        shutil.rmtree(staging / "duplicate")
        with self.assertRaisesRegex(ValueError, "one artifact"):
            bundle.read_bundle({**snapshot, "attempt": "2"}, staging)
        jar.write_bytes(raw + b"tampered")
        with self.assertRaisesRegex(ValueError, "digest mismatch"):
            bundle.read_bundle(snapshot, staging)
        jar.write_bytes(raw)
        manifest = jar.parent / "manifest.json"
        contents = json.loads(manifest.read_text(encoding="utf-8"))
        contents["sha"] = SHA
        manifest.write_text(json.dumps(contents), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "provenance"):
            bundle.read_bundle(snapshot, staging)
        contents["sha"] = record["sha"]
        contents["gradle"]["properties"]["mod_version"] = VERSION
        manifest.write_text(json.dumps(contents), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "frozen version"):
            bundle.read_bundle(snapshot, staging)

    def test_a_real_git_snapshot_keeps_pr_merge_when_the_branch_advances(self):
        with chdir(self.root):
            bundle.git("init", "-q")
            bundle.git("config", "user.name", "Test")
            bundle.git("config", "user.email", "test@example.test")
            props = self.root / "gradle.properties"
            props.write_text(f"mod_version={BETA}\n", encoding="utf-8")
            bundle.git("add", "gradle.properties")
            bundle.git("commit", "-qm", "initial")
            merge = bundle.git("rev-parse", "HEAD")
            for branch in TARGETS:
                bundle.git("update-ref", f"refs/remotes/origin/{branch}", merge)
            bundle.git("commit", "--allow-empty", "-qm", "advance")
            tip = bundle.git("rev-parse", "HEAD")
            for branch in (NEOFORGE, "26.3-fabric"):
                bundle.git("update-ref", f"refs/remotes/origin/{branch}", tip)
            pr = {"base": {"ref": "26.3-fabric"}, "merge_commit_sha": merge}
            snapshot = bundle.freeze_sources(pr, "8", "1")
            self.assertEqual(snapshot["sources"]["26.3-fabric"], merge)
            self.assertEqual(snapshot["sources"][NEOFORGE], tip)
            bundle.git("update-ref", "refs/remotes/origin/26.3-fabric", merge)
            with self.assertRaisesRegex(ValueError, "not in the frozen history"):
                bundle.freeze_sources({**pr, "merge_commit_sha": tip}, "8", "2")
            props.write_text(f"mod_version={VERSION}\n", encoding="utf-8")
            bundle.git("commit", "-qam", "change version")
            bundle.git("update-ref", f"refs/remotes/origin/{NEOFORGE}", bundle.git("rev-parse", "HEAD"))
            with self.assertRaisesRegex(ValueError, "different mod_version"):
                bundle.freeze_sources(pr, "8", "3")
        self.assertEqual(snapshot["sources"][NEOFORGE], tip)

    def test_reject_wrong_tag_and_same_name_historical_contract_without_writes(self):
        snapshot, staging = self.make_bundle(VERSION)
        assets = bundle.read_bundle(snapshot, staging)
        api = FakeGitHub()
        api.tag = SHA
        with self.assertRaisesRegex(ValueError, "different commit"):
            publish_bundle(api, snapshot, assets, None)
        api.tag = snapshot["sources"][NEOFORGE]
        api.release = {"id": 1, "draft": False, "tag_name": f"v{VERSION}", "body": "Old release", "assets": []}
        with self.assertRaisesRegex(ValueError, "historical bundle contract"):
            publish_bundle(api, snapshot, assets, None)
        self.assertEqual(api.writes, [])

    def test_stable_gate_uses_github_read_order_and_does_not_create_tag_on_failure(self):
        snapshot, staging = self.make_bundle(VERSION)
        assets = bundle.read_bundle(snapshot, staging)
        api = FakeGitHub()
        api.reverse_read_order = True
        with self.assertRaisesRegex(ValueError, "website select"):
            publish_bundle(api, snapshot, assets, None)
        self.assertTrue(api.release["draft"])
        self.assertIsNone(api.tag)
        self.assertFalse(any(method == "PATCH" for method, _, _ in api.writes))

    def test_reject_remote_wrong_digest_extra_asset_and_duplicate_without_mutation(self):
        snapshot, staging = self.make_bundle(BETA)
        assets = bundle.read_bundle(snapshot, staging)
        api = FakeGitHub()
        publish_bundle(api, snapshot, assets, None)
        original = copy.deepcopy(api.release["assets"])
        writes = list(api.writes)
        for altered, error in (
            ([{**original[0], "digest": "sha256:bad"}, *original[1:]], "SHA-256"),
            ([*original, {"name": "checksums.txt"}], "unexpected assets"),
            ([*original, original[0]], "duplicate"),
            (original[:-1], "missing"),
        ):
            with self.subTest(error=error):
                api.release["assets"] = altered
                with self.assertRaisesRegex(ValueError, error):
                    publish_bundle(api, snapshot, assets, None)
                self.assertEqual(api.writes, writes)

    def test_tag_resolution_validates_exact_ref_and_annotated_object(self):
        api = GitHub("owner/repo", "test")
        with patch.object(api, "request", side_effect=[
            {"ref": "refs/tags/v3.1.0", "object": {"type": "tag", "sha": SHA}},
            {"object": {"type": "commit", "sha": "b" * 40}},
        ]):
            self.assertEqual(api.tag_commit("v3.1.0"), "b" * 40)
        with patch.object(api, "request", return_value={"ref": "refs/tags/v3.1.0-other"}):
            with self.assertRaisesRegex(ValueError, "unexpected tag ref"):
                api.tag_commit("v3.1.0")

    def test_dispatch_default_no_write_and_guards_unmerged_pr_or_wrong_ref(self):
        env = {"GITHUB_REF": "refs/heads/main", "GITHUB_EVENT_NAME": "workflow_dispatch", "GITHUB_REPOSITORY": "Owner/Repo"}
        self.assertEqual(bundle.release_event(env, {}), (None, False))
        self.assertEqual(bundle.release_event(env, {"inputs": {"publish": "true"}}), (None, True))
        with self.assertRaisesRegex(ValueError, "workflow must run on main"):
            bundle.release_event({**env, "GITHUB_REF": "refs/tags/main"}, {})
        env["GITHUB_EVENT_NAME"] = "pull_request_target"
        pr = {"merged": False, "base": {"ref": NEOFORGE, "repo": {"full_name": "owner/repo"}}, "merge_commit_sha": SHA}
        with self.assertRaisesRegex(ValueError, "PR merged"):
            bundle.release_event(env, {"action": "closed", "pull_request": pr})
        pr["merged"] = True
        self.assertEqual(bundle.release_event(env, {"action": "closed", "pull_request": pr}), (pr, True))
        pr["base"]["ref"] = "main"
        with self.assertRaisesRegex(ValueError, "Unsupported"):
            bundle.release_event(env, {"action": "closed", "pull_request": pr})

    def test_duplicate_or_missing_versions_rejected(self):
        for props in ("other=3.1.0", "mod_version=3.1.0\nmod_version:3.2.0", "mod_version=3.1.0\\\n-Beta.1"):
            with self.subTest(props=props), self.assertRaises(ValueError):
                bundle.read_mod_version(props)


if __name__ == "__main__":
    unittest.main()
