"""在隔离的本地测试服中验证共享提供者。测试结果由插件写出，控制台仅用于排障。"""

import argparse
import hashlib
import json
import os
import re
import shutil
import socket
import subprocess
import tempfile
import time
from pathlib import Path
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
BUKKIT = ("SharedAlpha", "SharedBeta")
PROXIES = ("ProxyAlpha", "ProxyBeta")
STOP = {"bukkit": "stop", "velocity": "shutdown", "bungee": "end", "afybroker": "stop"}


def unescape(value):
    # Java Properties 对空格、分隔符及非拉丁字符做转义。
    def convert(match):
        token = match.group(1)
        if token.startswith("u") and len(token) == 5:
            return chr(int(token[1:], 16))
        return {"t": "\t", "r": "\r", "n": "\n", "f": "\f"}.get(token, token)
    return re.sub(r"\\(u[0-9a-fA-F]{4}|.)", convert, value)


def read_record(path):
    if not path.is_file():
        return {}
    values = {}
    for line in path.read_text("latin-1").splitlines():
        if line and not line.startswith("#") and "=" in line:
            key, raw = re.split(r"(?<!\\)=", line, maxsplit=1)
            values[unescape(key)] = unescape(raw)
    return values


def metadata(file, name):
    with ZipFile(file) as jar:
        lines = jar.read(f"META-INF/taboolib/{name}.properties").decode().splitlines()
        return dict(line.split("=", 1) for line in lines if "=" in line and not line.startswith("#"))


def missing_checks(args, plugin, record, live):
    # 部分回调由服务端异步触发，驱动还需防止插件漏跑整组断言却返回成功。
    if plugin in PROXIES:
        required = {"load", "enable", "active", "framework", "config", "resource", "modules",
                    "task", "language", "peer", "event", "chain", "disable", "shutdown"}
        if args.proxy_kether:
            required.update({"ketherBuiltin", "ketherLocale"})
        return sorted(required - record.keys())
    required = {
        "load", "enable", "active", "disable", "shutdown", "framework", "resource", "config", "configReload", "language",
        "queuedTask", "periodicOwner", "async", "callbackCounts", "commandCallback", "serverEventOwner",
        "internalOwner", "lateModule", "provider", "peer", "classFinder", "ketherBuiltin", "ketherAction",
        "ketherPeerAction", "ketherProperty", "ketherWorkspace", "ketherLocale", "packetRegistration",
        "chainStart", "chainResumed", "chainAsync", "chainGlobal", "chainResult", "ketherSettings", "classLookup",
    }
    if args.mixed:
        required.add("standalone")
        if plugin == "SharedAlpha":
            required.add("independentCleanup")
    if plugin == "SharedAlpha":
        required.update({"ketherOverride", "disablePeer", "staleContainer", "unregisterListener", "unregisterCommand",
                         "unregisterKether", "ketherRestored", "watcherSurvived", "afterDisable", "chainCleanup",
                         "unregisterPermission"})
        if args.extended:
            required.add("TestIncision")
    if args.player:
        required.update({"playerJoin.1", "region.1", "ketherWait.1", "packetHandshake.0", "packetOutbound.0", "packetInbound.0"})
        required.add("disabledOnline" if live and plugin == "SharedBeta" else "playerQuit.1")
        if plugin == "SharedAlpha":
            if args.extended:
                required.update({"TestSimpleAi", "TestDataSerializer"})
            if live:
                required.add("menuSurvived")
            required.update({"playerJoin.2", "playerQuit.2", "region.2", "ketherWait.2",
                             "packetHandshake.1", "packetOutbound.1", "packetInbound.1",
                             "signReply", "menuCompleted.1", "menuCompleted.2", "TestNMSPacket", "TestNMSSign",
                             "TestNMSBundle", "TestNMSEntity", "TestNMSItemRaw", "TestNMSMessage", "TestNMSParticle",
                             "TestNMSScoreboard", "TestNMSTag", "TestNMSTranslate", "TestTellrawJson", "TestMinecraftLanguage"})
    if len([k for k in record if k.startswith("nms.")]) < 17:
        required.add("NMS 检查未完成")
    return sorted(required - record.keys())


def arguments():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--platform", choices=tuple(STOP), default="bukkit", help="Paper 和 Folia 均使用 bukkit")
    parser.add_argument("--server", type=Path, required=True, help="服务端或代理的启动 JAR")
    parser.add_argument("--seed", type=Path, required=True, help="已有测试服目录，仅复制依赖、原版缓存和许可文件")
    parser.add_argument("--provider", type=Path, required=True, help="待测通用提供者")
    parser.add_argument("--modules", type=Path, help="供补全模块使用的本地 Maven 仓库或已构建的 TabooLib 工程")
    parser.add_argument("--plugins", dest="plugins_dir", type=Path, help="已打包的测试插件目录，默认使用各子工程的构建产物")
    parser.add_argument("--java", default="java")
    parser.add_argument("--mixed", action="store_true", help="同时安装独立包")
    parser.add_argument("--player", help="使用本地协议玩家，参数为游戏版本")
    parser.add_argument("--live", action="store_true", help="第一轮也在玩家开窗期间停用另一个消费者")
    parser.add_argument("--rounds", type=int, choices=(1, 2), default=2, help="第二轮复用同一服务端缓存")
    parser.add_argument("--timeout", type=int, default=420)
    args = parser.parse_args()
    if args.platform != "bukkit" and (args.mixed or args.player):
        parser.error("代理不使用 --mixed 或 --player")
    if args.live and not args.player:
        parser.error("--live 需要 --player")
    args.plugins = BUKKIT if args.platform == "bukkit" else PROXIES
    return args


