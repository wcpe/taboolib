"""用内存响应验证分段边界和缓存完整性，不连接仓库。"""

import hashlib
import io
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import server_jars as server


def response(data, content_range, status=206):
    stream = io.BytesIO(data)
    stream.status = status
    stream.headers = {"Content-Range": content_range}
    return stream


class ServerJarTest(unittest.TestCase):
    def setUp(self):
        Path(".tmp").mkdir(exist_ok=True)
        self.home = Path(self.enterContext(tempfile.TemporaryDirectory(dir=".tmp")))
        self.jar = server.Jar("ink.ptms.core:v12104:12104:mapped", 7, hashlib.sha256(b"abcdefg").hexdigest(), "a" * 40)
        self.other = server.Jar("ink.ptms.core:v11604:11604", 7, self.jar.sha256, "b" * 40)
        self.local = self.home / "maven"
        self.get = self.enterContext(patch.object(server, "urlopen"))
        self.enterContext(patch.object(server, "CHUNK", 3))

    def test_both_classifiers_and_short_tail(self):
        parts = {"bytes=0-2": b"abc", "bytes=3-5": b"def", "bytes=6-6": b"g"}

        def read(request, timeout):
            key = request.get_header("Range")
            return response(parts[key], key.replace("=", " ") + "/7")

        self.get.side_effect = read
        server.prepare([self.jar, self.other], self.home, self.local)
        for path in ["ink/ptms/core/v12104/12104/v12104-12104-mapped.jar", "ink/ptms/core/v11604/11604/v11604-11604.jar"]:
            self.assertEqual(b"abcdefg", (self.local / path).read_bytes())
        self.assertEqual(6, self.get.call_count)

    def test_reject_ignored_or_wrong_range_before_parallel_requests(self):
        for status, span in [(200, ""), (206, "bytes 3-5/7")]:
            with self.subTest(status=status):
                self.get.reset_mock()
                self.get.return_value = response(b"abc", span, status)
                with self.assertRaises(server.UnsupportedRange):
                    server.fetch(self.jar, 0)
                self.get.assert_called_once()

    def test_retry_truncated_segment(self):
        self.get.side_effect = [response(b"a", "bytes 0-2/7"), response(b"abc", "bytes 0-2/7")]
        with patch.object(server.time, "sleep"):
            self.assertEqual(b"abc", server.fetch(self.jar, 0))
        self.assertEqual(2, self.get.call_count)

    def test_reject_wrong_digest_before_installing(self):
        with patch.object(server, "fetch", side_effect=lambda jar, start: b"xxxxxxx"[start:start + 3]):
            with self.assertRaises(ValueError):
                server.prepare([self.jar], self.home, self.local)
        self.assertFalse((self.local / self.jar.maven_path).exists())

    def test_failed_range_only_falls_back_for_that_file(self):
        def read(jar, start):
            if jar == self.other:
                raise server.UnsupportedRange()
            return b"abcdefg"[start:start + 3]

        with patch.object(server, "fetch", side_effect=read), patch.object(server, "LOG"):
            server.prepare([self.jar, self.other], self.home, self.local)
        self.assertEqual(b"abcdefg", (self.local / self.jar.maven_path).read_bytes())
        self.assertFalse((self.local / self.other.maven_path).exists())

    def test_exclude_only_the_artifact_directory(self):
        directory = "caches/modules-2/files-2.1/ink.ptms.core/v12104/12104/" + "a" * 40
        self.assertEqual(directory, self.jar.cache_dir)
        self.assertEqual(directory + "/v12104-12104-mapped.jar", self.jar.cache_path)
        for invalid in ["", "*", "..", "a" * 39]:
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                server.Jar(self.jar.coordinate, 7, self.jar.sha256, invalid)

    def test_verify_exact_cache_without_network(self):
        directory = self.home / self.jar.cache_dir
        directory.mkdir(parents=True)
        (directory / "v12104-12104-universal.jar").write_bytes(b"abcdefg")
        self.assertFalse(self.jar.cached(self.home))
        cached = directory / self.jar.filename
        cached.write_bytes(b"abcdefg")
        server.prepare([self.jar], self.home, self.local)
        cached.write_bytes(b"invalid")
        with self.assertRaises(ValueError):
            server.prepare([self.jar], self.home, self.local)
        self.get.assert_not_called()
        self.assertFalse(self.local.exists())

    def test_unknown_version_uses_gradle(self):
        server.main("prepare", self.home, self.local, "com.hypixel:hytale-server:2.0.0")
        self.get.assert_not_called()

    def test_incomplete_cache_is_not_saved_and_cannot_be_restored(self):
        cached = self.home / self.other.cache_path
        cached.parent.mkdir(parents=True)
        cached.write_bytes(b"abcdefg")
        with patch.object(server, "LOG"):
            self.assertFalse(server.verify([self.other, self.jar], self.home, required=False))
        with self.assertRaises(FileNotFoundError):
            server.verify([self.other, self.jar], self.home, required=True)
