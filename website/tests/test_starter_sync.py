"""用内存中的发布记录与归档验证同步边界，不访问 GitHub。"""

import hashlib
import io
import json
import tarfile
import unittest
from unittest.mock import patch

import starter_sync as sync


def release(version="0.10.0"):
    return dict(tag_name="v" + version, draft=False, prerelease=False, assets=[
        dict(name=sync.archive(version).name, state="uploaded", digest="sha256:" + "a" * 64)
    ])


def package(name=sync.PACKAGE, version="0.10.0"):
    content = io.BytesIO()
    with tarfile.open(fileobj=content, mode="w:gz") as archive:
        manifest = json.dumps(dict(name=name, version=version)).encode()
        for filename, data in [("package.json", manifest), ("dist/index.js", b"js"), ("dist/index.d.ts", b"ts")]:
            member = tarfile.TarInfo("package/" + filename)
            member.size = len(data)
            archive.addfile(member, io.BytesIO(data))
    data = content.getvalue()
    return data, "sha256:" + hashlib.sha256(data).hexdigest()


class StarterSyncTest(unittest.TestCase):
    def test_compares_numeric_versions(self):
        self.assertEqual(sync.upgrade(release(), "0.9.9"), ("0.10.0", "sha256:" + "a" * 64))
        for current in ("0.10.0", "1.0.0"):
            self.assertIsNone(sync.upgrade(release(), current))

    def test_ignores_non_stable_releases(self):
        for fields in ({"draft": True}, {"prerelease": True}, {"tag_name": "v1.0.0-rc.1"},
                       {"tag_name": "latest"}, {"tag_name": "v1.2.3\nbranch=main"}):
            self.assertIsNone(sync.upgrade({**release(), **fields}, "0.1.0"))

    def test_requires_unique_uploaded_asset_with_digest(self):
        asset = release()["assets"][0]
        for assets in ([], [asset, asset], [{**asset, "state": "new"}], [{**asset, "digest": None}]):
            with self.assertRaises(ValueError):
                sync.upgrade({**release(), "assets": assets}, "0.1.0")

    def test_package_identity_and_digest(self):
        data, digest = package()
        sync.verify_package(data, "0.10.0", digest)
        for content, expected in ((data + b"!", digest), package("wrong"), package(version="0.9.0")):
            with self.assertRaises(ValueError):
                sync.verify_package(content, "0.10.0", expected)

    @patch("starter_sync.run")
    def test_respects_open_and_previously_closed_requests(self, run):
        for state in ("open", "closed"):
            run.return_value = json.dumps([{"state": state}])
            self.assertTrue(sync.already_proposed("0.10.0"))
        run.return_value = "[]"
        self.assertFalse(sync.already_proposed("0.10.0"))


if __name__ == "__main__":
    unittest.main()
