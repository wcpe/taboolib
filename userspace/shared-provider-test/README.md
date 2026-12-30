# 共享提供者实机回归

本工程独立于框架构建。默认用 TabooLib 6.4.7 和构建插件 3.0.2 编译版本化包名的对照组。仅在隔离测试服使用。玩家用例会修改测试世界、打开菜单，并主动停用一个消费者。

验证新版固定包名时，使用包含配套构建插件和框架构件的仓库，构建消费者时指定 `-PfixtureRepo=仓库绝对路径 -PtaboolibPluginVersion=构建插件版本 -PframeworkVersion=框架版本`。首次迁移必须使用新版构建插件重打共享消费者。两端都采用固定包名后，保留同一份消费者 JAR 并更换 Provider，对照两次的运行库探测、反射和业务执行结果。测试同时核对标准库与协程是否由共享框架的加载器提供。

| 测试插件 | 主要覆盖 |
| --- | --- |
| SharedAlpha、SharedBeta | Paper 和 Folia 的插件上下文、配置与热重载、语言、资源、命令权限、事件、调度与协程、模块补全、Kether、NMS、卸载清理 |
| SharedStandalone | 自带重定位框架的独立插件，验证跨加载器回调、双向 Kether 动作和属性、独立包停用时的撤销 |
| ProxyAlpha、ProxyBeta | BungeeCord、Velocity、AfyBroker 的平台服务、加载器、生命周期、独立目录、配置、语言、内部事件、异步回调、跨插件通信与补全模块 |

## 构建

在仓库根目录用 JDK 21 依次运行。首条命令构建本地提供者及本套件请求的额外模块。第二条命令生成五个测试插件。已有发行版提供者和匹配的本地 Maven 仓库时可省略首条。

```bash
./gradlew -Pversion=6.4.7-check :provider:providerJar \
  :module:minecraft:minecraft-effect:shadowJar :module:minecraft:minecraft-command-helper:shadowJar \
  :module:minecraft:minecraft-kether:shadowJar \
  :module:bukkit-nms:bukkit-nms-ai:shadowJar :module:bukkit-nms:bukkit-nms-legacy:shadowJar \
  :module:bukkit-nms:bukkit-nms-data-serializer:shadowJar \
  :module:bukkit-nms:bukkit-nms-data-serializer:nms-data-serializer-legacy:shadowJar \
  :module:bukkit-nms:bukkit-nms-data-serializer:nms-data-serializer-12005:shadowJar \
  :module:bukkit-nms:bukkit-nms-data-serializer:nms-data-serializer-26:shadowJar \
  :module:incision:shadowJar
./gradlew -p userspace/shared-provider-test jar
```

在第二条命令后可加 `-PfixtureRepo=/绝对路径/本地仓库` 指向含构建插件和框架发布件的 Maven 仓库。加 `-Pextended=false` 可单独排查不含 AI、序列化和 Incision 的基础场景。

代理插件默认不声明 Kether，用于确认平台模块隔离。以下命令切换到代理按需加载场景，要求两个消费者都能执行内置 `seq` 并读取各自的脚本配置。切换后仍可使用相同的代理启动命令。省略 `-PproxyKether=true` 重新构建即可恢复基础场景。

```bash
./gradlew -p userspace/shared-provider-test -PproxyKether=true :ProxyAlpha:jar :ProxyBeta:jar
```

## 启动实机测试

驱动使用 Python 3.10 及以上版本。指定 `--player` 时还需 Node.js 和 Mineflayer。可复用 `userspace/e2e-harness/e2e-bot` 已安装的依赖，或在隔离目录安装。

```bash
npm install --prefix .tmp/shared-client --no-save --ignore-scripts \
  mineflayer@4.39.0 minecraft-data@3.116.0 minecraft-protocol@1.68.0
export NODE_PATH="$PWD/.tmp/shared-client/node_modules"
```

`--seed` 指向已有的测试服目录。驱动只复制运行库、资源缓存、原版服务端缓存和已有的许可文件。每次调用都会在项目内的 `.tmp/shared-provider-test/` 下创建独立目录，使用回环地址和临时端口。只有协议玩家场景会在该目录中关闭在线认证。

```bash
driver=userspace/shared-provider-test/verify.py
provider=provider/build/libs/TabooLibProvider-6.4.7-check.jar
python3 "$driver" --provider "$provider" --modules . --mixed \
  --server "$PAPER_JAR" --seed "$PAPER_SEED" --player 1.21.1
python3 "$driver" --provider "$provider" --modules . --mixed \
  --server "$FOLIA_JAR" --seed "$FOLIA_SEED" --player 1.20.1
python3 "$driver" --provider "$provider" --modules . \
  --platform velocity --server "$VELOCITY_JAR" --seed "$PROXY_SEED"
```

- 代理平台可取 `bungee`、`velocity`、`afybroker`。使用 `--java` 选择服务端的 Java 可执行文件。
- `--modules` 可指向已构建的框架根目录，或匹配 Provider 版本的本地 Maven 仓库。省略时由框架自行解析缺失模块。
- `--plugins` 可指向已构建的测试插件目录。默认读取各子工程的 `build/libs`。
- 默认运行两轮，第二轮复用第一轮的世界、插件数据和缓存。加 `--rounds 1` 只跑首轮。
- `--mixed` 启用同服独立包。省略 `--player` 时只检查无人服启动、双插件交互和停用清理。
- 玩家模式在第一轮离服后停用 SharedBeta，第二轮在玩家打开 SharedAlpha 的菜单时停用 SharedBeta。加 `--live` 可在首轮直接运行在线停用场景。两轮均重连并操作虚拟菜单和告示牌。

## 判定结果

每轮的 `results-1` 或 `results-2` 下保留插件阶段记录、客户端回执和汇总 `result.json`。插件直接断言运行时状态，客户端确认实际收到的数据包和菜单交互。驱动会检查必需的回调、两个消费者的关闭记录、进程退出码和端口释放情况。缺项、失败或超时均返回非零退出码，控制台文件只用于排障。

`passed` 按每个插件的最终检查键计数，包含测试组和子项。两轮及两只插件有重复场景，不宜相加作为独立功能数。
