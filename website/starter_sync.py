"""从 WCPE Starter 的最新正式版生成文档站依赖更新草稿。"""

import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import tarfile
from urllib.request import urlopen

SOURCE = "wcpe/taboolib-starter"
TARGET = "wcpe/taboolib"
PACKAGE = "@wcpe/taboolib-starter"
VERSION = r"(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}"
MANIFEST = Path("website/package.json")
LOCK = Path("website/pnpm-lock.yaml")


def run(*args):
    return subprocess.check_output(args, text=True).strip()


def archive(version):
    if not re.fullmatch(VERSION, version):
        raise ValueError("只接受完整正式版本号")
    return Path("website/vendor") / f"wcpe-taboolib-starter-{version}.tgz"


def current_version(manifest=None):
    if manifest is None:
        manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
    spec = manifest["dependencies"][PACKAGE]
    match = re.fullmatch(rf"file:vendor/wcpe-taboolib-starter-({VERSION})\.tgz", spec)
    if not match:
        raise ValueError("请先核对文档站的 Starter 依赖格式")
    return match[1]


def is_newer(version, current):
    return tuple(map(int, version.split("."))) > tuple(map(int, current.split(".")))


def upgrade(release, current):
    tag = release["tag_name"]
    if release["draft"] or release["prerelease"] or not re.fullmatch("v" + VERSION, tag):
        return None
    version = tag[1:]
    if not is_newer(version, current):
        return None
    assets = [a for a in release["assets"] if a["name"] == archive(version).name]
    if len(assets) != 1 or assets[0]["state"] != "uploaded":
        raise ValueError("缺少唯一且上传完成的 Starter 压缩包")
    digest = assets[0].get("digest") or ""
    if not re.fullmatch("sha256:[0-9a-f]{64}", digest):
        raise ValueError("发布附件缺少 SHA-256 摘要")
    return version, digest


def branch(version):
    return f"chore/starter-v{version}"


def already_proposed(version):
    # 已关闭但未合并的 PR 视作维护者拒绝本版本，不能反复创建。
    query = f"repos/{TARGET}/pulls?state=all&base=main&head=wcpe:{branch(version)}"
    return bool(json.loads(run("gh", "api", query)))


def check():
    latest = json.loads(run("gh", "api", f"repos/{SOURCE}/releases/latest"))
    candidate = upgrade(latest, current_version())
    if not candidate or already_proposed(candidate[0]):
        print("无待提交的 Starter 正式版")
        return
    version, digest = candidate
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
        print(f"version={version}\ndigest={digest}", file=output)


def verify_package(data, version, digest):
    if "sha256:" + hashlib.sha256(data).hexdigest() != digest:
        raise ValueError("Starter 附件摘要不匹配")
    # 不解包、不执行依赖中的脚本。只检查包内元数据和入口。
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as tar:
        members = tar.getmembers()
        if any(not item.isfile() or not item.name.startswith("package/") or
               ".." in Path(item.name).parts for item in members):
            raise ValueError("Starter 压缩包中存在异常条目")
        names = {item.name for item in members}
        if len(names) != len(members) or not {"package/package.json", "package/dist/index.js", "package/dist/index.d.ts"} <= names:
            raise ValueError("Starter 压缩包入口缺失或存在重复文件")
        manifest = json.load(tar.extractfile("package/package.json"))
        if manifest["name"] != PACKAGE or manifest["version"] != version:
            raise ValueError("Starter 包名或版本与发布记录不符")


def update(version, digest):
    package = archive(version)
    manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
    current = current_version(manifest)
    if not is_newer(version, current):
        raise ValueError("目标版本必须高于文档站当前版本")
    old = archive(current)
    url = f"https://github.com/{SOURCE}/releases/download/v{version}/{package.name}"
    with urlopen(url, timeout=60) as response:
        data = response.read()
    verify_package(data, version, digest)
    manifest["dependencies"][PACKAGE] = "file:vendor/" + package.name
    package.write_bytes(data)
    MANIFEST.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    subprocess.run(["pnpm", "install", "--lockfile-only",
                    "--no-frozen-lockfile", "--ignore-scripts"], cwd=MANIFEST.parent, check=True)
    old.unlink()


def propose(version, digest):
    package = archive(version)
    if current_version() != version:
        raise ValueError("待提交的 Starter 版本不符")
    if already_proposed(version):
        return
    verify_package(package.read_bytes(), version, digest)
    ref = "refs/heads/" + branch(version)
    old = json.loads(run("git", "show", "HEAD:website/package.json"))
    old_path = archive(current_version(old))
    run("git", "add", "--", str(old_path), str(package), str(MANIFEST), str(LOCK))
    paths = set(run("git", "diff", "--cached", "--no-renames", "--name-only").splitlines())
    if paths != set(map(str, (MANIFEST, LOCK, old_path, package))):
        raise ValueError("暂存区与预期的四个依赖文件不符")
    title = f"chore(docs): 更新 TabooLib Starter 至 {version}"
    link = f"https://github.com/{SOURCE}/releases/tag/v{version}"

    def git(*args):
        return run("git", "-c", "credential.helper=!gh auth git-credential", *args)

    # 上次推送后若建 PR 失败，只有原分支内容完全相同才允许接续。
    if git("ls-remote", "--heads", "origin", ref):
        git("fetch", "--no-tags", "origin", ref)
        if git("rev-parse", "FETCH_HEAD^{tree}") != git("write-tree"):
            raise ValueError("同名分支已有其他改动，请人工核对")
    else:
        git("-c", "user.name=github-actions[bot]", "-c",
            "user.email=41898282+github-actions[bot]@users.noreply.github.com",
            "commit", "-m", title, "-m", f"同步 Starter 正式版 v{version} 的生成器包和文档站依赖锁文件。")
        git("push", "origin", f"HEAD:{ref}")
    body = (f"同步 [Starter v{version}]({link}) 的正式附件和 pnpm 锁文件。\n\n"
            f"附件摘要为 `{digest}`。请检查 Docs Sync 的四种下载测试，确认后再手动合并。")
    print(run("gh", "pr", "create", "--repo", TARGET, "--draft", "--base", "main",
              "--head", branch(version), "--title", title, "--body", body))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("step", choices=["check", "update", "propose"])
    action = parser.parse_args().step
    if action == "check":
        check()
    elif action == "update":
        update(os.environ["VERSION"], os.environ["DIGEST"])
    else:
        propose(os.environ["VERSION"], os.environ["DIGEST"])
