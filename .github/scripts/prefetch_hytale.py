"""仅为 CI 准备 Hytale 的 Maven 本地候选文件，实际依赖仍由 Gradle 解析。"""

import hashlib
import logging
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from http.client import HTTPException
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.error import HTTPError
from urllib.request import Request, urlopen

VERSION = "1.0.0"
SIZE = 83_624_919
SHA256 = "b97e77918adc0f510129aca199369e8b7749ce93a0a42881571a9b62c8d12b13"
JAR = f"hytale-server-{VERSION}.jar"
ARTIFACT = f"com/hypixel/hytale-server/{VERSION}/{JAR}"
URL = f"https://repo.tabooproject.org/repository/releases/{ARTIFACT}"
CHUNK = 2 * 1024 * 1024
WORKERS = 8
LOG = logging.getLogger(__name__)


class UnsupportedRange(Exception):
    """仓库未按请求返回分段。"""


def fetch(start):
    end = min(start + CHUNK, SIZE) - 1
    request = Request(URL, headers={"Range": f"bytes={start}-{end}", "Accept-Encoding": "identity"})
    for attempt in range(2):
        try:
            began = time.monotonic()
            with urlopen(request, timeout=30) as response:
                headers_at = time.monotonic()
                if response.status != 206 or response.headers.get("Content-Range") != f"bytes {start}-{end}/{SIZE}":
                    raise UnsupportedRange("仓库未返回请求的字节范围")
                data = response.read(end - start + 2)
                if len(data) != end - start + 1:
                    raise OSError("分段长度异常")
                if start == 0:
                    LOG.info("Hytale 首段响应头耗时 %.2f 秒，读取 %d 字节耗时 %.2f 秒",
                             headers_at - began, len(data), time.monotonic() - headers_at)
                return data
        except (OSError, HTTPException) as error:
            if attempt or (isinstance(error, HTTPError) and error.code < 500):
                raise
            time.sleep(1)


def prefetch(version, gradle_home, maven_local):
    if version != VERSION:
        LOG.info("Hytale 版本已变更，交由 Gradle 解析")
        return
    cache = gradle_home / "caches/modules-2/files-2.1/com.hypixel/hytale-server" / VERSION
    for cached in cache.glob(f"*/{JAR}"):
        with cached.open("rb") as source:
            if hashlib.file_digest(source, "sha256").hexdigest() != SHA256:
                raise ValueError("Hytale 的 Gradle 缓存校验失败")
        LOG.info("已验证 Hytale 的 Gradle 缓存，跳过分段请求")
        return

    started = time.monotonic()
    target = maven_local / ARTIFACT
    target.parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=target.parent) as directory:
        candidate = Path(directory) / JAR
        digest = hashlib.sha256()
        # 先用真实首段确认仓库支持范围请求，避免不支持时并发请求整包。
        first = fetch(0)
        with candidate.open("wb") as out, ThreadPoolExecutor(max_workers=WORKERS) as pool:
            out.write(first)
            digest.update(first)
            # map 按偏移顺序交付，慢分段不会阻止空闲线程领取下一个分段。
            for data in pool.map(fetch, range(CHUNK, SIZE, CHUNK), timeout=210):
                digest.update(data)
                out.write(data)
        if digest.hexdigest() != SHA256:
            raise ValueError("Hytale 文件 SHA-256 校验失败")
        candidate.replace(target)
    LOG.info("Hytale 分段下载校验通过，%d 字节，耗时 %.1f 秒", SIZE, time.monotonic() - started)


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    try:
        prefetch(sys.argv[1], Path(sys.argv[2]), Path(sys.argv[3]))
    except (UnsupportedRange, OSError, HTTPException) as error:
        LOG.warning("Hytale 分段下载不可用，交由 Gradle 正常下载（%s）", error)
