"""在发布前验证同一个共享提供者的四个平台入口和各自的内嵌模块。"""

import argparse
import json
import re
from io import BytesIO
from pathlib import Path
from zipfile import ZipFile


LIBS = Path("provider/build/libs")
PLATFORMS = {
    "plugin.yml": "Bukkit",
    "bungee.yml": "Bungee",
    "velocity-plugin.json": "Velocity",
    "broker.yml": "AfyBroker",
}
MODULES = {
    "basic-configuration": "taboolib/module/configuration/Configuration.class",
    "basic-submit-chain": "taboolib/expansion/Chain.class",
    "common-reflex": "taboolib/library/reflex/Reflex.class",
    "minecraft-chat": "taboolib/module/chat/Components.class",
    "minecraft-i18n": "taboolib/module/lang/Language.class",
}
BUKKIT_MODULES = {
    "bukkit-hook", "bukkit-ui", "bukkit-ui-12100", "bukkit-ui-legacy",
    "bukkit-util", "bukkit-xseries", "bukkit-nms", "bukkit-nms-stable",
    "bukkit-nms-tag", "bukkit-nms-tag-modern", "bukkit-nms-tag-legacy",
    "minecraft-command-helper", "minecraft-kether",
}


def fields(data: bytes, separator: str = "=") -> dict[str, str]:
    """只解析构建任务生成的顶层标量，忽略注释和缩进的列表项。"""
    values = {}
    for line in data.decode("utf-8").splitlines():
        if line and not line.startswith("#") and not line[0].isspace():
            key, _, value = line.partition(separator)
            if key in values:
                raise SystemExit(f"生成的元数据重复声明了 {key}")
            values[key] = value.strip()
    return values


def require_entries(jar: ZipFile, name: str, required: set[str]) -> None:
    entries = jar.namelist()
    # 提供者按版本配置加载一套运行库。主包和平台补充包都不能夹带其他运行库实现。
    runtime = re.compile(r"(?:taboolib/)?kotlin\d*(?:/jvm/internal/Intrinsics|x/coroutines\d*/(?:CoroutineScope|SupervisorKt))\.class")
    embedded = [entry for entry in entries if runtime.fullmatch(entry)]
    if embedded:
        raise SystemExit(f"{name} 不应内嵌 Kotlin 或协程实现：{embedded}")
    if len(set(entries)) != len(entries):
        raise SystemExit(f"{name} 包含重复条目")
    damaged = jar.testzip()
    if damaged is not None:
        raise SystemExit(f"{name} 中的条目损坏：{damaged}")
    missing = required.difference(entries)
    if missing:
        raise SystemExit(f"{name} 缺少必要条目：{sorted(missing)}")


