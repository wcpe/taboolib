"""用内存响应验证分段边界和文件完整性，不连接仓库。"""

import hashlib
import io
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import prefetch_hytale as hytale


def response(data, content_range, status=206):
    stream = io.BytesIO(data)
    stream.status = status
    stream.headers = {"Content-Range": content_range}
    return stream


class HytaleDownloadTest(unittest.TestCase):
    def setUp(self):
        Path(".tmp").mkdir(exist_ok=True)
        self.home = Path(self.enterContext(tempfile.TemporaryDirectory(dir=".tmp")))
        self.target = self.home / "maven" / hytale.ARTIFACT
        self.get = self.enterContext(patch.object(hytale, "urlopen"))
        self.enterContext(patch.multiple(hytale, SIZE=7, CHUNK=3, SHA256=hashlib.sha256(b"abcdefg").hexdigest()))

    def download(self):
        hytale.prefetch(hytale.VERSION, self.home, self.home / "maven")

    def test_complete_ranges_and_short_tail(self):
        parts = {"bytes=0-2": b"abc", "bytes=3-5": b"def", "bytes=6-6": b"g"}

        def read(request, timeout):
            key = request.get_header("Range")
            return response(parts[key], key.replace("=", " ") + "/7")

        self.get.side_effect = read
        self.download()
        self.assertEqual(b"abcdefg", self.target.read_bytes())
        self.assertEqual(3, self.get.call_count)

    def test_reject_ignored_or_wrong_range_before_parallel_requests(self):
        for status, span in [(200, ""), (206, "bytes 3-5/7")]:
            with self.subTest(status=status):
                self.get.reset_mock()
                self.get.return_value = response(b"abc", span, status)
                with self.assertRaises(hytale.UnsupportedRange):
                    self.download()
                self.get.assert_called_once()
                self.assertFalse(self.target.exists())

    def test_retry_truncated_segment(self):
        self.get.side_effect = [response(b"a", "bytes 0-2/7"), response(b"abc", "bytes 0-2/7")]
        with patch.object(hytale.time, "sleep"):
            self.assertEqual(b"abc", hytale.fetch(0))
        self.assertEqual(2, self.get.call_count)

    def test_reject_wrong_digest_before_installing(self):
        with patch.object(hytale, "fetch", side_effect=lambda start: b"xxxxxxx"[start:start + 3]):
            with self.assertRaises(ValueError):
                self.download()
        self.assertFalse(self.target.exists())

    def test_verify_cache_without_network(self):
        cached = self.home / "caches/modules-2/files-2.1/com.hypixel/hytale-server" / hytale.VERSION / "test" / hytale.JAR
        cached.parent.mkdir(parents=True)
        cached.write_bytes(b"abcdefg")
        self.download()
        cached.write_bytes(b"invalid")
        with self.assertRaises(ValueError):
            self.download()
        self.get.assert_not_called()
        self.assertFalse(self.target.exists())
