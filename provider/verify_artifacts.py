"""在发布前校验同一版本的 Bukkit 和 Velocity 共享提供者。"""

import argparse
import json
from pathlib import Path
from zipfile import ZipFile


LIBS = Path("provider/build/libs")
MODULES = {
    "basic-configuration": "taboolib/module/configuration/Configuration.class",
    "basic-submit-chain": "taboolib/expansion/Chain.class",
    "minecraft-chat": "taboolib/module/chat/Components.class",
    "minecraft-i18n": "taboolib/module/lang/Language.class",
}


def fields(data: bytes, separator: str) -> dict[str, str]:
    """只解析构建任务生成的顶层标量，忽略注释和缩进的列表项。"""
    values = {}
    for line in data.decode("utf-8").splitlines():
        if line and not line.startswith("#") and not line[0].isspace():
            key, _, value = line.partition(separator)
            values[key] = value.strip()
    return values


def verify(path: Path, version: str, platform: str) -> None:
    if not path.is_file():
        raise SystemExit(f"缺少提供者构件：{path}")
    velocity = platform == "velocity"
    platform_name = "Velocity" if velocity else "Bukkit"
    required = {
        "META-INF/taboolib/env.properties",
        "META-INF/taboolib/version.properties",
        "META-INF/taboolib/extra.properties",
        "META-INF/taboolib/bundled.properties",
        "taboolib/common/PrimitiveLoader.class",
        "taboolib/common/SharedFrameworkCheck.class",
        f"taboolib/platform/{platform_name}Plugin.class",
        f"taboolib/platform/{platform_name}Adapter.class",
        *MODULES.values(),
    }
    if velocity:
        required.add("velocity-plugin.json")
    else:
        required.update({
            "plugin.yml", "kether.yml", "datasource.yml", "mapping.json",
            "top/wcpe/shared/taboolib/platform/BukkitPlugin.class",
            "top/wcpe/shared/taboolib/common/OpenAPI.class",
        })

    with ZipFile(path) as jar:
        entries = set(jar.namelist())
        missing = required - entries
        if missing:
            raise SystemExit(f"{path} 缺少必要条目：{sorted(missing)}")
        if ("plugin.yml" if velocity else "velocity-plugin.json") in entries:
            raise SystemExit(f"{path} 混入了另一平台的插件描述符")

        if velocity:
            descriptor = json.loads(jar.read("velocity-plugin.json"))
            if descriptor.get("id") != "taboolib":
                raise SystemExit(f"{path} 的 Velocity 插件标识不正确")
        else:
            descriptor = fields(jar.read("plugin.yml"), ":")
            if descriptor.get("folia-supported") != "true":
                raise SystemExit(f"{path} 缺少 Folia 支持声明")
        if descriptor.get("name") != "TabooLib" or descriptor.get("version") != version:
            raise SystemExit(f"{path} 的插件名称或版本不正确")
        main = descriptor.get("main")
        if not main or main.replace(".", "/") + ".class" not in entries:
            raise SystemExit(f"{path} 缺少描述符指定的入口类：{main}")

        properties = fields(jar.read("META-INF/taboolib/version.properties"), "=")
        expected = {"taboolib": version, "kotlin": "2.3.21", "kotlin-coroutines": "1.8.1", "skip-taboolib-relocate": "true"}
        if not expected.items() <= properties.items():
            raise SystemExit(f"{path} 的框架版本或重定位配置不正确")
        env = fields(jar.read("META-INF/taboolib/env.properties"), "=")
        if any("/home/" in value for value in env.values()) or env.get("repo-taboolib", "").startswith("file:"):
            raise SystemExit(f"{path} 的运行配置含有本地路径")
        modules = {*MODULES, f"platform-{platform}", f"platform-{platform}-impl"}
        missing = modules.difference(env.get("bundled-modules", "").split(","))
        if missing:
            raise SystemExit(f"{path} 未声明内嵌模块：{sorted(missing)}")
    print(f"提供者构件校验通过：{path}")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version", nargs="?", help="存在多个版本时指定待校验的版本")
    version = parser.parse_args().version
    if not version:
        # 测试工作流在干净目录构建。快照和正式发布总是传入指定版本。
        paths = list(LIBS.glob("TabooLibProvider-*.jar"))
        velocity = [path for path in paths if path.name.startswith("TabooLibProvider-Velocity-")]
        if len(paths) != 2 or len(velocity) != 1:
            raise SystemExit(f"应恰好有一对提供者构件，存在多个版本时请指定版本：{paths}")
        version = velocity[0].stem.removeprefix("TabooLibProvider-Velocity-")
    verify(LIBS / f"TabooLibProvider-{version}.jar", version, "bukkit")
    verify(LIBS / f"TabooLibProvider-Velocity-{version}.jar", version, "velocity")


if __name__ == "__main__":
    main()
