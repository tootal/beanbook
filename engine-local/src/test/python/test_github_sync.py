"""Offline unit tests for shared engine-local/src/main/python/github_sync.py."""

from __future__ import annotations

import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest

PYTHON_SRC = Path(__file__).resolve().parents[2] / "main" / "python"
if str(PYTHON_SRC) not in sys.path:
    sys.path.insert(0, str(PYTHON_SRC))

import github_sync as gs  # noqa: E402


def _blob_sha(data: bytes) -> str:
    return hashlib.sha1(data).hexdigest()


class FakeGitHubTransport:
    def __init__(self, files: dict[str, bytes], tree_sha: str = "tree-1", truncated: bool = False):
        self.files = dict(files)
        self.tree_sha = tree_sha
        self.truncated = truncated
        self.blob_calls: list[str] = []
        self.poll_result: dict = {"status": "pending"}

    def _blob_map(self) -> dict[str, str]:
        return {p: _blob_sha(b) for p, b in self.files.items()}

    def _sha_to_bytes(self) -> dict[str, bytes]:
        return {_blob_sha(b): b for b in self.files.values()}

    def get_tree(self, owner, repo, ref, recursive, token):
        if recursive:
            entries = [
                {"path": p, "type": "blob", "sha": sha}
                for p, sha in sorted(self._blob_map().items())
            ]
            return {"sha": self.tree_sha, "truncated": self.truncated, "entries": entries}
        # Non-recursive root listing for repo config or fallback walk
        children: dict[str, dict] = {}
        prefix = "" if ref == "main" or ref == self.tree_sha else f"{ref}/"
        for path, sha in self._blob_map().items():
            if not path.startswith(prefix):
                continue
            rest = path[len(prefix) :]
            if "/" in rest:
                dirname = rest.split("/", 1)[0]
                key = f"{prefix}{dirname}"
                children[dirname] = {"path": dirname, "type": "tree", "sha": key}
            else:
                children[rest] = {"path": rest, "type": "blob", "sha": sha}
        return {"sha": ref, "truncated": False, "entries": list(children.values())}

    def get_blob(self, owner, repo, sha, token):
        self.blob_calls.append(sha)
        return self._sha_to_bytes()[sha]

    def get_commits(self, owner, repo, ref, per_page, token):
        return [
            {
                "sha": "commit-1",
                "title": "update ledger",
                "author": "alice",
                "committed_at_ms": 1700000000000,
                "tree_sha": self.tree_sha,
            }
        ]

    def get_branch_tree_sha(self, owner, repo, branch, token):
        return self.tree_sha

    def request_device_code(self, client_id):
        return {
            "device_code": "dev-123",
            "user_code": "ABCD-EFGH",
            "verification_uri": "https://github.com/login/device",
            "expires_in": 900,
            "interval": 5,
        }

    def poll_device_token(self, client_id, device_code):
        return dict(self.poll_result)

    def refresh_access_token(self, client_id, refresh_token):
        return {"access_token": "new-tok", "refresh_token": "new-ref"}

    def fetch_user(self, token):
        return {"login": "octocat", "name": "Octo"}

    def fetch_authorized_repositories(self, token):
        return [{"full_name": "octocat/ledger", "default_branch": "main", "is_private": True}]


