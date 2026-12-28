"""为 CI 分段预取服务端构件，并校验 GitHub Actions 缓存中的 Gradle 原件。"""

import hashlib
import json
import logging
import re
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from http.client import HTTPException
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.error import HTTPError
from urllib.request import Request, urlopen

REPOSITORY = "https://repo.tabooproject.org/repository/releases"
CHUNK = 2 * 1024 * 1024
# Hytale 和 NMS 两个项目同时预取，各项目内的构件共用一个连接池。
WORKERS = 6
LOG = logging.getLogger(__name__)


@dataclass(frozen=True)
class Jar:
    coordinate: str
    size: int
    sha256: str
    gradle_hash: str

    def __post_init__(self):
        if not re.fullmatch(r"[0-9a-f]{40}", self.gradle_hash):
            raise ValueError(f"{self.coordinate} 的 Gradle 缓存目录名无效")

    @property
    def filename(self):
        _, name, version, *classifier = self.coordinate.split(":")
        return "-".join([name, version, *classifier]) + ".jar"

    @property
    def maven_path(self):
        group, name, version, *_ = self.coordinate.split(":")
        return f"{group.replace('.', '/')}/{name}/{version}/{self.filename}"

    @property
    def cache_dir(self):
        group, name, version, *_ = self.coordinate.split(":")
        return f"caches/modules-2/files-2.1/{group}/{name}/{version}/{self.gradle_hash}"

    @property
    def cache_path(self):
        return f"{self.cache_dir}/{self.filename}"

    def cached(self, home):
        path = home / self.cache_path
        if not path.is_file():
            return False
        with path.open("rb") as source:
            if path.stat().st_size != self.size or hashlib.file_digest(source, "sha256").hexdigest() != self.sha256:
                raise ValueError(f"{self.filename} 缓存校验失败")
        return True


class UnsupportedRange(Exception):
    """仓库未按请求返回分段。"""


def fetch(jar, start):
    end = min(start + CHUNK, jar.size) - 1
    request = Request(f"{REPOSITORY}/{jar.maven_path}", headers={
        "Range": f"bytes={start}-{end}", "Accept-Encoding": "identity"
    })
    for attempt in range(2):
        try:
            began = time.monotonic()
            with urlopen(request, timeout=30) as response:
                headers_at = time.monotonic()
                expected = f"bytes {start}-{end}/{jar.size}"
                if response.status != 206 or response.headers.get("Content-Range") != expected:
                    raise UnsupportedRange("仓库未返回请求的字节范围")
                data = response.read(end - start + 2)
                if len(data) != end - start + 1:
                    raise OSError("分段长度异常")
                if start == 0:
                    LOG.info("%s 首段响应头耗时 %.2f 秒，读取 %d 字节耗时 %.2f 秒",
                             jar.filename, headers_at - began, len(data), time.monotonic() - headers_at)
                return data
        except (OSError, HTTPException) as error:
            if attempt or (isinstance(error, HTTPError) and error.code < 500):
                raise
            time.sleep(1)


def prefetch(jar, home, maven_local, pool):
    if jar.cached(home):
        LOG.info("已验证 %s 缓存，跳过分段请求", jar.filename)
        return
    started = time.monotonic()
    target = maven_local / jar.maven_path
    target.parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=target.parent) as directory:
        candidate = Path(directory) / jar.filename
        digest = hashlib.sha256()
        # 用真实首段确认仓库支持范围请求，再按偏移顺序拼接并验证整包。
        first = pool.submit(fetch, jar, 0).result()
        with candidate.open("wb") as out:
            out.write(first)
            digest.update(first)
            for data in pool.map(lambda offset: fetch(jar, offset), range(CHUNK, jar.size, CHUNK), timeout=300):
                digest.update(data)
                out.write(data)
        if digest.hexdigest() != jar.sha256:
            raise ValueError(f"{jar.filename} 文件 SHA-256 校验失败")
        candidate.replace(target)
    LOG.info("%s 分段下载校验通过，%d 字节，耗时 %.1f 秒", jar.filename, jar.size, time.monotonic() - started)


def prepare(jars, home, maven_local):
    # 文件拼接不能占用网络连接池的线程，否则会互相等待。
    with ThreadPoolExecutor(max_workers=WORKERS) as pool, ThreadPoolExecutor(max_workers=2) as writers:
        pending = [(jar, writers.submit(prefetch, jar, home, maven_local, pool)) for jar in jars]
        for jar, future in pending:
            try:
                future.result()
            except (UnsupportedRange, OSError, HTTPException) as error:
                LOG.warning("%s 分段下载不可用，交由 Gradle 正常下载（%s）", jar.filename, error)


def verify(jars, home, *, required):
    for jar in jars:
        if not jar.cached(home):
            if required:
                raise FileNotFoundError(jar.filename)
            LOG.warning("未解析 %s，跳过保存不完整的服务端缓存", jar.filename)
            return False
        LOG.info("已验证 %s 的大小及 SHA-256", jar.filename)
    return True


def main(command, *args):
    manifest = json.loads(Path(__file__).with_suffix(".json").read_text(encoding="utf-8"))
    jars = {key: Jar(key, **value) for key, value in manifest.items()}
    if command == "paths":
        # setup-gradle 按哈希目录列表计算依赖缓存键，留下空目录仍会命中旧归档。
        print("exclude<<EOF")
        for jar in jars.values():
            print(jar.cache_dir)
        print("EOF")
        print("paths<<EOF")
        for jar in jars.values():
            print("~/.gradle/" + jar.cache_path)
        print("EOF")
    elif command == "verify":
        verify(jars.values(), Path(args[0]), required=True)
    elif command == "check-save":
        if verify(jars.values(), Path(args[0]), required=False):
            print("complete=true")
    elif command == "prepare":
        home, local, *coordinates = args
        prepare([jars[c] for c in coordinates if c in jars], Path(home), Path(local))
    else:
        raise ValueError("未知操作")


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    main(*sys.argv[1:])