def prepare(args, home):
    cache = home / "cache"
    cache.mkdir()
    plugins = home / "plugins"
    plugins.mkdir()
    (home / "tmp").mkdir()
    if args.platform == "bukkit":
        shutil.copy2(args.seed / "eula.txt", home / "eula.txt")
        for file in (args.seed / "cache").glob("mojang*.jar"):
            shutil.copy2(file, cache)
    for name in ("libraries", "assets"):
        if (args.seed / name).is_dir():
            shutil.copytree(args.seed / name, home / name, ignore=shutil.ignore_patterns("top"))
    requested = set()
    for name in (*args.plugins, *(("SharedStandalone",) if args.mixed else ())):
        source = args.plugins_dir or HERE / name.removeprefix("Shared") / "build/libs"
        file = source / f"{name}-1.0.jar"
        shutil.copy2(file, plugins / file.name)
        if name in args.plugins:
            requested.update(metadata(file, "env")["module"].split(","))
    args.extended = "bukkit-nms-ai" in requested
    args.proxy_kether = args.platform != "bukkit" and "minecraft-kether" in requested
    shutil.copy2(args.provider, plugins / args.provider.name)
    version = metadata(args.provider, "version")["taboolib"]
    env = metadata(args.provider, "env")
    for key in ("bundled-modules", "bundled-modules." + args.platform.upper()):
        requested.difference_update(env.get(key, "").split(","))
    if args.modules:
        built = {}
        if (args.modules / "module").is_dir():
            built = {jar.name: jar for jar in (args.modules / "module").glob(f"**/build/libs/*-{version}.jar")}
        for name in sorted(requested):
            module = Path("top/wcpe/taboolib") / name / version / f"{name}-{version}.jar"
            target = home / "libraries" / module
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(built.get(module.name, args.modules / module), target)
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    if args.platform == "velocity":
        with ZipFile(args.server) as jar:
            config = jar.read("default-velocity.toml").decode()
        config, count = re.subn(r'(?m)^bind\s*=.*$', f'bind = "127.0.0.1:{port}"', config)
        if count != 1:
            raise ValueError("无法指定 Velocity 的本地监听地址")
        (home / "velocity.toml").write_text(config)
    elif args.platform == "bungee":
        (home / "modules.yml").write_text("modules: []\n")
        (home / "config.yml").write_text(
            f"online_mode: true\nlisteners:\n- host: 127.0.0.1:{port}\n  motd: 本地测试\n  max_players: 1\n"
            "  query_enabled: false\n  forced_hosts: {}\n  priorities: [lobby]\n"
            "servers:\n  lobby:\n    address: 127.0.0.1:49999\n    restricted: false\n"
        )
    if args.platform != "bukkit":
        return port
    (home / "server.properties").write_text(
        f"server-ip=127.0.0.1\nserver-port={port}\nmax-players=8\nenable-query=false\nenable-rcon=false\n"
        f"online-mode={'false' if args.player else 'true'}\nenforce-secure-profile=false\n"
        "view-distance=3\nsimulation-distance=3\ndifficulty=peaceful\nspawn-monsters=false\n"
        "generate-structures=false\nlevel-type=minecraft:flat\n"
        'generator-settings={"layers":[{"block":"minecraft:bedrock","height":1},'
        '{"block":"minecraft:stone","height":2},{"block":"minecraft:grass_block","height":1}],"biome":"minecraft:plains"}\n'
    )
    (home / "bukkit.yml").write_text("settings:\n  allow-end: false\n  connection-throttle: 0\n")
    if "folia" in str(args.server).lower():
        shutil.copytree(HERE.parent / "e2e-harness/mc-testkit-folia-template", home, dirs_exist_ok=True)
    return port


