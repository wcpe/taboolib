"""在发布前补齐仍可能被缓存页面引用的版本化资源。"""

import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tarfile
import time
import zipfile

# 线上 HTML 的 max-age 为 600 秒。按资源被替换的时间计时，兼顾连续发布和回滚。
GRACE_SECONDS = 30 * 60
HISTORY = "assets/retired.json"
VERSIONED = re.compile(
    r"assets/js/[\w~-]+\.[0-9a-f]{8}\.js(?:\.LICENSE\.txt)?"
    r"|assets/css/[\w~-]+\.[0-9a-f]{8}\.css"
    r"|(?:search-doc|lunr-index)-[0-9]{13}\.json"
)


def last_deployment(runs, repository):
    # 同一提交可先后发布主站、PR 预览和恢复版本，各自的索引名不同。
    candidates = (
        run for run in runs
        if run["event"] in ("push", "workflow_dispatch")
        and run["head_branch"] == "main" and run["conclusion"] == "success"
        and run["head_repository"]["full_name"] == repository
    )
    return max(candidates, key=lambda run: run["updated_at"], default=None)


def previous_site(repository):
    def api(path):
        return subprocess.check_output(["gh", "api", f"repos/{repository}/actions/{path}"])

    runs = json.loads(api("workflows/docs-sync.yml/runs?branch=main&status=success&per_page=50"))
    previous = last_deployment(runs["workflow_runs"], repository)
    if not previous:
        return None

    run_id = previous["id"]
    artifacts = json.loads(api(f"runs/{run_id}/artifacts?name=github-pages"))
    for artifact in artifacts["artifacts"]:
        if artifact["name"] == "github-pages" and not artifact["expired"]:
            print(f"使用上次成功发布的站点，运行编号 {run_id}")
            with zipfile.ZipFile(io.BytesIO(api(f"artifacts/{artifact['id']}/zip"))) as bundle:
                return bundle.read("artifact.tar")
    print(f"::warning::上次发布 {run_id} 的 Pages 产物已过期或被删除，无法补齐旧资源")
    return None


def carry_over(archive, current, now):
    # 只读取白名单内的普通文件。旧 HTML、无版本索引和 PR 自带的静态文件不参与合并。
    entries = {item.name.removeprefix("./"): item for item in archive if item.isfile()}
    retired = json.load(archive.extractfile(entries[HISTORY])) if HISTORY in entries else {}
    for name, item in entries.items():
        if name in current or not VERSIONED.fullmatch(name):
            continue
        since = retired.get(name, now)
        if 0 <= now - since < GRACE_SECONDS:
            yield name, since, archive.extractfile(item).read()


def prepare(site, previous, now):
    history = {}
    if previous is not None:
        current = {path.relative_to(site).as_posix() for path in site.rglob("*")}
        with tarfile.open(fileobj=io.BytesIO(previous), mode="r:") as archive:
            for name, since, content in carry_over(archive, current, now):
                target = site / name
                target.parent.mkdir(parents=True, exist_ok=True)
                with target.open("xb") as output:
                    output.write(content)
                history[name] = since

    # 清单由 main 生成，不能让新站点携带的清单给旧文件续期。
    manifest = site / HISTORY
    manifest.parent.mkdir(parents=True, exist_ok=True)
    manifest.write_text(json.dumps(history, sort_keys=True), encoding="utf-8")
    print(f"为旧页面保留 {len(history)} 个资源")


if __name__ == "__main__":
    prepare(Path(sys.argv[1]), previous_site(os.environ["GITHUB_REPOSITORY"]), int(time.time()))