def verify(path: Path, version: str) -> None:
    if not path.is_file():
        raise SystemExit(f"缺少提供者构件：{path}")
    modules = set(MODULES)
    with ZipFile(path) as jar:
        require_entries(jar, path.name, {
            "META-INF/taboolib/env.properties", "META-INF/taboolib/version.properties",
            "META-INF/taboolib/extra.properties", "META-INF/taboolib/bundled.properties",
            "META-INF/libraries/taboolib/BUKKIT.jar", "META-INF/libraries/taboolib/VELOCITY.jar",
            "taboolib/common/PrimitiveLoader.class", "taboolib/common/SharedFrameworkCheck.class",
            "taboolib/common/ProviderModules.class", "taboolib/common/LegacyAsmBootstrap.class",
            "taboolib/common/SharedOpenContainer.class", "taboolib/common/OpenAPI.class",
            "taboolib/library/reflex/ClassAnalyser.class",
            "top/wcpe/shared/taboolib/common/OpenAPI.class",
            "kether.yml", "datasource.yml", *PLATFORMS, *MODULES.values(),
        })
        entries = set(jar.namelist())
        for name, platform in PLATFORMS.items():
            main = f"taboolib.platform.{platform}Plugin"
            module = f"platform-{platform.lower()}"
            modules.add(module)
            if platform != "AfyBroker":
                modules.add(f"{module}-impl")
            if platform == "Velocity":
                descriptor = json.loads(jar.read(name))
                if descriptor.get("id") != "taboolib":
                    raise SystemExit(f"{name} 的插件标识不正确")
            else:
                descriptor = fields(jar.read(name), ":")
            if platform == "Bukkit":
                main = "top.wcpe.shared.taboolib.platform.BukkitPlugin"
                if descriptor.get("folia-supported") != "true":
                    raise SystemExit(f"{name} 缺少 Folia 支持声明")
            expected = {"name": "TabooLib", "version": version, "main": main}
            if not expected.items() <= descriptor.items():
                raise SystemExit(f"{name} 的插件名、版本或入口不正确，应为 {expected}")
            required = {main.replace(".", "/") + ".class"}
            for kind in ("Plugin", "Adapter", "IO", "Executor", "Command", "Listener", "OpenContainer"):
                required.add(f"taboolib/platform/{platform}{kind}.class")
            if not required <= entries:
                raise SystemExit(f"{platform} 缺少入口或实现：{sorted(required - entries)}")

        properties = fields(jar.read("META-INF/taboolib/version.properties"))
        expected = {
            "taboolib": version, "kotlin": "2.3.21", "kotlin-coroutines": "1.8.1", "kotlin-relocation": "shared",
            "skip-taboolib-relocate": "true", "skip-kotlin-download": "false", "skip-kotlin-relocate": "false",
        }
        if not expected.items() <= properties.items():
            raise SystemExit(f"{path} 的框架版本或重定位配置不正确")
        env = fields(jar.read("META-INF/taboolib/env.properties"))
        if any("/home/" in value for value in env.values()) or env.get("repo-taboolib", "").startswith("file:"):
            raise SystemExit(f"{path} 的运行配置含有本地路径")
        if env.get("module") != "" or env.get("enable-isolated-classloader") != "false":
            raise SystemExit(f"{path} 没有使用共享内嵌模式")
        for key, expected in {
            "bundled-modules": modules,
            "bundled-modules.BUKKIT": BUKKIT_MODULES,
            "bundled-modules.VELOCITY": {"incision"},
        }.items():
            actual = env.get(key, "").split(",")
            if sorted(actual) != sorted(expected):
                raise SystemExit(f"{key} 登记错误，实际为 {actual}，应为 {sorted(expected)}")
        hooks = fields(jar.read("META-INF/taboolib/bundled.properties"))
        if list(hooks) != [
            "common.env.RuntimeEnv", "common.inject.ClassVisitorHandler", "common.io.ProjectScannerKt",
            "common.platform.PlatformFactory", "common.ProviderModules",
        ] or set(hooks.values()) != {"init"}:
            raise SystemExit(f"共享引导入口或顺序不正确：{hooks}")

        with (ZipFile(BytesIO(jar.read("META-INF/libraries/taboolib/BUKKIT.jar"))) as bukkit,
              ZipFile(BytesIO(jar.read("META-INF/libraries/taboolib/VELOCITY.jar"))) as velocity):
            require_entries(bukkit, "Bukkit 补充包", {
                "mapping.json", "META-INF/taboolib/extra.properties", "taboolib/module/nms/MeteorReflection.class",
                "taboolib/module/kether/Kether.class", "taboolib/module/ui/ClickListener.class",
            })
            require_entries(velocity, "Velocity 补充包", {"taboolib/module/incision/IncisionBootstrap.class"})
            if fields(bukkit.read("META-INF/taboolib/extra.properties")) != {
                "main": "module.nms.MeteorReflection", "main-method": "init",
            }:
                raise SystemExit("Bukkit 补充包的 NMS 初始化入口不正确")
            for archive in (bukkit, velocity):
                if set(PLATFORMS).intersection(archive.namelist()):
                    raise SystemExit("平台补充包中含有插件描述符")
                if any(name.endswith(".class") and name in entries for name in archive.namelist()):
                    raise SystemExit("平台补充包的类已存在于主包或其他补充包")
                entries.update(archive.namelist())
    print(f"通用提供者校验通过：{path}（Bukkit/Folia、BungeeCord、Velocity、AfyBroker）")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version", nargs="?", help="存在多个版本时指定待校验的版本")
    version = parser.parse_args().version
    if not version:
        paths = list(LIBS.glob("TabooLibProvider-*.jar"))
        if len(paths) != 1:
            raise SystemExit(f"应恰好有一份通用提供者，存在多个版本时请指定版本：{paths}")
        version = paths[0].stem.removeprefix("TabooLibProvider-")
    verify(LIBS / f"TabooLibProvider-{version}.jar", version)


if __name__ == "__main__":
    main()