def run(args, home, port, round_id):
    verdicts = home / f"results-{round_id}"
    verdicts.mkdir()
    live = bool(args.player and (args.live or round_id == 2))
    cmd = [
        args.java, "-Xms256m", "-Xmx1800m", "-XX:ActiveProcessorCount=3",
        "-Dfile.encoding=UTF-8", "-Duser.language=zh", "-Duser.country=CN",
        f"-Djava.io.tmpdir={home / 'tmp'}", "-Dio.netty.eventLoopThreads=2",
        "-Dterminal.jline=false", "-Dterminal.ansi=false",
        f"-Dshared.test.results={verdicts}", f"-Dshared.test.mixed={str(args.mixed).lower()}",
        f"-Dshared.test.live={str(live).lower()}",
        f"-Dshared.test.player={str(bool(args.player)).lower()}", f"-Dshared.test.platform={args.platform.upper()}",
        "-jar", str(args.server.resolve()),
    ]
    deadline = time.monotonic() + args.timeout
    players = {}
    env = os.environ.copy()
    # 内置数据包测试须在登录握手前注册。仅给隔离测试进程设置端到端运行标记。
    if args.platform == "bukkit":
        cmd.append("--nogui")
        env["MC_TESTKIT_E2E_RESULT_FILE"] = str(verdicts / "result.json")
    elif args.platform == "afybroker":
        env.update(AFYBROKER_HOST="127.0.0.1", AFYBROKER_PORT=str(port))
    with (verdicts / "console.log").open("wb") as output:
        child = subprocess.Popen(cmd, cwd=home, env=env, stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)
        try:
            while child.poll() is None and time.monotonic() < deadline:
                completion = ["SharedAlpha-done"] if args.platform == "bukkit" else [f"{p}-ready" for p in PROXIES]
                if all((verdicts / f"{p}.properties").is_file() for p in completion):
                    break
                stage = "rejoin" if "join" in players else "join"
                waiting = ([f"{p}-ready" for p in BUKKIT] if stage == "join" else ["SharedAlpha-reconnect"])
                if args.player and stage not in players and all((verdicts / f"{p}.properties").exists() for p in waiting):
                    with (verdicts / f"player-{stage}.log").open("wb") as bot:
                        try:
                            players[stage] = subprocess.run(
                                ["node", str(HERE / "player.cjs"), str(port), args.player, str(verdicts), stage, str(int(live))],
                                cwd=home, timeout=min(160, max(1, deadline - time.monotonic())),
                                stdout=bot, stderr=subprocess.STDOUT,
                            ).returncode
                        except subprocess.TimeoutExpired:
                            players[stage] = -1
                    if players[stage]:
                        break
                time.sleep(0.5)
        finally:
            if child.poll() is None:
                try:
                    child.stdin.write((STOP[args.platform] + "\n").encode())
                    child.stdin.flush()
                    child.wait(timeout=80)
                except (BrokenPipeError, subprocess.TimeoutExpired):
                    child.terminate()
                    try:
                        child.wait(timeout=25)
                    except subprocess.TimeoutExpired:
                        child.kill()
                        child.wait()
    required = [(name, stage) for name in args.plugins for stage in ("ready", "disable")]
    if args.platform == "bukkit":
        required.append(("SharedAlpha", "done"))
    if args.player:
        required.extend((name, "join") for name in BUKKIT)
        required.append(("SharedAlpha", "quit"))
        required.append(("SharedAlpha", "peerDisabled") if live else ("SharedBeta", "quit"))
        required.extend(("SharedAlpha", stage) for stage in ("reconnect", "rejoin"))
    records = {f"{name}-{stage}": read_record(verdicts / f"{name}-{stage}.properties") for name, stage in required}
    failures = {key: [k for k, v in record.items() if v.startswith("FAIL ")] or ["结果缺失或状态无效"]
                for key, record in records.items() if record.get("status") != "PASS"}
    totals = {}
    for name in args.plugins:
        final = records[f"{name}-disable"]
        missing = missing_checks(args, name, final, live)
        if missing:
            failures[f"{name}-missing"] = missing
        totals[name] = sum(value == "PASS" and key != "status" for key, value in final.items())
    client = {}
    if args.player:
        for stage in ("join", "rejoin"):
            path = verdicts / f"client-{stage}.json"
            client[stage] = json.loads(path.read_text()) if path.exists() else {"missing": ["客户端未完成"]}
            if client[stage]["missing"]:
                failures[f"client-{stage}"] = client[stage]["missing"]
    with socket.socket() as sock:
        closed = sock.connect_ex(("127.0.0.1", port)) != 0
    ok = not failures and child.returncode == 0 and closed and (not args.player or players == {"join": 0, "rejoin": 0})
    report = dict(status="PASS" if ok else "FAIL", failures=failures, exit=child.returncode, portReleased=closed,
                  players=players, client=client, passed=totals, liveDisable=live,
                  provider=hashlib.sha256((home / "plugins" / args.provider.name).read_bytes()).hexdigest(), records=records)
    (verdicts / "result.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(round_id, report["status"], totals, sorted({key for values in failures.values() for key in values}), flush=True)
    return ok


def main():
    args = arguments()
    parent = ROOT / ".tmp/shared-provider-test"
    parent.mkdir(parents=True, exist_ok=True)
    home = Path(tempfile.mkdtemp(prefix="run-", dir=parent))
    print("测试目录", home, flush=True)
    port = prepare(args, home)
    results = [run(args, home, port, number) for number in range(1, args.rounds + 1)]
    raise SystemExit(0 if all(results) else 1)


if __name__ == "__main__":
    main()