class GitHubSyncTests(unittest.TestCase):
    def test_path_filtering_and_traversal_guards(self):
        excludes = ["documents", "!documents/index.bean", "archive/old"]
        self.assertTrue(gs.should_include_path("index.bean", excludes))
        self.assertFalse(gs.should_include_path("documents/receipt.pdf", excludes))
        self.assertTrue(gs.should_include_path("documents/index.bean", excludes))
        self.assertTrue(gs.should_traverse_directory("documents", excludes))
        self.assertFalse(gs.should_traverse_directory("archive/old", excludes))
        self.assertFalse(gs.should_include_path("../secret.bean", []))
        self.assertFalse(gs.should_include_path("/etc/passwd", []))
        self.assertFalse(gs.should_include_path(".git/config", []))
        self.assertFalse(gs.should_include_path("a\\b.bean", []))

    def test_parse_repo_config_and_filter_entry(self):
        cfg = gs.parse_repo_config(
            json.dumps(
                {
                    "rootFile": "main.bean",
                    "excludePrefixes": ["documents"],
                    "skipIncludes": ["documents/index.bean"],
                    "skipPlugins": ["my_heavy_plugin"],
                    "pythonDirs": ["plugins"],
                }
            )
        )
        self.assertEqual(cfg["rootFile"], "main.bean")
        src = (
            'option "title" "Test"\n'
            'include "documents/index.bean"\n'
            'include "accounts/cash.bean"\n'
            'plugin "my_heavy_plugin" "cfg"\n'
        )
        out = gs.build_filtered_entry(src, cfg["skipIncludes"], cfg["skipPlugins"])
        self.assertIn('; [github-sync skipped] include "documents/index.bean"', out)
        self.assertIn('include "accounts/cash.bean"', out)
        self.assertIn('; [github-sync skipped] plugin "my_heavy_plugin" "cfg"', out)

    def test_device_poll_states(self):
        self.assertEqual(gs._parse_device_poll({"error": "authorization_pending"})["status"], "pending")
        self.assertEqual(gs._parse_device_poll({"error": "slow_down", "interval": 10})["status"], "slow_down")
        self.assertEqual(gs._parse_device_poll({"error": "expired_token"})["status"], "expired")
        self.assertEqual(gs._parse_device_poll({"error": "access_denied"})["status"], "denied")
        auth = gs._parse_device_poll({"access_token": "tok_abc"})
        self.assertEqual(auth["status"], "authorized")
        self.assertEqual(auth["token"]["access_token"], "tok_abc")

    def test_incremental_sync_three_rounds(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "ledger"
            manifest = Path(tmp) / "manifest.json"
            repo_cfg = json.dumps(
                {
                    "rootFile": "index.bean",
                    "excludePrefixes": ["documents", "!documents/keep.txt"],
                    "skipIncludes": ["documents/skip.bean"],
                }
            ).encode("utf-8")
            initial = {
                "index.bean": b'include "accounts.bean"\ninclude "documents/skip.bean"\n',
                "accounts.bean": b"2026-01-01 open Assets:Cash CNY\n",
                "documents/big.pdf": b"%PDF-1.4",
                "documents/keep.txt": b"keep",
                ".beanbook-sync.json": repo_cfg,
            }
            tx = FakeGitHubTransport(initial, tree_sha="tree-v1")
            cfg = gs.SyncConfig(repo="octocat/ledger", branch="main")

            # Round 1: initial full sync respecting repo config
            r1 = gs.sync_repository(cfg, "tok", root, manifest, transport=tx)
            self.assertEqual(r1["downloaded"], 4)  # excludes documents/big.pdf
            self.assertEqual(r1["skipped"], 0)
            self.assertEqual(r1["deleted"], 0)
            self.assertEqual(r1["effective_root"], ".beanbook-entry.bean")
            self.assertTrue((root / ".beanbook-entry.bean").is_file())
            self.assertFalse((root / "documents/big.pdf").exists())
            self.assertTrue((root / "documents/keep.txt").is_file())
            mf = json.loads(manifest.read_text(encoding="utf-8"))
            self.assertEqual(mf["treeSha"], "tree-v1")
            self.assertIn("syncedAtEpochMs", mf)
            self.assertIn("files", mf)

            # Round 2: no changes -> skip everything, zero blob fetches
            tx.blob_calls.clear()
            r2 = gs.sync_repository(cfg, "tok", root, manifest, transport=tx)
            self.assertEqual(r2["downloaded"], 0)
            self.assertEqual(r2["skipped"], 4)
            self.assertEqual(r2["deleted"], 0)
            # Only .beanbook-sync.json is read once for config check
            self.assertEqual(len(tx.blob_calls), 1)

            # Round 3: update one file, delete one file
            tx.files["accounts.bean"] = b"2026-01-01 open Assets:Cash CNY\n2026-01-02 open Assets:Bank CNY\n"
            del tx.files["documents/keep.txt"]
            tx.tree_sha = "tree-v2"
            r3 = gs.sync_repository(cfg, "tok", root, manifest, transport=tx)
            self.assertEqual(r3["downloaded"], 1)
            self.assertEqual(r3["deleted"], 1)
            self.assertFalse((root / "documents/keep.txt").exists())
            self.assertIn("Assets:Bank", (root / "accounts.bean").read_text(encoding="utf-8"))
            self.assertEqual(gs.read_manifest(manifest)["treeSha"], "tree-v2")

    def test_handle_request_dispatch(self):
        tx = FakeGitHubTransport({"index.bean": b""}, tree_sha="t99")
        r = gs.handle_request({"action": "device_start"}, transport=tx)
        self.assertTrue(r["ok"])
        self.assertEqual(r["data"]["user_code"], "ABCD-EFGH")
        st = gs.handle_request({"action": "cloud_status", "repo": "octocat/ledger", "branch": "main"}, transport=tx)
        self.assertTrue(st["ok"])
        self.assertEqual(st["data"]["head_tree_sha"], "t99")


if __name__ == "__main__":
    unittest.main()
