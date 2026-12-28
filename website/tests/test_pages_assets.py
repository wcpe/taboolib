import io
import json
import tarfile
import unittest

from pages_assets import GRACE_SECONDS, HISTORY, carry_over, last_deployment

SCRIPT = "assets/js/main.be856853.js"
CHUNK = "assets/js/905.2aceec40.js"
STYLE = "assets/css/styles.9b17bfac.css"


def retained(files, *, current=(), now=10000, symlink=None):
    # 用内存模拟 Pages 的 artifact.tar，保留实际归档使用的 ./ 前缀。
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode="w") as archive:
        for name, contents in files.items():
            entry = tarfile.TarInfo("./" + name)
            entry.size = len(contents)
            archive.addfile(entry, io.BytesIO(contents))
        if symlink:
            link = tarfile.TarInfo("./" + symlink)
            link.type = tarfile.SYMTYPE
            link.linkname = "./index.html"
            archive.addfile(link)

    buffer.seek(0)
    with tarfile.open(fileobj=buffer) as archive:
        return {name: (since, value) for name, since, value in carry_over(archive, current, now)}


class PagesAssetsTest(unittest.TestCase):
    def test_previous_successful_main_deployment(self):
        """主线推送和手动发布共用历史，排除 PR 检查、其他分支和失败运行。"""
        push = dict(event="push", head_branch="main", conclusion="success",
                    head_repository={"full_name": "wcpe/taboolib"}, updated_at="2026-12-28T07:05:00Z")
        manual = dict(push, event="workflow_dispatch", updated_at="2026-12-28T07:08:00Z")
        newer = dict(push, updated_at="2026-12-28T07:11:00Z")
        skipped = [dict(newer, event="pull_request"), dict(newer, head_branch="preview"),
                   dict(newer, conclusion="failure"), dict(newer, head_repository={"full_name": "other/repo"})]
        self.assertIsNone(last_deployment(skipped, "wcpe/taboolib"))
        self.assertIs(last_deployment([manual, *skipped, push], "wcpe/taboolib"), manual)

    def test_legacy_site_without_history(self):
        """首次切换保留入口、动态分块、样式、许可证和成对的版本化索引。"""
        assets = {
            SCRIPT: b"main", SCRIPT + ".LICENSE.txt": b"license", CHUNK: b"chunk",
            "assets/js/runtime~main.8755c6ab.js": b"runtime", STYLE: b"css",
            "search-doc-1798441629047.json": b"docs", "lunr-index-1798441629047.json": b"lunr",
        }
        self.assertEqual(retained(assets), {key: (10000, value) for key, value in assets.items()})

    def test_current_site_wins_and_other_files_are_excluded(self):
        """旧站不能覆盖新站，也不能恢复旧页面、无版本索引、标记文件或链接。"""
        files = dict.fromkeys([
            SCRIPT, "index.html", "docs/overview/index.html", "CNAME", "search-doc.json", "lunr-index.json",
            "docs-sync-check.txt", "assets/js/main.js", "../" + CHUNK, "assets/js/../main.be856853.js",
        ], b"old")
        self.assertEqual(retained(files, current={SCRIPT}, symlink=CHUNK), {})

    def test_repeated_deployments_do_not_extend_expiry(self):
        """连续发布沿用首次替换时间，刚被新版替换的分块独立计时。"""
        history = json.dumps({SCRIPT: 10000}).encode()
        files = {HISTORY: history, SCRIPT: b"main", CHUNK: b"chunk"}
        expiry = 10000 + GRACE_SECONDS
        self.assertEqual(retained(files, now=expiry - 1)[SCRIPT], (10000, b"main"))
        self.assertEqual(retained(files, now=expiry), {CHUNK: (expiry, b"chunk")})
        self.assertEqual(retained(files, current={SCRIPT}, now=10001), {CHUNK: (10001, b"chunk")})
