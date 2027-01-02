# TabooLib 架构文档

本文面向修改框架、接入共享提供者和排查运行时问题的开发者。构建命令见第 7、8 节，线上发布版本见 [GitHub Releases](https://github.com/wcpe/taboolib/releases)。文中保留的历史实测只描述当时的环境。

> **适用范围**　本页描述 `main` 的实现。当前正式版为 [6.5.1](https://github.com/wcpe/taboolib/releases/tag/v6.5.1)。主线已取消框架自动统计，增加了依赖来源策略和 Provider 诊断命令，这三项尚未包含在 6.5.1 中。安装和迁移请按[已发布构件的说明](provider.md)核对。

## 1. 定位与要解决的核心问题

TabooLib 为 Minecraft Java 版插件提供跨平台能力。理解一次启动时，可以依次检查类由哪个加载器定义、插件使用哪些模块、当前任务属于哪个插件和哪个线程。

| 问题 | 机制 | 主要实现 |
|---|---|---|
| 依赖版本冲突 | 类加载隔离与包名重定位 | `ClassAppender`、`IsolatedClassLoader`、`PrimitiveLoader`、`RuntimeEnv`、Shadow |
| 平台 API 和线程模型差异 | 平台抽象与归属调度 | `common-platform-api` 与各平台实现 |
| 多插件重复加载框架 | 共享提供者与独立的插件上下文 | `provider`、`SharedFrameworkCheck`、`TabooLibContext` |

## 2. 模块分层

```
common/              纯 Java 引导器（PrimitiveLoader、ClassAppender、IsolatedClassLoader、生命周期）
common-env/          运行时环境：依赖下载、重定位、Kotlin/协程环境启动（RuntimeEnv）
common-util/         工具库、内部事件总线、ProjectScanner（类扫描）
common-platform-api/ 平台抽象：ProxyPlayer/ProxyCommandSender、命令、事件、调度器、归属执行
common-legacy-api/   向后兼容层（common5 等旧 API）
common-reflex/       反射相关集成
provider/            组装四个平台共用的共享提供者
platform/            平台入口及实现
  platform-bukkit / platform-bukkit-impl
  platform-bungee / platform-bungee-impl
  platform-velocity / platform-velocity-impl
  platform-afybroker / platform-application
module/              功能模块（按领域分组）
  basic/       basic-configuration、basic-submit-chain
  bukkit/      bukkit-ui、bukkit-util、bukkit-xseries、bukkit-hook、bukkit-fake-op、bukkit-navigation
  bukkit-nms/  NMS 主模块和 stable、legacy、tag、ai、data-serializer 版本适配
  database/    database-player、database-ioc、h2、redis(alkaid/lettuce)、postgresql…
  minecraft/   minecraft-chat、-command-helper、-effect、-i18n、-kether、-metrics、-multiblocks、-porticus
  incision/    字节码织入与原生能力
  script/      script-javascript、script-jexl
e2e/
  harness/           mc-testkit 实机测试插件
  probes/            随测试插件编译的 NMS、AI、Incision 实机用例
  templates/         多区域测试所需服务端配置
  shared-provider/   共享提供者实机回归工程，使用独立的 Gradle 构建
userspace/
  geek-tool/
```

项目结构以 [settings.gradle.kts](https://github.com/wcpe/taboolib/blob/main/settings.gradle.kts) 为准。[平台枚举](https://github.com/wcpe/taboolib/blob/main/common/src/main/java/taboolib/common/platform/Platform.java)包含 Bukkit、BungeeCord、Velocity、AfyBroker 和独立应用。Folia 由 Bukkit 适配层处理，复用 `BUKKIT` 标识。

### 发布约定

- 框架模块使用 `top.wcpe.taboolib:<artifactId>:<version>`，运行时包名为 `taboolib.*`。构建期解析、运行期引导和共享模块补全使用同一 Maven 分组。
- 消费者使用的 Gradle 插件 ID 为 `top.wcpe.taboolib`，版本与框架独立。从构建插件 3.2.0 起，消费者可用 `frameworkVersion` 指定目标框架版本，也可沿用 `version.taboolib`。多模块工程还可通过[设置插件](gradle-projects.md)集中配置。
- [根构建脚本](https://github.com/wcpe/taboolib/blob/main/build.gradle.kts)的通用发布配置跳过 `module`、`platform`、`expansion`、`e2e` 及其子项目、`provider` 与名称以 `impl` 开头的项目。`platform-bukkit-impl` 等后缀为 `-impl` 的模块仍参与发布。Provider 单独定义发布构件，见第 7 节。

---

## 3. 启动与模块加载链

### 3.1 引导三阶段

1. [BukkitPlugin](https://github.com/wcpe/taboolib/blob/main/platform/platform-bukkit/src/main/java/taboolib/platform/BukkitPlugin.java) 的静态初始化调用 `IsolatedClassLoader.init()`。引导器加载 [PrimitiveLoader](https://github.com/wcpe/taboolib/blob/main/common/src/main/java/taboolib/common/PrimitiveLoader.java)，调用其 `init()`。
2. `deps()` 列出 jar-relocator 1.7 和 ASM 9.8 的五个组件（asm、util、commons、tree、analysis）。先准备供引导使用的依赖，再按 `rule()` 重定位供运行期使用。两次加载可复用同一份下载文件。通用提供者直接使用内嵌的 Reflex 和 analyser，其他加载模式按配置协商并加载它们。
3. `loadAll()` 根据版本配置和内嵌清单选择模块初始化路径。共享部署中，同一份框架类的静态初始化只执行一次，每个插件仍会在构造时认领上下文并进入生命周期。

### 3.2 `loadAll()` 顺序

`taboolib=skip` 会跳过模块加载。存在有效的内嵌清单时走第 3.2.1 节的路径。按需加载时顺序如下。

```
1) 加载 common-env        → 其 extra.properties 指向 common.env.RuntimeEnv.init
2) 校验 Kotlin 环境        → 失败则抛「无法启动 Kotlin 环境。(未能找到 kotlin.Lazy)」
3) 加载 common-util        → 注册 ClassAppender 回调
4) 加载 common-legacy-api
5) 加载 common-platform-api
6) 加载 INSTALL_MODULES    → 由配置项 module= 指定
```

需要在引导时调用静态入口的模块通过 `META-INF/taboolib/extra.properties` 声明，例如 `common-env`。

```properties
main=common.env.RuntimeEnv
main-method=init
```

`PrimitiveLoader.loadFile()` 读取该文件并反射调用指定方法。没有此文件的模块不会收到这个初始化回调，类仍可由其他代码调用或参与扫描。

#### 3.2.1 自打包模式（bundleModules）

消费者使用 `packaging(EMBEDDED)` 或旧写法 `env { bundleModules = true }` 时，构建插件将选定模块打入插件 jar。运行期可跳过这些模块的下载，Kotlin、ASM 等外部依赖仍可能需要联网解析。

- `META-INF/taboolib/bundled.properties` 汇总模块的静态入口，每行形如 `common.env.RuntimeEnv=init`。Provider 先初始化环境、注入、扫描和平台服务，随后由 `ProviderModules` 加载当前平台的补充模块。
- `env.properties` 中的 `module=` 表示按需加载的模块，`bundled-modules=` 登记已内嵌的可选模块，供共享补全跳过。这两个字段与初始化清单用途不同。
- `PrimitiveLoader.loadBundledModules()` 读取清单并调用入口，完成后仍会校验 Kotlin 环境。
- [IsolatedClassLoader](https://github.com/wcpe/taboolib/blob/main/common/src/main/java/taboolib/common/classloader/IsolatedClassLoader.java) 检测到清单时使用空 URL 列表起步，通过父加载器复用插件 jar 中的类，避免再次定义同名框架类。

### 3.3 生命周期

```
NONE → CONST → INIT → LOAD → ENABLE → ACTIVE → DISABLE
```

Bukkit 入口在构造阶段先运行共享模块补全，再认领并绑定插件上下文，依次触发 `CONST` 和 `INIT`。后续阶段由平台回调与调度器推进。

- `@Awake` 可标注待唤醒的类或绑定生命周期的方法。
- `@PlatformSide` 限定平台范围。`@Inject` 标记需要交给 `ClassVisitor` 扫描的框架类。
- `@SubscribeEvent` 用于声明事件监听。`PlatformFactory` 与 `ClassVisitorHandler` 负责扫描、实例化及注册。

运行期资源通过 `TabooLibContext.resource` 按插件上下文和类型创建，不复制到生命周期模板。关闭时先执行 `DISABLE`，再按创建顺序的逆序释放资源。某一项抛错时，其余项仍会执行，后续异常附加到首个异常上。共享部署的 Bukkit NMS 映射器由引导上下文登记一次，随提供者关闭。每个消费者在 `CONST` 开始时安装支持服务端映射的类查找器。各插件使用独立的服务登记共享同一份 `Exchanges` 数据，最后一份登记撤销后，服务管理器不再持有这份数据。

Minecraft 语言源文件以语言名到文件的映射存入 `minecraft_language_sources_v2`。旧插件通过 `minecraft_language` 读取包含解析容器的三列记录。两种格式互不覆盖，解析容器留在各插件自己的加载器内。

---

## 4. 类加载与重定位

### 4.1 运行期加载器与共享边界

| 作用域 | 负责什么 | 排查要点 |
|---|---|---|
| 平台插件加载器 | 定义平台入口，加载普通插件与共享框架消费者的业务类 | 跨插件可见性受服务端、加载顺序和依赖声明影响 |
| `IsolatedClassLoader` | 执行引导，按需加载的自托管插件开启隔离后，由它一起加载业务类和运行期模块 | `enable-isolated-classloader` 默认为 `false`，引导阶段仍会创建此加载器 |
| `SharedLibrarySpace` | 复用可共享的叶子依赖，如 Reflex 和 analyser | `shared-space` 与共享整个框架的 `sharedTabooLib` 分属不同机制 |
| 共享提供者的插件加载器 | 向瘦消费者提供原包名的框架类 | 同一份框架类通过 `TabooLibContext` 管理多个插件的状态 |

共享叶子库加载器的实现由独立的 JDK 加载器定义，构造时不保留首个插件的访问上下文。共享空间可在进程内继续复用，退出的隔离加载器要从回落查询列表移除。关闭阶段的 Reflex 兜底清理通过模块注入使用的类加载器解析已协商的命名空间。

扫描插件时，只有当前模块加载器是该插件加载器的隔离子加载器，才用它解析业务类。共享框架的消费者使用自己的插件加载器，显式指定加载器的模块扫描保持原样。排查同名类冲突时，同时检查完整类名、定义它的 `ClassLoader` 和代码来源。相同包名或版本号无法保证 JVM 将两份类视为同一类型。

### 4.2 重定位规则

构建期 `shadowJar` 将 `org.tabooproject.*` 重定位到 `taboolib.library.*`。运行期 `PrimitiveLoader.rule()` 结合共享空间与当前插件包名生成规则。

| 原包 | 目标 | 说明 |
|---|---|---|
| `org.tabooproject.reflex` 和已重定位的 Reflex 引用 | 协商后的 Reflex 命名空间 | 启用版本化共享时优先匹配 |
| `org.tabooproject` | 框架或共享空间的 `library` 子包 | 其余 TabooProject 依赖 |
| `me.lucko.jarrelocator` | `me.lucko.jarrelocator15` | 目标包名中的数字沿用历史命名 |
| `org.objectweb.asm` | `org.objectweb.asm9` | ASM |
| `taboolib` | 当前插件的框架包名 | `skip-taboolib-relocate=true` 保留原包名 |

`loadFile()` 处理需要重定位的依赖时还会按配置追加 Kotlin 与协程规则。运行期 `relocateCacheHash` 将源文件内容指纹、重定位规则及 Kotlin 重定位参数纳入缓存键。重定位产物与构建工具的原始构件分开存储。

`PrimitiveLoader` 的普通加载和共享加载、Aether 及旧版依赖下载器都直接读取原始 JAR。`RelocationOutput` 在目标目录为每次重定位单独创建 `.part` 文件，写完后再替换缓存。重定位抛出异常时只清理本次写入的半成品，保留已有缓存。支持 POSIX 权限时，半成品和首次生成的 JAR 仅允许所有者读写（`0600`）。替换已有普通文件前恢复原属组和权限位，恢复失败时保留原文件。

### 4.2.1 用户级依赖缓存

同一系统账号启动的多个实例默认使用同一份依赖仓库。无需将整个 `libraries/` 或 `cache/` 复制到新服。框架引导、Aether 和旧版下载器按以下顺序处理固定版本的 JAR 和 POM。

1. 先读 Maven 本地仓库。有 `.sha1` 时核对摘要，本地安装且无校验文件的构件检查文件结构。目录依次取 JVM 的 `-Dmaven.repo.local`、环境变量 `MAVEN_REPO_LOCAL`（也支持 `MAVEN_LOCAL_REPOSITORY` 和 `M2_REPO`）、`MAVEN_ARGS` 或 `MAVEN_OPTS` 中的 `-Dmaven.repo.local`、设置文件中的 `localRepository`。默认使用 `~/.m2/repository`。
   - 用户配置目录依次取 `MAVEN_USER_HOME`、`MAVEN_CONFIG`、`~/.m2`，读取其中的 `settings.xml`。没有指定仓库时也会查找 `MAVEN_HOME` 或 `M2_HOME` 下的 `conf/settings.xml`。支持路径中的 `${user.home}` 和 `${env.变量名}`。不执行选项、不读取仓库认证配置。
2. 再查 Gradle 的 `caches/modules-2/files-2.1`。用户目录依次取 JVM 的 `-Dgradle.user.home`、`GRADLE_USER_HOME`、`GRADLE_OPTS` 中的 `-Dgradle.user.home`、`~/.gradle`。如果设置了 `GRADLE_RO_DEP_CACHE`，同时检查其下的 `modules-2/files-2.1`。目录名必须匹配构件摘要，出现不同内容时放弃直接选择。
3. 如果两处均未命中，会只读检查当前实例已预热的 `libraries/`。命中后直接使用原路径，不向这些来源补写、加锁或回填。缺失时使用 TabooLib 自管仓库，按来源和解析路径隔离下载。动态版本与快照仍由相应解析器处理。

默认根目录是运行账号的 `~/.taboolib/`。在启动前设置 `TABOOLIB_CACHE_ROOT` 可指定其他绝对路径。自举下载和旧版下载器按文件加锁，Aether 按可写仓库加锁，避免传递依赖图交叉写入。同一 JVM 的不同插件加载器先按锁路径互斥，再获取系统文件锁。重定位产物按源内容、规则和用途分开，发布前重新核对源指纹。源文件发生变化时丢弃半成品，最多重试一次。更换重定位工具或输出格式时须升级 `relocated/v1` 的目录版本。

| 目录 | 范围 |
|---|---|
| `~/.taboolib/repository/` | 按仓库来源隔离的缺失依赖和解析器元数据 |
| `~/.taboolib/relocated/v1/` | 框架、插件依赖的重定位 JAR、校验标记和 Provider 平台补充包 |
| `~/.taboolib/locks/` | 本机跨进程文件锁，运行期间不要删除 |
| 实例的 `cache/taboolib/<组名>/binary/`、`assets/` | 扫描、NMS 转译及资源等实例数据，不能让多个服共同写入 |

共享目录应使用支持文件锁与同目录原子移动的本地磁盘。只在互相信任的实例间共享。一个账号可以在本地发布同坐标的构件，其他实例下次启动时可能直接加载它。不要在运行中清理已加载的外部缓存文件。没有可写的用户缓存根目录时回退到实例模式。

设置 `TABOOLIB_CACHE_MODE=instance` 后，依赖使用实例的 `libraries/`，重定位沿用原有路径，跳过 Maven 和 Gradle 探测。旧配置中明确指定非默认 `file-libs` 时也默认保留实例行为。设置 `TABOOLIB_CACHE_MODE=shared` 可显式启用共享。JVM 参数 `-Dtaboolib.cache.mode` 和 `-Dtaboolib.cache.root` 分别优先于对应环境变量。该模式只控制磁盘缓存，与同一进程内的 `shared-space` 类加载设置独立。

### 4.2.2 选择运行时依赖来源

**主线功能，6.5.1 尚不支持。** 在 6.5.1 中，若要跳过构建工具缓存，可使用上一节的实例模式。它仍允许下载依赖。

启动前用 JVM 参数 `-Dtaboolib.dependency.source=production` 或环境变量 `TABOOLIB_DEPENDENCY_SOURCE=production` 指定策略。非空 JVM 参数优先。取值不区分大小写，未知值会报错。此设置和 `taboolib.cache.mode` 分别决定允许的来源和存储范围。

| 来源策略 | 共享缓存模式 | 实例缓存模式 |
|---|---|---|
| `default`（未配置） | 保持上面的 Maven、Gradle、实例预热目录和自管仓库顺序 | 保持原有实例目录和解析器行为 |
| `production` | 跳过构建工具仓库，先只读查找本服 `libraries/` 的固定版本，再用自管共享仓库，允许从配置的仓库下载 | 继续使用实例目录，允许下载 |
| `offline` | 和生产策略使用相同的本地来源，缺包或校验失败时不下载 | 只接受实例目录中已准备好的依赖 |

生产策略保留各解析器对快照和动态版本的原有处理。离线时请使用固定版本，不查询快照时间戳或远端版本。预热目录按 Maven 相对路径存放原始 JAR 和 POM，存在校验文件时校验摘要。不要把开发仓库显式配置为部署仓库或用作预热目录。共享根目录仍需可写以存放锁和重定位结果，不可写会回退到实例模式。

离线部署前，在可信环境用 `production`、相同的仓库配置和缓存模式启动全部插件并触发所需功能。保留该实例和自管仓库中的构件、校验文件、传递依赖的 POM 以及所需的资源，再切换到 `offline` 重启。若提示缺包，按提示坐标补齐后重试。不同仓库或解析器的缓存不能直接互换。

离线限制覆盖框架引导、共享模块补全、运行时依赖解析和运行时资源注解。它不拦截业务插件、服务端或其他组件自行发起的网络请求，也不禁止本地重定位和生成缓存。

### 4.2.3 类扫描缓存

扫描缓存保存在实例自己的 `cache/taboolib/<组名>/binary/scan-v2/`。输入键包含源 JAR 的 SHA-256、扫描和注入规则、框架版本、Reflex 类型命名空间与格式、写入器能力以及 Java 主版本。同组内内容相同但文件名不同的 JAR 可以复用结果。源摘要不可用时只解析当前输入。目录输入不持久化。平台注入索引按插件与代号独立存放，NMS 转译和用户级依赖缓存沿用各自的策略。

并行扫描直接从当前条目读取类和签名，显式绑定所属加载器。遵循 JAR 中央目录顺序，启用多版本时同名类使用当前 Java 支持的最高版本，拒绝同优先级冲突。这个顺序替代了旧的并发映射迭代顺序。服务冲突应指定优先级，不应依赖偶然的哈希顺序。框架、插件和额外来源的合并次序保持不变。

支持确定性写入的 Reflex 会按自然序生成 v1 类表，旧版只固定类名顺序，两者使用不同的输入键。联合构建可通过 `-PreflexVersion=<已提供的版本>` 选择对应的 analyser 和 reflex。注入名单使用 UTF-8、LF、无尾换行，零字节是有效空集。清单绑定输入、两份对象的长度和摘要，以及按 JAR 顺序排列的索引号。读取时先检查整套数据，再更新候选集。并发写者使用同目录临时文件和原子移动，最后发布带校验的清单。无法原子发布时继续使用内存类图。不会通过清空进程级反射缓存来隔离插件。

热读时每个输入仍计算源 JAR 的完整摘要，确认清单和候选名单。支持 `prepareFileIndex` 的 Reflex 允许同一框架加载器复用已校验的只读索引和遍历顺序。每次绑定都会创建新的类图与反序列化缓存，不保留插件加载器。每个框架加载器按最近访问顺序最多登记八份弱引用。1 至 8 MiB 的主表可以在首次读取时保留已校验的临时字节副本，登记的副本总计最多 8 MiB。命中后逐块比较磁盘内容与副本，避免重复计算同一对象的摘要。其他大小的主表、旧版 Reflex 或弱引用失效时执行完整摘要校验。不会只根据路径、长度或修改时间放行。

旧版扫描文件不迁移。新内容会产生新一代文件，以保障仍在使用旧切片的加载器。框架不会自动清理磁盘上的历史代际或中断留下的孤立对象。确需清理时先确认所有持有该实例类图的进程已退出，再按实例归档整个扫描缓存目录。不要让多个实例共用可写的实例缓存目录。

#### 运行时兼容性复验

在默认依赖仍为 1.2.6 时，可单独提供同一候选版本的两个主包。先核对来源、版本和摘要，再在仓库根目录运行以下任务。无需安装到本地 Maven 仓库，也无需改变默认依赖。

```bash
./gradlew :common-util:verifyReflexCompatibility \
  -PcandidateAnalyser="$ANALYSER_JAR" -PcandidateReflex="$REFLEX_JAR"
```

任务保持编译期依赖不变。在独立 JVM 中依次用默认库冷写、候选库冷写和热读、默认库回滚热读，核对写入器能力、缓存键、主表字节与逻辑遍历顺序。再用两个干净目录对比候选库生成的主表、名单和清单。实服插件顺序与停用重载另见[共享提供者回归](https://github.com/wcpe/taboolib/blob/main/e2e/shared-provider/README.md)。

切换写入器会为每个实际扫描的 JAR 重新生成对应的清单，内容相同的对象可按摘要复用。恢复原始输入、框架版本、运行时命名空间及 Java 主版本且旧清单完整时可直接热读。平台注入索引另按插件路径、插件内容、框架版本和已加载模块集合校验。丢失或损坏的记录需要重建。替换内嵌库须重新组装对应的提供者或独立包并重启服务端，消费者热重载不会替换已有框架加载器。

### 4.3 两个配置文件

先检查实际运行的 jar 内 `META-INF/taboolib/` 下的文件。下表描述 [PrimitiveSettings](https://github.com/wcpe/taboolib/blob/main/common/src/main/java/taboolib/common/PrimitiveSettings.java) 在没有额外配置覆盖时的行为。`common/default-settings/` 中的示例值与 Provider 构建时生成的配置可以不同。

| `version.properties` 键 | 缺省值 | 当前 Provider |
|---|---|---|
| `taboolib` | `skip` | 构建时的框架版本 |
| `kotlin` | `1.8.22` | `2.3.21` |
| `kotlin-coroutines` | `1.7.3` | `1.8.1` |
| `kotlin-relocation` | 未声明，使用版本化包名 | `shared` |
| `skip-kotlin-download` | `false` | `false` |
| `skip-kotlin-relocate` | `false` | `false` |
| `skip-taboolib-relocate` | `false` | `true` |

| `env.properties` 键 | 作用 |
|---|---|
| `debug`、`force-download-in-dev` | 调试日志和开发模式下框架模块的强制下载 |
| `repo-central` | 引导依赖使用的中央仓库地址 |
| `repo-taboolib`、`repo-reflex` | 支持逗号或分号分隔的仓库列表。WCPE 公共仓库优先，自定义仓库按序去重，末尾补充上游仓库 |
| `file-libs`、`file-assets` | 实例模式下的库目录（默认 `libraries`）和资源目录（默认 `assets`） |
| `enable-isolated-classloader`、`shared-space` | 是否启用隔离模式、共享叶子依赖 |
| `module`、`bundled-modules` | 需要加载和已经内嵌的模块名，使用英文逗号分隔 |

### 4.4 Bukkit NMS 预绑定读取器

公开成员直接在 `nmsProxy` 实现中调用。Java 17 及以上可在实现类的构造阶段为非公开成员创建只读访问器。传入实际声明类、Mojang 成员名以及精确的字段类型，示例使用 1.20.1 的 Spigot 类名。

```kotlin
private val jump = nmsFloatMethod<Entity>("getBlockJumpFactor")
private val packets = nmsIntField<PlayerConnection>("receivedMovePacketCount")
private val pending = nmsFieldPresent<PlayerConnection, Vec3D>("awaitingPositionFromClient")
```

调用方应在注册输入事件前初始化代理。映射、签名及访问权限在绑定时验证，绑定失败会抛出异常。之后的 `jump(entity)` 保留虚方法分派，`packets(connection)` 和 `pending(connection)` 每次读取当前字段。访问器不保存实体或字段值，调用方仍须遵守实体线程归属。

读取器使用 Java 隐藏类和巢成员访问，生成的指令为 `INVOKEVIRTUAL` 或 `GETFIELD`。当插件与服务端分属不同的未命名模块时，首次绑定会在获准定义类的目标包中定义一个无状态的本地入口。该入口只依赖 JDK，随宿主加载器回收。读取器按插件上下文、声明类和成员签名缓存，在对应插件停用时释放。常驻服务端类不保存插件定义的读取器或缓存键。装配过程使用 `MethodHandles.Lookup`，读值过程不做反射、句柄调用或按名称查询。

---

## 5. 平台抽象层

### 5.1 服务提供者模式

`common-platform-api` 定义服务接口和 `@PlatformService`。各平台提供带 `@Awake` 的实现，[PlatformFactory](https://github.com/wcpe/taboolib/blob/main/common-platform-api/src/main/kotlin/taboolib/common/platform/PlatformFactory.kt) 依据实现类的接口把实例存入当前上下文的服务表。跨平台模块只依赖 `common-platform-api`，避免直接引用 Bukkit 等平台实现。

典型抽象包括 `ProxyCommandSender`、`ProxyPlayer`、命令、事件、`PlatformExecutor`（通用调度）与 `PlatformScheduler`（归属调度）。

### 5.2 调度器与 Folia 归属执行

| 作用域 | 适用任务 |
|---|---|
| 全局 | 与具体区块、实体无关的全局任务 |
| 区域 | 指定区块或方块的状态操作 |
| 实体 | 需要跟随实体跨区域移动的操作 |
| 异步 | 不访问受线程约束的世界状态的计算或 I/O |

`Bukkit.isPrimaryThread()` 和全局调度都不能证明当前线程拥有目标。操作实体或方块时，使用 [OwnedExecution.kt](https://github.com/wcpe/taboolib/blob/main/common-platform-api/src/main/kotlin/taboolib/common/platform/function/OwnedExecution.kt) 中的归属执行 API。

- `submitEntityOwned` 和 `submitLocationOwned` 在 `delay <= 0`、`period <= 0` 且当前线程已拥有目标时同步执行。延迟和周期任务需要调度。
- `supplyEntityOwned` 和 `supplyLocationOwned` 返回 `CompletableFuture`。已拥有目标时直接计算并完成结果，避免归属线程阻塞等待自己的队列。
- 实体在任务执行前退役时，提交型 API 可用 `onRetired` 收尾，结果型 API 会异常完成。脚本续体只用 `thenRun` 会遗漏异常路径，应覆盖异常和离线处理。
- 调度服务缺失或无法解析目标时存在普通调度的兼容路径。Folia 集成需要验证实际归属与目标类型，不能依靠 `runSync`、`sync` 或兼容路径保证线程安全。

---

## 6. Kotlin、协程与共享运行时

### 6.1 三条供给路径

[RuntimeEnv.init()](https://github.com/wcpe/taboolib/blob/main/common-env/src/main/java/taboolib/common/env/RuntimeEnv.java) 根据实际版本配置、隔离模式和类可见性决定是否加载 Kotlin 与协程。

| 路径 | 条件与行为 |
|---|---|
| 构建期内嵌 | 插件打包时已提供匹配的类，可用 `skip-kotlin-download=true` 关闭下载。该开关本身不打包依赖 |
| 复用可见依赖 | 非隔离模式先探测 Kotlin 和协程。已能解析所需类时，可复用插件自身或其他可见加载器里的类 |
| 运行期按需加载 | 标准库缺失时加载标准库和 JDK 8 扩展。协程缺失时单独加载协程，并保留其对标准库的重定位规则 |

`skip-kotlin-download=true` 或旧配置 `kotlin=null` 会关闭两项下载。`kotlin-coroutines=null` 只关闭协程下载。

隔离模式跳过环境探测。若同时启用叶子库共享，加载期间会临时将依赖目标切换到共享加载器。当前 Provider 允许按需加载，内嵌框架模块的服务端首次启动仍可能需要网络。

### 6.2 重定位命名规则

从 6.5.0 开始，Provider 和使用配套构建插件生成的共享瘦包在 `version.properties` 中写入 `kotlin-relocation=shared`。Kotlin 引用固定映射到 `taboolib.kotlin.*`，协程引用映射到 `taboolib.kotlinx.coroutines.*`。提供者根据自己的版本配置解析依赖，消费者保留编译版本信息。框架 API 签名、类探测字符串、启动预热和按需补齐的模块都要使用相同的包名。

6.4.x 等历史共享包、独立内嵌包、按需加载的独立包和自带引导的回退包默认使用版本化包名。首次切换到固定包名时，按[共享插件迁移步骤](provider.md#迁移到固定包名)重建全部旧共享消费者，再和 Provider 一起停服替换。仅凭 `skip-taboolib-relocate=true` 无法区分共享提供者和回退包。`PrimitiveSettings.formatVersion()` 去掉版本中的点、下划线和连字符。下表仅列出版本化示例。

| Kotlin | 协程 | Kotlin 包 | 协程包 |
|---|---|---|---|
| 1.8.22 | 1.7.3 | `kotlin1822` | `kotlin1822x.coroutines173` |
| 2.1.0 | 1.7.3 | `kotlin210` | `kotlin210x.coroutines173` |
| 2.3.21 | 1.8.1 | `kotlin2321` | `kotlin2321x.coroutines181` |

[Provider 构建脚本](https://github.com/wcpe/taboolib/blob/main/provider/build.gradle.kts)使用 ASM 同步改写字节码引用和对应字符串常量，保留 `kotlin/Metadata`、`kotlin/Deprecated` 等注解的原名。修改版本时要一起核对包名映射、生成的版本配置和消费者的依赖。

### 6.3 多插件共存的历史实测

在一次 Paper 1.20.1 测试中，三个插件各自内嵌依赖，分别通过自己的 `PluginClassLoader` 定义 Kotlin 与协程类。该服务端的系统类路径上没有预装 Kotlin。

| 插件 | Kotlin | 协程 |
|---|---|---|
| 低版本探测插件 | 1.6.21 | 1.6.4 |
| 高版本探测插件 | 2.0.0 | 1.9.0 |
| ServerProbe | 2.1.0 | 1.7.3 |

三组依赖在这次测试中可以共存。ServerProbe 当时使用的 `version.properties` 如下，供复盘旧部署时比对。

```properties
kotlin=2.1.0
kotlin-coroutines=1.7.3
taboolib=6.3.0-wcpe.11
skip-kotlin-download=true
skip-kotlin-relocate=false
```

### 6.4 如何检查 Kotlin 环境

1. 读取实际 jar 的版本配置。共享部署先检查提供者，再检查消费者字节码引用的 Kotlin 与协程包名。
2. 检查 [TabooLib](https://github.com/wcpe/taboolib/blob/main/common/src/main/java/taboolib/common/TabooLib.java) 的探测目标。源码中 `isKotlinEnvironment()` 和 `isKotlinCoroutinesEnvironment()` 分别通过 `ClassAppender.getClassLoader()` 查找 `kotlin.Lazy` 和 `kotlinx.coroutines.CoroutineScope`。打包时这些字符串可以一同重定位，已核对正式版成品，6.5.0 和 6.5.1 的 Provider 探测 `taboolib.kotlin.Lazy` 和 `taboolib.kotlinx.coroutines.CoroutineScope`，6.4.7 则探测 `kotlin2321.Lazy` 和 `kotlin2321x.coroutines181.CoroutineScope`。
3. 若标准库可见而协程缺失，检查打包模式和下载开关。共享包与提供者须采用同一种包名规则，并核对所用 API 的二进制兼容性。独立包可自行补齐目标版本，旧独立包需要重新构建才能使用分开探测和加载的逻辑。
4. 保留 `RuntimeEnv.warmupKotlinCoroutines()`。启动阶段预热能避免 `Dispatchers` 或 `CoroutineExceptionHandler` 在登录异步线程首次初始化时使用不合适的类加载上下文。

### 6.5 手工拼装插件的失败案例

旧版 Paper 1.20.1 测试曾把引导器和平台入口直接解压后合并，再手写配置。非隔离模式下，运行时把 Kotlin 1.8.22 重定位为 `kotlin1822.*`，原引导类仍在查找 `kotlin.Lazy`，导致环境校验失败。若另一个插件恰好暴露原包名，探测还可能提前跳过下载，最终在业务代码中出现 `NoClassDefFoundError: kotlin1822/LazyThreadSafetyMode`。

使用消费者 Gradle 插件生成平台描述文件和模块清单。排查类似问题时，逐项比对类引用、字符串常量、运行时配置与实际提供依赖的加载器。单独修改下载开关无法补齐缺失的类。

### 6.6 统一版本后的复用条件

另一组 Paper 1.20.1 历史测试记录了 ServerProbe、CoreLib 与 MultiCurrencyEconomy 三个插件的类定义来源。

| 配置 | 观察结果 |
|---|---|
| ServerProbe 与 CoreLib 使用 Kotlin 2.1.0，MultiCurrencyEconomy 使用 2.3.21 | ServerProbe 定义 `kotlin210`，CoreLib 复用。MultiCurrencyEconomy 从自己的加载器提供 `kotlin2321` |
| 三者统一使用 Kotlin 2.3.21 和协程 1.8.1 | `kotlin2321.Lazy` 及观测到的 24 个 `kotlin2321x.coroutines181` 类都由 ServerProbe 定义。CoreLib 的加载器没有额外的 Kotlin jar |

该结果依赖于插件加载器间的可见性和各自 jar 内的内容。统一版本使包名一致，实际共享仍需检查类的定义加载器。不同插件各自内嵌相同类时，可能保留多个副本。

消费者迁移时需一起核对 Kotlin Gradle 插件版本、`version.coroutines`、实际打包的依赖和 Provider 的运行时配置。使用 KSP 的项目还应检查其与 Kotlin 及 Gradle Wrapper 的兼容性。

---

### 6.7 共享框架模式与每插件上下文（TabooLibContext）

独立包通常把框架重定位到自己的包下。共享模式中，Provider 保留 `taboolib.*` 原包名，多个瘦消费者复用它定义的框架类。这样可以减少重复类定义，实际内存收益还要分别观察回收后的堆、元空间和进程驻留内存。

#### 每插件状态

共享类的静态初始化只执行一次。为避免多个插件覆盖彼此的生命周期、扫描结果、服务或入口实例，[TabooLibContext](https://github.com/wcpe/taboolib/blob/main/common/src/main/java/taboolib/common/TabooLibContext.java) 按插件保存以下状态。

| 状态 | 位置 |
|---|---|
| 生命周期阶段/任务表 | `currentLifeCycle` / `lifeCycleTask` |
| 唤醒类 | `awakenedClasses`（`TabooLib.getAwakenedClasses()` 路由） |
| 平台服务表 | `serviceMap`（`PlatformFactory.serviceMap` 门面路由） |
| Plugin 实例 | `plugin`（`Plugin.getInstance/setInstance` 路由） |
| 扫描状态 | `extensions["taboolib.scan"]`（`ProjectScanState`） |
| 临时数据目录、文件缓存及自动保存注册状态 | `extensions["taboolib.module.configuration.LocalData.state"]`（`LocalDataState`） |
| 配置文件和语言设置 | `extensions["configuration.files"]`、`extensions["lang.state"]` |
| Kether 工作目录、执行器、缓存及解析选项 | `ScriptRuntime` |
| 访问者状态 | `extensions["taboolib.visitor"]`（`VisitorState`） |
| 停止标记 / 类查找器 | `stopped` / `classFinder` |

`TabooLibContext.current()` 优先使用线程绑定的上下文。无绑定时尝试从业务类调用栈推断归属，无法确定时回退到首个上下文。平台入口通过 `bind/unbind` 切换上下文，异步回调应在提交时捕获上下文，执行时恢复。

引导上下文注册的生命周期任务同时写入模板，后续插件调用 `claim` 时复制模板。这样模块可初始化一次，各插件仍能按自己的类图执行扫描、注入和释放。

#### 修改共享代码时的关键规则

- 在 Bukkit 构造函数中绑定上下文后触发 `CONST` 和 `INIT`。静态初始化只负责共享引导。
- `ProjectScanState` 合并当前插件 jar 和提供者 jar 中的框架类。按包名过滤提供者的业务类，避免误唤醒。全命中时复用扫描映射，混合包使用按键过滤的只读视图。`filterKeys` 会提前读取全部命中值，令每个消费者长期持有一份框架反射结构。
- `createTempData` 和兼容入口 `createLocal` 按上下文和相对路径复用配置。每个上下文只注册一个自动保存任务，首次成功注册的周期生效，失败后可以重试。`LocalData.saveAll()` 只保存当前上下文的文件。未使用临时数据的插件关闭时无需创建状态。
- 解析消费者业务类用 `context.pluginClassLoader`。共享模式下，`ClassAppender.getClassLoader()` 可能指向提供者。
- 进入 `parallelStream` 前先将所需状态捕获到局部变量，禁止依赖工作线程上的上下文推断。
- 按需下载 Reflex 时，补全模块使用协商后的版本化命名空间。通用提供者在 `bundled-modules` 登记 `common-reflex`，补全模块沿用内嵌的 `taboolib.library.reflex`。若分成两份，补全模块无法使用内嵌 NMS 注册的字段和方法映射。
- 模块扫描结果 `extraLoaded*` 保持共享，使后续消费者能看到已加载模块的服务。插件自己的 `executorService`、`commandService` 等需要按当前上下文经 `PlatformFactory.getService` 解析，禁止跨插件缓存服务实例。
- 共享消费者的 Kether 注册按 `(上下文, 命名空间, 名称)` 或 `(上下文, 绑定类, 属性 ID)` 记账。解析、执行和属性读写使用定义方的上下文。关闭时只移除自己的定义，恢复仍有效的前一项，并让引用旧动作的缓存失效。
- 共用同一份框架的插件直接使用本地 Kether 注册表和内部事件总线。Kether 与数据包只向其他框架转发。旧版独立插件发布或撤销同名动作时，保留共享框架的本地定义。
- 文件监听线程由引导上下文管理。内部事件、配置重载、协程和告示牌输入回调需要恢复注册方上下文。消费者停用时只清理自己的任务、监听器、命令、权限和菜单。

#### 部署形态与依赖声明

[Gradle 构建插件 3.2.0](gradle-dsl.md) 默认生成共享版。选择 `packaging(SHARED, EMBEDDED)` 时，两份归档使用同一份未重定位的业务内容，分别生成入口、模块清单和运行库映射。共享主包与独立内嵌包只需安装一个。

旧 DSL 默认开启 `sharedTabooLib`。仅声明 `bundleModules = true` 时，按独立包处理。两个开关显式同时开启会报错。`sharedTabooLibFallback` 需要共享模式生效。

Velocity 共享消费者通过入口注解或注入的数据目录名认领上下文。BungeeCord 和 AfyBroker 的入口使用自身 JAR 认领上下文。这三个平台释放资源时先从消费者的类加载器读取，缺少时再查提供者，读取成功后才创建目标文件。

Bukkit（含 Paper、Folia）、BungeeCord、Velocity 和 AfyBroker 的共享消费者都通过平台父类识别。获取插件实例时应在当前上下文中解析，避免把第一个使用者的实例缓存为全局属性。跨插件调用通过 `SharedOpenContainer` 按目标实例查找仍有效的上下文，在调用完成或抛出异常后恢复调用方。插件卸载后，旧容器不能指向同名的新实例。

Bukkit 混装时，共享消费者使用引导插件的名称作为跨框架回调地址。调用独立插件时，从目标插件的加载器解析重定位后的 `OpenAPI`，按声明的 `call(String, Object[])` 签名派发。运行阶段停用目标插件后，原有容器失效。

Bukkit 瘦消费者的入口依赖提供者中的框架类，提供者必须先加载。默认名称为 `TabooLib`，自定义名称时要同步调整 `providerName`（旧名 `env.sharedTabooLibProviderName`）。下表保留旧 DSL 的配置对照，依赖声明仅指 Bukkit。

| 形态 | 配置 | Bukkit 对提供者的依赖 | 语义 |
|---|---|---|---|
| 瘦消费者（默认） | 不设置，或 `env { sharedTabooLib = true }` | `depend: [TabooLib]` | 保留对原包名的引用和模块声明，框架类由提供者加载 |
| 独立包 | `env { bundleModules = true }`（未显式开启共享） | 无 | 内嵌所选模块，默认重定位 |
| 提供者 | 在独立包的 `version` 块中加 `skipTabooLibRelocate = true` | 无 | 保留原包名 `taboolib.*` 供瘦消费者共享 |
| 回退变体 | `env { sharedTabooLibFallback = true }`（保持共享开启） | `softdepend: [TabooLib]` | 保留引导代码并自托管，仍可能下载模块 |
| 传统按需下载 | `env { sharedTabooLib = false }` | 无 | 关闭共享，沿用运行期按需下载模块的旧模式 |

通用版的四个平台共用 `TabooLibProvider-<version>.jar`，6.4.6 的分包附件和消费者迁移方法见[部署指南](provider.md)。管理员将它放入服务端 `plugins/` 后重启。提供者本身需要手动安装，消费者的模块补全机制无法代替它。

#### 共享框架入口与模块补全

[SharedFrameworkCheck](https://github.com/wcpe/taboolib/blob/main/common/src/main/java/taboolib/common/SharedFrameworkCheck.java) 比较框架入口和插件主类的定义加载器。两者不同且均非空时，通过已完成引导的 `PrimitiveLoader` 执行 `ensurePluginModules`。为避免跨插件资源查找命中提供者的同名文件，它直接读取消费者 jar 内的配置。

共享入口不比对声明的版本号。补全模块使用运行中框架的版本，二进制兼容性需要实际验证。接口不匹配仍可能导致 `NoClassDefFoundError` 或 `NoSuchMethodError`。

消费者构造时读取自身 jar 内 `env.properties` 的 `module=`，避免 `PrimitiveSettings` 只读取提供者配置而遗漏消费者的声明。先跳过核心模块和提供者已登记在 `bundled-modules=` 中的模块，再按提供者加载器维护的模块集合查重。同一加载器内只补全一次。重载提供者后，新加载器重新确认模块是否可用。

未命中时，从本地缓存或远程仓库取得模块 jar，选取代表类（优先 `extra.properties` 的 `main` 类）交给消费者类加载器试解析。仅在无法解析时加载模块，避免重复定义导致类型分裂或注入错乱。

补全时还需保证已启动的插件能看到新模块。

- `TabooLibContext.suppressInference` 暂停调用栈推断。生命周期任务先登记为模板，再分发到已有上下文。尚未到达该阶段的任务正常入队，已经越过该阶段的任务先缓冲，补全结束后按阶段和优先级排序，在各自上下文中执行。
- `extraLoadedClasses` 更新后递增 `scanGeneration`。各插件在扫描开始时记录代数，若扫描中途加入新模块，下一轮即可发现差异并重建缓存。
- 框架类中带 `@Inject` 的候选名单取进程级并集，避免已有插件的旧快照提前滤掉新模块里的 `@Awake` 类。

#### 共享模式的限制

- 先核对包名，再核对 API 兼容性。新共享包固定引用 `taboolib.kotlin` 和 `taboolib.kotlinx.coroutines`，版本号表示编译或运行库基线。若消费者调用了提供者缺少的 API，包名一致也可能在调用时报错。只有采用版本化重定位时，版本号才参与生成目标类名。
- 模块级 `@Awake` 可能在多个插件的生命周期中执行。监听器注册和共享单例初始化需考虑重复执行。
- `Reflex.clearCaches()` 会影响共享缓存。消费者关闭时从上下文注册表和调用栈缓存移除。首个上下文仍承担模板和默认上下文职责，替换提供者时应重启进程。
- 在模块初始化期间直接写上下文状态，可能只影响首个插件。需要逐插件生效的逻辑应登记为生命周期任务。
- 启用 `enable-isolated-classloader` 后共享模块补全会跳过，不能组合使用这两种部署方式。

#### 共享部署历史验收（Paper 1.20.1）

| 场景 | 当时观察到的结果 |
|---|---|
| 一个提供者、两个瘦消费者 | 各插件的 `Plugin.getInstance()`、生命周期、`@Awake` 和注入缓存键均保持隔离 |
| 消费者独有的模块 | 初始化入口只执行一次，三个上下文各执行一遍生命周期任务。已越过 `CONST` 的上下文补执行了任务。优先级 5 的任务先注册，执行时优先级 1 的任务仍排在前面 |
| 回退消费者 | 无提供者时两个回退插件均能独立启动。提供者、瘦消费者与回退消费者混合部署时，已存在模块没有重复加载 |
| CoreLib 1.4.1 与 Provider | 资源释放和 Redis 配置解析通过。此次验收发现并修复了两处问题，`releaseResourceFile` 改用当前插件加载器，`ConfigLoader.files` 的缓存键增加上下文名 |
| 同名临时文件 | 在独立和共享两种部署中，两个插件的延迟回调、定时保存和 `DISABLE` 阶段写入的数据均正确隔离 |

批量对照使用 5、20、50、100 个合成插件，分别运行独立重定位包和共享瘦包。共享组另有一个提供者。24 批（含 8 批预热）共 1,050 次业务插件启动，6,300 条生命周期、唤醒及延迟任务记录的实例、配置与框架归属均正确。

在 Paper 1.20.1、JDK 21、G1、无玩家、相同世界和已预热缓存下，100 个插件正反顺序各测一次，结果如下。

| 指标 | 独立组 | 共享组 |
|---|---|---|
| 启动进程至服务端就绪的平均耗时 | 24.55 秒 | 10.68 秒 |
| 完整 GC 后整服堆均值 | 363.8 MiB | 303.3 MiB |

共享组存活的 `ReflexClass` 对象数在按需过滤优化前为 110,600，优化后与独立组相同，均为 100。上述数据仅反映该次启动测试，不能据此推算生产环境的长期负载。

#### 共享服务端更新步骤

1. 确认平台、提供者版本和消费者所需的模块，核对 Kotlin 与协程包名。旧的 `shared-compat` 配置已失效。
2. 停服后替换提供者并重启。已内嵌的模块会直接跳过补全，因此修复这类模块时需要重建并更新提供者。
3. 用多个消费者验证生命周期、独立配置、资源释放和延迟任务。若怀疑旧字节码仍被加载，先确认定义加载器和实际 jar 来源。运行期的重定位产物会按源文件内容指纹自动重建。

---

## 7. 构建与发布

### 7.1 本地构建

在仓库根目录使用 JDK 21 和 [Gradle Wrapper](https://github.com/wcpe/taboolib/blob/main/gradle/wrapper/gradle-wrapper.properties) 9.9.3。Gradle 命令串行执行，单次构建可以并行处理任务。

```bash
./gradlew --version
./gradlew :common-util:build
./gradlew :platform:platform-bukkit-impl:build
./gradlew build
```

框架源码使用 Kotlin 构建插件 1.9.24，`languageVersion` 与 `apiVersion` 为 1.8，启用 `-Xjvm-default=all`。Java 和 Kotlin 默认生成 Java 8 目标字节码。服务端及其依赖仍可能要求更高的 Java 版本。

普通 `jar` 位于各模块的 `build/plain-libs/`，供项目间依赖和单测使用。Maven 发布与 Provider 组装使用 `build/libs/` 下经 Shadow 9.6.1 重定位的产物。Provider 另外使用 ASM 9.9 处理类引用和注解。

### 7.2 共享提供者产物

```bash
./gradlew :provider:check
```

[Provider 构建脚本](https://github.com/wcpe/taboolib/blob/main/provider/build.gradle.kts) 将 `TabooLibProvider-<version>.jar` 写入 `provider/build/libs/`。通用版只发布这一份附件，Maven 坐标为 `top.wcpe.taboolib:provider:<version>`。`:provider:test` 直接使用本次 `providerJar` 的产物，核对四个平台入口、版本、内嵌模块、默认资源、引导顺序和补充包完整性。

| 位置 | 模块与加载时机 |
|---|---|
| 主包 | 四个平台入口与实现、核心模块、Basic、聊天、I18n，以及 `kether.yml` 和 `datasource.yml` 默认资源。平台服务依照 `@PlatformSide` 参加注入，AfyBroker 的入口和实现在同一模块 |
| `META-INF/libraries/taboolib/BUKKIT.jar` | 在 Bukkit、Paper、Folia 上加载 Bukkit 工具、NMS、命令帮助和 Kether。NMS 通过补充包的 `extra.properties` 初始化 |
| `META-INF/libraries/taboolib/VELOCITY.jar` | 在 Velocity 上加载 Incision，其他宿主不会因为安装通用包而自动启动 Incision |

宿主读取自身的描述文件，框架按 `Platform.CURRENT` 选择补充包。公共环境和扫描器就绪后，`ProviderModules` 按内容摘要将补充包写入当前模式的重定位缓存目录，由提供者的加载器加载。补充包已完成构建期重定位，`PrimitiveLoader` 不再对它二次重定位。初始登记来自 `bundled-modules`，补充包初始化成功后才追加 `bundled-modules.<平台>` 列出的模块。BungeeCord 和 AfyBroker 使用主包即可。

提供者中的 Reflex 和 Velocity 补充包中的 Incision 使用 `org.objectweb.asm9`，字节码引用和反射探测字符串保持一致。某些旧版 Velocity（例如 3.1.1）向插件暴露不含 `ASM9` 字段的旧版 ASM。通用提供者仅在该条件下通过隔离加载器执行首次重定位，避免引导依赖混用不同版本的 ASM。其他平台沿用原有引导路径。

### 7.3 版本与发布流程

| 场景 | 版本来源与结果 |
|---|---|
| 本地构建 | 优先使用 `-Pversion`。未指定时先找当前提交的有效版本标签，再用可达标签、提交距离和短哈希生成开发版本。没有匹配标签时回退到 `0.0.0-dev` |
| 本地联调 | `./gradlew publishToMavenLocal -PdevLocal` 向本地 Maven 发布带 `-local` 后缀的构件。该选项作用于发布版本，Provider jar 中的元数据仍使用项目版本 |
| [正式发布](https://github.com/wcpe/taboolib/blob/main/.github/workflows/publish.yml) | 推送有效的 `vX.Y.Z` 标签触发，也支持符合校验规则的预发布后缀。工作流以标签版本完成 `build` 和候选验收，再发布到 `maven-tabooproject-release` 并创建 GitHub Release |
| [快照发布](https://github.com/wcpe/taboolib/blob/main/.github/workflows/snapshot.yml) | 仅手动触发，必须显式填写完整版本，如 `X.Y.Z-SNAPSHOT`。工作流以指定版本完成 `build`，再发布到 `maven-snapshots`。上传的工作流产物名称包含提交短哈希，不创建 Release |

开发版本只标识当前构建。快照工作流禁止自动推导下一版本。远程发布非快照构件时，根构建脚本还会检查当前提交是否有与发布版本匹配的标签。

#### 正式候选验收

在发布工作流手动填写未使用的版本号可做预演。手动运行只向隔离文件仓库写入，不需要正式发布凭证，不创建标签、Release 或快照。推送标签才执行正式上传，仍须通过原有版本校验。两个路径均先执行完整构建，再用同版本单独执行 `verifyStagedRelease`，由它调用 `stageRelease` 并逐件核对。不要将组装和暂存合并成并行任务，避免多个源码归档任务同时写入同名文件。

`stageRelease` 从各 Maven 发布对象收集主 JAR、源码包和 POM。Provider 只含主包与 POM。每轮使用空的 `.tmp/release/` 或用 `-PreleaseDir` 指定全新工作目录。`manifest.tsv` 首行记录版本、提交、上一正式版、模块数，其余行记录每份文件的 SHA-256 和 Maven 相对路径。上下游都不应使用日常开发仓库中的同坐标副本。依赖基线取第一父提交可达的最高稳定标签，需完整拉取标签与历史。

| 必需场景 | 消费者、操作与判定 |
|---|---|
| Paper 和 Folia 1.20.1 玩家 | 当前与上一正式版分别编译双消费者和独立插件，使用同一个候选 Provider。验证入服、重连、交互、停用和端口回收 |
| Paper 和 Folia 1.20.1 无人服 | 当前消费者混装，验证不需要玩家的生命周期、模块及上下文检查。玩家交互不适用 |
| BungeeCord、Velocity | 当前消费者验证按需 Kether，旧消费者验证基础场景。代理不执行游戏服、玩家和独立 Bukkit 插件检查 |
| AfyBroker | 同上。仓库机密 `AFYBROKER_URL` 和变量 `AFYBROKER_SHA256` 提供受信任的启动包与摘要。两者均未配置时单列未执行，不计入通过。配置不全、下载或校验失败均阻断 |

发布验收由 [构建插件](https://github.com/wcpe/taboolib/blob/main/build-logic/README.md#发布验收) `taboolib.release` 提供。它在独立的 JDK 21 进程中执行验收，与共享回归工程复用同一个 `release-receipt` 库。两者均不进入框架发布件。固定服务端清单 `build-logic/release/servers.tsv` 同时约束在线和离线启动包，当前采用 Paper 1.20.1 构建 196、Folia 1.20.1 构建 17、BungeeCord 构建 2122、Velocity 3.5.1 构建 615。变更版本时同时复核上游发布记录和 SHA-256。AfyBroker 自备包使用独立配置的摘要标识。

每组独立启动并在同一目录重启。执行前验证实际启动包摘要。候选清单、平台、服务端摘要、消费者版本、混装标志、客户端版本和轮次共同确定本轮标识。提供者实际来源、插件及阶段名随回执记录，驱动验证后封存每个回执的文件名和摘要。`verifyRelease` 再核对两轮回执、服务端实际安装的插件、补全模块和全部待发布文件。这里覆盖共享发布的必要场景，不替代 #61 的逐项适用性分类和 #62 的旧版本、无人服扩展矩阵，未执行的版本不计入验收结果。

本地预演需要 JDK 21 和全新目录。先将 `VERSION` 设为预演版本号，不带 `v` 前缀。默认沿用实机回归的服务端准备任务。可在离线环境设置 `REHEARSAL_FIXTURES` 指向受控测试资源目录，其中包括已缓存的构建插件与上一正式版的 Maven 仓库 `repository/`、`mcbot`、按平台命名的启动包及同名种子目录（`paper`、`folia`、`bungee`、`velocity`、`afybroker`）。离线配置须提供五个平台，并设置 `AFYBROKER_SHA256` 为自备包已核实的 SHA-256。插件打包和运行期的其他依赖也需预热。

```bash
mkdir -p .tmp
work=$(mktemp -d "$PWD/.tmp/rehearsal.XXXXXXXX")
flags=(--no-parallel -Pversion="$VERSION" "-PreleaseDir=$work" -PreleaseRehearsal)
./gradlew build "${flags[@]}"
./gradlew verifyStagedRelease "${flags[@]}"
mkdir "$work/approved"
cp "$work/manifest.tsv" "$work/approved/"
bash .github/scripts/verify-shared.sh "$work"
./gradlew verifyRelease "${flags[@]}"
cp "$work/verified.tsv" "$work/approved/"
export RELEASE_PROOF_SHA256=$(sha256sum "$work/verified.tsv" | cut -d' ' -f1)
./gradlew verifyReleaseHandoff publishCandidate "${flags[@]}"
./gradlew verifyRehearsalDelivery "${flags[@]}"
```

#### 正式交付及恢复

线上验收作业在启动服务端前单独归档已经核对的 `manifest.tsv`，保留 90 天。即使后续上传失败也能取回逐件清单。验收通过后只交接每轮的标识和回执摘要。发布作业在全新执行器检出相同提交，不恢复实机作业的 Gradle 缓存，也不接收原始回执、脚本和构件。它独立重建所有文件，按归档编号取回清单，核对清单、场景和回执证明后才向正式 Maven 上传步骤提供写入凭证。手动预演走相同的跨作业验证路径。本机示例使用同一份文件模拟交接，仅用于文件仓库演练。

1. 正式上传前核对版本和提交，检查全部输入与清单，并检查 Maven 目标文件和同名 Release 不存在。每个上传任务再次核对本次验收状态与自己的文件摘要。凭证只在对应的上传步骤提供，禁止把原始日志、服务端目录或配置作为附件。
2. 上传后从 Maven 发布仓库逐个取回并核对所有主包、源码包及 POM。GitHub 只传递经过验收的同一份 Provider 主包，创建 Release 前校验一次，再从 Release 下载校验一次。公开摘要只记录版本、提交、摘要和脱敏后的验证结果。
3. 若中途失败，先停止重发。保留受控的候选清单，对照标签提交和公开清单摘要，逐件确认远端状态。预检的 404 表示目标不存在，上传后的 404、限流、服务端错误和暂时断连最多尝试三次。若仍未成功，先恢复访问，再以 `readback` 模式只读复核。任何同坐标摘要冲突均须停止，由维护者决定撤销错误发布或改用新版本，不移动标签或覆盖现有文件。
4. 若 Maven 已部分写入，禁止直接重跑全部发布。由仓库管理员按清单确认仅缺少的文件并恢复仓库元数据，无法确认原始字节时改发新版本。若 Maven 完整而仅缺 GitHub 附件，从已核验的 Maven Provider 取回同一包，按正式命名补传缺失附件并再次下载比对。已有同名附件时不使用覆盖参数。恢复记录只保留坐标、状态和摘要。

### 7.4 依赖解析与构建耗时

- 服务端大包和旧版平台依赖优先从 TabooProject 解析。`bungeecord-chat` 的 1.17、1.20 优先走该仓库，1.21-R0.4 走 Maven Central。`velocity-api` 和 `velocity-brigadier` 优先走 PaperMC，Reflex 和 mc-testkit 优先走 WCPE。
- 设置脚本按请求版本直接解析 Kotlin、Shadow、mc-testkit 的插件实现模块。升级时需核对实现坐标。未单独指定版本的子项目沿用根工程的插件。
- 根构建将 JitPack 限定到 `com.github.AfyerDev.AfyBroker`，将 Minecraft 仓库限定到 `com.mojang`。新增专用依赖时在根构建调整仓库的 `content` 过滤范围。
- 构建耗时异常时用 `--info` 区分仓库解析、依赖下载和编译。检查对应仓库的连通性，再对照 `--profile` 报告中的任务耗时。

---

## 8. 测试

### 8.1 单测与持续集成

使用 JUnit Jupiter 和 JUnit Platform。按影响范围选择以下命令。

```bash
./gradlew :common-platform-api:test --tests taboolib.common.platform.function.OwnedExecutionTest
./gradlew test
./gradlew check
```

`test` 运行所有项目的常规测试，包含 Provider 成品校验和构建摘要回归测试。`check` 还会核对 `common` 生成的 POM 中的分组、构件名和版本，并通过 `:module:incision:verifyNative` 在独立 JVM 中校验六种目标平台的原生文件，在当前支持的平台上真实加载 JVMTI。Incision 的性能用例默认排除，需要测量时可单独运行 `./gradlew :module:incision:test -PincisionPerf`。

测试直接断言内存中的结果、状态或交互。禁止扫描磁盘上的源码、Markdown、YAML 或构建脚本匹配文本，禁止挂全局日志处理器断言日志内容或替换标准输出、错误流捕获控制台。

[测试工作流](https://github.com/wcpe/taboolib/blob/main/.github/workflows/test.yml)在面向 `main` 的 PR、主线推送和手动测试时统一执行完整构建。

```bash
./gradlew build \
  --no-daemon --parallel --max-workers=6 --profile --console=plain --full-stacktrace --warn
```

- `build` 运行 `check` 并组装各模块产物，包括重定位包和通用 Provider。各模块单测报告位于 `build/reports/tests/test/`，根工程的耗时报告位于 `build/reports/profile/`。CI 将报告打包为 `test-reports`。
- NMS 依赖由 Gradle 按需解析。GitHub Actions 使用 `gradle/actions/setup-gradle` 复用依赖与构建缓存。主分支和同仓库 PR 默认可写，外部 PR 与发布工作流只读。
- 默认显示警告和失败详情，保留构建及失败用例的完整异常栈。手动运行时勾选 `verbose`，或在重新运行时启用 GitHub 的调试日志（`runner.debug == '1'`），会将 `--warn` 换成 `--info --warning-mode=all`，显示任务、测试标准流和弃用明细。避免使用可能输出敏感信息的 Gradle `--debug`。
- 运行结束后，JDK 直接执行 `.github/scripts/CiSummary.java`，显示构建耗时和报告上传状态。Provider 成品校验状态取自 `ProviderArtifactTest` 的 JUnit XML，未生成报告时标明“无报告”。用例统计包含从缓存恢复的结果。构建中断时只统计已有报告，摘要不复制测试正文、路径或异常消息。
- 手动运行测试时勾选 `prime_cache` 会跳过缓存恢复并在成功后预热当前分支。取消勾选后重跑同一提交，可对照冷、热缓存的下载与任务耗时。

#### 二进制兼容检查

JDK 21 下运行 `./gradlew checkBinaryApi`。根项目的 `check`、`build` 以及使用全量构建的拉取请求和发布工作流都会执行该检查。差异写入 `build/reports/binary-api.md` 和工作流摘要。基线缺失、摘要不符或未确认的破坏性变化会中止构建。

##### 基线和发布范围

从当前提交的第一父提交向前找可达的最高稳定版本标签，格式为 `vX.Y.Z`。不选择当前提交上的标签、预发布和快照。需要完整历史和标签。当前基线是 [v6.5.1](https://github.com/wcpe/taboolib/releases/tag/v6.5.1)，共 64 个 Maven 主构件。检查仅从正式 Maven 仓库解析指定坐标的 JAR，按版本清单逐个核对 SHA-256，不使用开发者的 Maven 本地仓库。

首次离线使用前，准备好正式版 JAR 的 Maven 目录布局，执行 `./gradlew build --offline -PapiBaselineRepo=准备好的目录`。离线覆盖只改变读取位置，摘要校验仍然有效。保留普通 Gradle 依赖缓存。

候选取每个 `maven` 发布对象实际提交的无分类器 JAR，包括重定位后的模块和通用 Provider。还按平台单独展开 Provider 的嵌套 JAR，同名类不能相互替代。源码包、POM 和编译中间目录不作为链接目标。

- 稳定范围为 `taboolib/` 和旧共享入口 `top/wcpe/shared/taboolib/` 下 JVM 可见的公开、受保护类型及成员。检查使用最终字节码的名称和描述符，保留公开桥接方法及默认参数入口。
- 名称中含 `/experimental/` 的包单列差异，不阻断。`/internal/`、不可见类型、匿名实现及合成类型不属于稳定契约。Kotlin 的 `internal` 在字节码中若公开且位于稳定包，也按公开成员处理。
- 排除第三方命名空间和 Provider 重定位的 `taboolib/library/`、`taboolib/kotlin/`、`taboolib/kotlinx/`。这些类型不会单独生成稳定接口清单，但会参与父链解析。公开方法描述符引用这些类型时仍比较引用本身。

##### 如何判断旧插件能否直接使用

按每个公开入口计算实际继承的成员。即使父类型不可公开访问或已重定位，移除仍通过公开入口暴露的方法、增加上层接口带来的抽象实现要求也会被检查。间接丢失公开标记接口也会阻断。普通模块优先使用自身声明，再查找本次发布中无歧义的父类型及 JDK 类型。Provider 只查自身主包、当前平台补充包和 JDK，不能借用其他平台或独立模块的同名类型。不能解析的新增父类型需要评审，不把构造方法和接口静态方法当作继承成员。

删除模块、类型、字段或方法，修改参数、返回值、静态性、可见性、父类型或新增抽象方法等会产生差异。兼容的新增具体方法和仅修改方法体不阻断。移至父类或替换直接父接口等情况采用保守报告，需人工确认。该检查不证明泛型源码、反射、已内联常量和业务行为兼容。

任务只用旧版 `common` 编译一个 Java 8 消费者，在独立类加载器中只放入该消费者和候选 Provider，验证返回值、未处理语义及实际类来源。共享入口原有的版本策略保持不变。未引用破坏项的调用方通常可保留原 JAR，具体插件仍应实服回归。

取消自动统计的改动已合入 `main`，尚未正式发布。6.5.1 的 Bukkit 引导仍会初始化统计，迁移方式见[统计说明](minecraft-tools.md#metricsbstats-自定义图表)。直接引用 `BukkitMetrics` 或其图表类的插件需移除相关调用，或显式安装 `minecraft-metrics`，改用 `taboolib.module.metrics.Metrics` 和相应图表类，再重新编译。无统计需求的插件无需添加依赖。

##### 更新流程

1. 正式发布并回读后，根据该次发布的全部 Maven 主构件建立 `.github/api/版本号.sha256`。首行填写独立核对的模块总数，后续每行填写小写 SHA-256、两个空格、构件名。对照正式 Maven 仓库校验文件，并确认 Provider 与 GitHub Release 附件摘要一致。不要从待发布的工作树生成旧基线。
2. 在下一次变更中提交这份清单，运行检查。清单缺失时构建会明确失败。升级基线后旧版本的例外不再生效。
3. 必须保留的破坏性改动须逐项评审。`.github/api/exceptions.tsv` 每行用制表符分隔基线版本、报告中的完整差异键、影响范围和迁移方法。模块与 Provider 分开记录，不支持通配符。当前版本未命中的旧例外也会阻断，需复核后移除。

### 8.2 真实服务端端到端测试

[实机测试工程](https://github.com/wcpe/taboolib/blob/main/e2e/README.md)使用 mc-testkit 0.28.0 和原生 mcbot v0.35.0。日常构建不启动服务端。手动运行「实机测试」可以选择快速验证、Paper 无人服矩阵、Paper 全部、Folia 或全部场景。定时运行选择全部。性能测试通过单独的「Incision 性能测试」手动执行。

```bash
export MC_TESTKIT_E2E_SERVER_TEMPLATE_DIR="$PWD/e2e/templates/paper"
export MAVEN_REPO_LOCAL="$PWD/.tmp/e2e-maven"
export TABOOLIB_CACHE_ROOT="$PWD/.tmp/e2e-cache"
./gradlew publishToMavenLocal -PdevLocal -Dmaven.repo.local="$MAVEN_REPO_LOCAL"
./gradlew :e2e:harness:e2eFull1211WithBot -Dmaven.repo.local="$MAVEN_REPO_LOCAL" --no-parallel
```

实机探针由测试插件持有，不进入正式模块及共享提供者。仅直连协议 763、767 使用机器人。每个场景读取 mc-testkit 写入的独立结果，不从控制台推断结论。详细命令、版本范围与本地缓存设置见实机工程说明。

共享模式使用独立工程 `e2e/shared-provider`，在仓库根目录运行 `./gradlew -p e2e/shared-provider jar` 构建五个测试插件。按[共享提供者说明](https://github.com/wcpe/taboolib/blob/main/e2e/shared-provider/README.md)运行 `sharedProviderE2e`，分别验证冷启动和缓存重启。Paper 和 Folia 使用 mc-testkit 的 mcbot 客户端验证双向 Kether、NMS、菜单交互和在线停用。BungeeCord、Velocity 和 AfyBroker 使用同一对代理测试插件。驱动按插件回执和实际交互结果判定，控制台日志用于排障。

### 8.3 文档站

[文档站](https://taboolib.wcpe.top/) 使用 Docusaurus 3.10.2。浏览器测试配置见[站点维护说明](../website/README.md)，Node.js 和 pnpm 版本见 [website/package.json](https://github.com/wcpe/taboolib/blob/main/website/package.json)。在仓库根目录安装锁定依赖并验证生产构建。

```bash
pnpm --dir website install --frozen-lockfile
pnpm --dir website typecheck
pnpm --dir website build
pnpm --dir website test
```

[Docs Sync](https://github.com/wcpe/taboolib/blob/main/.github/workflows/docs-sync.yml) 在面向 `main` 的 PR 中检查类型、构建文档并用浏览器验证中文搜索。PR 验证通过后保存静态产物。Markdown、站点或该工作流的变更推送到 `main` 后自动部署。维护者也可在 `main` 上[手动发布 PR 产物或恢复主分支](../website/README.md)。Markdown 文档之间可使用相对链接。链接源码、构建配置或工作流时使用 GitHub 完整地址，避免文档站将文件路径当成页面路由。

---

## 9. 修改代码时的检查清单

- [ ] 跨平台代码是否只依赖 `common-platform-api` 提供的平台抽象？
- [ ] 需要引导初始化的模块是否声明了 `META-INF/taboolib/extra.properties`？
- [ ] 改动 Provider 时是否同步了内嵌模块、模块登记和初始化清单？
- [ ] 世界与实体操作是否验证了线程归属和实体退役路径，并保持非 Folia 行为不变？
- [ ] 是否保留协程预热并核对重定位包名、消费者与提供者的版本？
- [ ] 共享部署中不同插件的资源、服务和回调是否仍然隔离？
- [ ] 测试是否直接断言行为与状态？注释是否使用简体中文？

---

## 10. 相关文档

- [开发第一个插件](getting-started.md)
- [部署和升级共享 Provider](provider.md)
- [贡献指南](../CONTRIBUTING.md)与[文档站维护说明](../website/README.md)
- [TabooLib 中文文档站](https://taboolib.wcpe.top/)
- [框架版本与提供者下载](https://github.com/wcpe/taboolib/releases)
- [WCPE 公共 Maven 仓库](https://repo.wcpe.top/repository/maven-public/)
- [TabooProject 上游文档](https://docs.tabooproject.org/)
