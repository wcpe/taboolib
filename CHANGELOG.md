# 变更记录

从 6.4.0 起，按 [GitHub 正式发布](https://github.com/wcpe/taboolib/releases)记录影响业务插件和服务器部署的变化。日期以正式发布的 UTC 日期为准。构建插件单独发布，版本组合见[入门指南](docs/getting-started.md)。

## 6.5.1 · 2026-12-31

### 升级与缓存

- 使用 6.5.0 固定包名的共享插件，若所用 API 和运行库保持二进制兼容，可保留原 JAR，停服替换 [TabooLibProvider-6.5.1.jar](https://github.com/wcpe/taboolib/releases/download/v6.5.1/TabooLibProvider-6.5.1.jar) 后完整重启。仍使用版本化包名的旧共享包，请先按[迁移说明](docs/provider.md#迁移到固定包名)重新打包。
- 默认直接复用同一系统账号的 Maven、Gradle 缓存中的固定版本依赖。缺失依赖和重定位结果写入 `~/.taboolib/`，同机多个服务端会协调并发写入。用 `TABOOLIB_CACHE_ROOT` 指定共享目录，或设置 `TABOOLIB_CACHE_MODE=instance` 恢复实例缓存。详见[多服部署](docs/provider.md#在开发机上复用依赖)。
- 修复重定位在系统临时目录遗留 JAR 副本的问题。成功后才替换缓存，支持 POSIX 权限时保留原属组和权限位。独立插件需升级框架并重新打包才能更新内置引导器。

### 运行时修复

- 修复共享消费者重新加载时可能取到旧类或其他插件实例的问题。数据包派发跳过已停用的容器，补全嵌套语言节点时保留已有配置。
- 兼容缺少 `ServerLoadEvent` 的旧版 Paper，修复部分旧服的 Kether 组合动作注册失败及 Java 8 下 Incision 桥接回调重入。
- 修复旧版窗口回退、聊天翻译、数值格式化和自定义类型反序列化问题。

### 构建与验证

- 日常 CI 统一运行 `./gradlew build`，校验 Provider 成品、发布坐标和 Incision 原生构件。默认精简日志，失败时保留异常栈，手动运行可启用详细输出。
- 实机探针移出正式模块。Paper 和 Folia 的 24 个场景可手动或定时运行，玩家场景使用 mc-testkit 的原生 mcbot。共享 Provider 回归和 Incision 性能测试按需手动执行。

[发布附件](https://github.com/wcpe/taboolib/releases/tag/v6.5.1) · [完整差异](https://github.com/wcpe/taboolib/compare/v6.5.0...v6.5.1)

## 6.5.0 · 2026-12-30

- **共享包首次迁移需要重新打包。** Provider 和共享消费者改用固定包名 `taboolib.kotlin` 与 `taboolib.kotlinx.coroutines`。使用 [Gradle 插件 3.1.0](https://github.com/wcpe/taboolib-gradle-plugin/releases/tag/v3.1.0) 重建旧共享包，与新版 Provider 一起停服替换。回退时同时恢复旧 Provider 和旧共享包。
- 修复独立插件与共享提供者使用相同 Kotlin、不同协程版本时可能跳过协程加载的问题。独立插件需升级框架并重新打包。
- 修复共享消费者在 Paper 上的类名映射与反射查找，隔离消费者的配置、语言、脚本、事件和协程，修正代理端按需加载 Kether 的依赖解析。

[发布附件](https://github.com/wcpe/taboolib/releases/tag/v6.5.0) · [完整差异](https://github.com/wcpe/taboolib/compare/v6.4.7...v6.5.0)

## 6.4.7 · 2026-12-30

- Bukkit（含 Folia）、BungeeCord、Velocity 和 AfyBroker 共用一份 `TabooLibProvider-<版本>.jar`。Velocity 升级脚本改用无分类器的 Maven 坐标，BungeeCord 与 AfyBroker 共享消费者可用 Gradle 插件 3.0.2 自动生成入口子类。详见[部署指南](docs/provider.md)。
- 修复旧版 Velocity 自带的 ASM 与框架依赖冲突时提供者无法启动的问题。
- BungeeCord、Velocity 和 AfyBroker 共享消费者按插件实例查找对方并切换回调上下文，读取配置时优先使用各自的资源。
- 修复 Folia 混装共享和独立插件时，停服撤销 Kether 注册可能找不到独立插件回调的问题。

[发布附件](https://github.com/wcpe/taboolib/releases/tag/v6.4.7) · [完整差异](https://github.com/wcpe/taboolib/compare/v6.4.6...v6.4.7)

## 6.4.6 · 2026-12-29

- 修复 Folia 上共享提供者与独立打包插件混装时的容器识别和 OpenAPI 回调。

[发布附件](https://github.com/wcpe/taboolib/releases/tag/v6.4.6) · [完整差异](https://github.com/wcpe/taboolib/compare/v6.4.5...v6.4.6)

## 6.4.5 · 2026-12-29

- 修复 Folia 共享框架下 Kether 属性和动作注册的卸载残留。每个消费者只撤销自己的注册，并在覆盖场景恢复仍有效的定义。
- 修复 Velocity 共享消费者从提供者查找自身配置并将语言文件写入提供者目录的问题。资源缺失时不再留下空配置。
- 共享提供者的测试、快照和正式发布同时校验 Bukkit 与 Velocity 两份 JAR。Velocity 版内嵌 Basic、I18n 及其依赖，Maven 使用 `velocity` 分类器。

[发布附件](https://github.com/wcpe/taboolib/releases/tag/v6.4.5) · [完整差异](https://github.com/wcpe/taboolib/compare/v6.4.4...v6.4.5)

## 6.4.4 · 2026-12-28

- 为按需解析的 Minecraft 语言文件使用独立的共享键，避免混装旧插件时旧版读取第三列出现数组越界。
- 修复隔离模式下停服时 Reflex 兜底清理找不到类的问题。卸载插件时释放自身的 NMS 读取器、映射器和交换服务登记，避免共享空间保留旧插件加载器。
- 修复自托管插件开启类加载隔离后，业务入口直接调用 `nmsProxy` 等运行期模块时可能出现的 `NoClassDefFoundError`。
- Bukkit NMS 支持在 Java 17 及以上预绑定无参浮点方法、整数字段和引用字段非空判断。使用方式见[预绑定读取器](docs/ARCHITECTURE.md#44-bukkit-nms-预绑定读取器)。

- **移除 Hytale 平台工程及事件接口会影响兼容性。** 使用 `Platform.HYTALE`、`registerHytaleListener`、`HytaleEventHandler`、`HytaleEcsContext`、`HytaleEventType` 或 `@SubscribeEvent` 的 `eventType`、`eventKey` 参数的项目，需要先移除或隔离相关代码，再重新编译。
- 框架内部使用的普通 JAR 改到各模块的 `build/plain-libs/`，重定位后的发布构件继续输出到 `build/libs/`。直接取框架构建目录中文件的脚本需确认使用了正确的产物。
- 测试工作流合并单测、全仓编译、Provider 构建和原生校验。移除构建结束时的产物清理，缩小专用仓库的解析范围，并支持手动预热当前分支的 Gradle 缓存。

[框架与构建调整 #36](https://github.com/wcpe/taboolib/pull/36) · [完整差异](https://github.com/wcpe/taboolib/compare/v6.4.3...v6.4.4)

## 6.4.3 · 2026-12-27

- Bukkit Provider 现在附带 `kether.yml` 与 `datasource.yml`。共享插件释放资源时优先查找自己的资源，再尝试框架提供的默认资源。
- 修复共享模式下 NMS 类转译无法读取消费者实现类的问题，补充线程和插件上下文类加载器查找路径。
- [本次发布](https://github.com/wcpe/taboolib/releases/tag/v6.4.3)附带 Bukkit 版 Provider。Velocity 部署方式见 [Provider 指南](docs/provider.md)。

[修复详情 #35](https://github.com/wcpe/taboolib/pull/35) · [完整差异](https://github.com/wcpe/taboolib/compare/v6.4.2...v6.4.3)

## 6.4.2 · 2026-12-27

- 新增 Velocity 版 Provider，使用独立的平台描述文件，包含核心模块、Velocity 平台实现和 Incision。本次发布同时提供 Bukkit 与 Velocity 两份 JAR。
- Incision 使用跨类加载器共享的 Gate，支持并发接入，并在最后一个使用者退出时清理共享引用。移除对 Bukkit 和 Bukkit NMS 的构建期耦合。
- 框架快照改为手动发布，必须显式填写完整的 `X.Y.Z-SNAPSHOT` 版本。工作流不再根据正式标签推算下一版本。

[发布附件](https://github.com/wcpe/taboolib/releases/tag/v6.4.2) · [快照调整 #33](https://github.com/wcpe/taboolib/pull/33) · [Velocity 与 Incision #34](https://github.com/wcpe/taboolib/pull/34) · [完整差异](https://github.com/wcpe/taboolib/compare/v6.4.1...v6.4.2)

## 6.4.1 · 2026-12-26

- Bukkit 版 Provider 加入 Maven 发布流程。自动化部署可单独解析 `top.wcpe.taboolib:provider:6.4.1`。
- 共享框架取消消费者版本字符串校验，保留缺失模块补全。升级时仍应核对 API、Kotlin 和协程版本，避免在实际调用时才暴露缺类或缺方法的问题。
- 增加 Provider 构件与 Incision 原生库校验，调整单测中对日志、全局输出、等待时序和系统属性的处理。

[发布附件](https://github.com/wcpe/taboolib/releases/tag/v6.4.1) · [发布与测试 #32](https://github.com/wcpe/taboolib/pull/32) · [完整差异](https://github.com/wcpe/taboolib/compare/v6.4.0...v6.4.1)

## 6.4.0 · 2026-12-23

- 框架切换到 `top.wcpe.taboolib` 分组。配套的 [Gradle 插件 3.0.0](https://github.com/wcpe/taboolib-gradle-plugin/releases/tag/v3.0.0) 使用同名插件 ID，业务代码仍从 `taboolib.*` 导入。
- 正式发布开始附带 Bukkit 版 Provider。业务插件可生成共享瘦包，也可通过 `bundleModules` 内嵌框架模块。该版本的共享模式默认严格核对版本。
- 默认启用无插件状态的依赖库共享，减少 Reflex 等库的重复加载。无法共享时保留单插件加载路径。
- 修复模块加载不完整时复用残缺注入缓存、导致入站数据包被误拦截的问题。无人处理的数据包可以继续传递。

[发布附件](https://github.com/wcpe/taboolib/releases/tag/v6.4.0) · [数据包修复 #30](https://github.com/wcpe/taboolib/pull/30) · [共享运行时 #31](https://github.com/wcpe/taboolib/pull/31) · [完整差异](https://github.com/wcpe/taboolib/compare/6.3.0-wcpe.14...v6.4.0)
