# 共享提供者实机回归

本工程有独立的 Gradle 设置。回归驱动通过组合构建使用 [发布验收共用的回执协议](../../build-logic/README.md#发布验收)，可直接运行 `./gradlew -p e2e/shared-provider :test` 验证驱动。日常框架 `build` 不启动真实服务端，也不发布测试插件。手动运行“共享 Provider 实机回归”工作流可选 Paper 1.20.1、Paper 1.21.1、Folia 1.20.1、Velocity 或 BungeeCord。AfyBroker 需要本地提供启动包。

| 测试插件 | 主要覆盖 |
| --- | --- |
| SharedAlpha、SharedBeta | Paper 和 Folia 的插件上下文、配置与热重载、语言、资源、命令权限、事件、调度与协程、模块补全、Kether、NMS、卸载清理 |
| SharedStandalone | 自带重定位框架的独立插件，验证跨加载器回调、双向 Kether 动作和属性、停用时的撤销 |
| ProxyAlpha、ProxyBeta | 代理平台服务、加载器、生命周期、独立目录、配置、语言、内部事件、异步回调、跨插件通信与补全模块 |

## 本地执行

在仓库根目录使用 JDK 21。共享插件默认使用构建插件 3.1.0、框架 6.5.0。首次迁移到固定包名时需要重打共享消费者。下面的命令把本次检出的框架发布到隔离的本地仓库，再用同一份源码编译测试插件。

```bash
repo="$PWD/.tmp/provider-maven"
./gradlew publishToMavenLocal :provider:providerJar :e2e:harness:prepareE2eFull1211 \
  -Pversion=6.5.0-e2e -PdevLocal "-Dmaven.repo.local=$repo"

common=("-PfixtureRepo=$repo" -PframeworkVersion=6.5.0-e2e-local "-Pmodules=$PWD"
        "-PproviderJar=$PWD/provider/build/libs/TabooLibProvider-6.5.0-e2e.jar")

./gradlew -p e2e/shared-provider sharedProviderE2e "${common[@]}" \
  -Pplatform=paper -PplayerVersion=1.21.1 -Pmixed=true \
  "-Pseed=$PWD/e2e/harness/build/mc-testkit/run-v1211"
```

- `-Pseed` 指向已准备的测试服目录。Paper 1.20.1 对应 `prepareE2eFull1201` 和 `run-v1201`，Folia 1.20.1 对应 `prepareE2eFoliaThreadModel` 和 `run-folia`。只复制已存在的许可文件、第三方依赖、资源及原版缓存，不复制已有世界和插件。
- `-Pplatform=paper|folia` 默认从 mc-testkit 获取指定版本的服务端。省略 `-PplayerVersion` 且填写 `-PserverVersion` 可以只跑无人服。用 `-PserverJar=绝对路径` 直接指定本地服务端，用 `-PserverJava=绝对路径` 选择启动它的 Java。
- `-Pmixed=true` 加载独立插件。默认执行两轮，第二轮复用世界、缓存和插件数据。首轮玩家离场后停用 SharedBeta，第二轮在菜单打开期间停用 SharedBeta。每轮玩家都以同一身份重连。可用 `-Prounds=1` 只跑冷启动，`-Plive=true` 在首轮就验证在线停用。
- `-Pmodules` 可指向已构建的框架根目录或与 Provider 同版本的 Maven 仓库，省略时由框架自行补全。可用 `-PpluginsDir` 指定已打包的测试插件目录，`-Pextended=false` 只编译基础场景。覆盖构建插件版本用 `-PtaboolibPluginVersion`。
- 每轮默认限时 420 秒，可通过 `-Ptimeout` 指定秒数。用 `--offline` 时须提供服务端 JAR 并预先缓存机器人或用 `-PmcbotBin` 指定本地发行版。服务端自身下载依赖仍需要网络或完整的测试种子。

## 扫描兼容性与同进程重载

用本工作树构建两个消费者。它们都含有 `suite.collision.Twin`，分别声明 `alpha` 或 `beta` 自引用字段。检查实际解析的类、字段和所属加载器。两个服务在 ENABLE 阶段的 Awake 回调应遵循各自 JAR 中央目录顺序，同名服务取最后注册的实现。LOAD 阶段登记的两项 ENABLE 任务则按显式优先级执行。比较物理排序时，至少让一个测试包中的 `ZuluService.class` 位于 `AlphaService.class` 前面，另一个使用相反顺序。

在上文的 `common` 参数基础上使用 1.20.1 测试种子，不传玩家版本。按平台分别运行，第二轮保留第一轮缓存。

```bash
./gradlew -p e2e/shared-provider sharedProviderE2e "${common[@]}" \
  -Pplatform=paper -PserverVersion=1.20.1 -Pmixed=true -Pextended=false \
  -PreloadConsumer=true "-Pseed=$SEED_1201"
```

仅在隔离的 Paper 或 Folia 1.20.1 无人服开启 `-PreloadConsumer=true`。这两个宿主停用后仍保留插件名，直接加载同名包会被拒绝。测试先核对框架已移除旧上下文、服务回调及 Kether 注册，再通过宿主内部登记表移除已停用的 SharedBeta 测试实例。由宿主重新加载原 JAR，核对新插件、新上下文和新加载器、脚本恢复与再次停用。重载实例单独写入 `SharedBetaReloaded-active` 和 `SharedBetaReloaded-disable` 回执。此夹具依赖特定宿主实现，不提供生产环境插件热卸载功能，也不验证旧加载器已被垃圾回收。

## 代理

```bash
./gradlew -p e2e/shared-provider sharedProviderE2e "${common[@]}" -Pplatform=velocity
./gradlew -p e2e/shared-provider sharedProviderE2e "${common[@]}" -Pplatform=bungee -PproxyKether=true
./gradlew -p e2e/shared-provider sharedProviderE2e "${common[@]}" -Pplatform=afybroker "-PserverJar=$AFYBROKER_JAR"
```

代理运行不需要玩家。默认不声明 Kether，用于确认平台模块隔离。开启 `-PproxyKether=true` 后两个消费者都必须执行内置脚本并读取自己的配置。AfyBroker 使用同一套 Gradle 进程监管与回执校验，服务端制品由调用方提供。

## 判定和隔离

使用 mc-testkit 0.28.0 的原生 mcbot 客户端和发行校验，固定 mcbot v0.35.0。当前玩家场景只使用 763 和 767 两个游戏协议。原生客户端负责真实入服、动作栏确认和离场。由于该版本的原生动作尚未提供菜单点击和编辑告示牌，测试连接上的本地适配器补充这两类客户端交互，并核对标题、记分板增删、队伍、粒子和窗口物品。只在隔离的回环地址使用，不能接入生产服。

每次执行在 `.tmp/shared-provider-test/` 下创建独立目录。每轮的 `results-1` 或 `results-2` 记录插件各阶段、客户端回执和 `result.properties`。驱动检查双方的必要回调、在线停用或正常离场、重连、插件关闭记录、进程退出码与端口释放。先前轮次的数据不能替代当前结果，缺项、失败或超时都会令任务失败。控制台文件只供本地排查，工作流只汇总固定状态、计数与耗时。按插件统计的通过数包含测试组和子项，不宜相加作为独立用例数。
