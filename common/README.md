# 框架引导与插件生命周期

`common` 提供类加载、基础依赖引导与生命周期管理。以下以 Bukkit 为例，说明框架怎样从插件入口加载模块，以及共享同一个 Provider 的插件怎样分别初始化。

## 插件入口

业务插件实现 `taboolib.common.platform.Plugin`，在需要的生命周期回调里编写业务逻辑。平台入口已经负责引导，业务插件无需再创建隔离类加载器或手动推进生命周期。

```kotlin
import taboolib.common.platform.Plugin
import taboolib.common.platform.function.info

object ExamplePlugin : Plugin() {
    override fun onEnable() {
        info("插件已启用")
    }

    override fun onActive() {
        info("插件已进入活动阶段")
    }
}
```

## 初始化类加载器

[BukkitPlugin](https://github.com/wcpe/taboolib/blob/main/platform/platform-bukkit/src/main/java/taboolib/platform/BukkitPlugin.java) 继承 `JavaPlugin`，在静态初始化块中调用以下方法。

```java
IsolatedClassLoader.init(BukkitPlugin.class);
```

[IsolatedClassLoader](https://github.com/wcpe/taboolib/blob/main/common/src/main/java/taboolib/common/classloader/IsolatedClassLoader.java) 根据插件是否内嵌框架模块选择加载路径。

- 常规模式下，隔离类加载器持有插件 JAR 的地址，优先查找自己的类，排除项交给父加载器。
- 检测到 `META-INF/taboolib/bundled.properties` 时，隔离类加载器以空地址列表启动，由插件类加载器提供已内嵌的类，避免重复定义同一个类。

随后，加载器向 `SharedLibrarySpace` 登记实例，并通过反射调用 `PrimitiveLoader.init()`。共享模式下，多个插件可以使用同一份平台入口类。类的静态初始化只执行一次，每个插件的生命周期在各自的构造阶段启动。

## 加载基础依赖和模块

[PrimitiveLoader](https://github.com/wcpe/taboolib/blob/main/common/src/main/java/taboolib/common/PrimitiveLoader.java) 先加载 ASM 和 `jar-relocator`，再按重定位规则加载供正式运行使用的版本。接着处理 `reflex` 与 `analyser` 的共享或独立加载，最后进入 `loadAll()`。两次加载基础依赖可以复用本地缓存。

按需加载模块时，框架依次完成以下步骤。

1. 加载 `common-env`，执行 `RuntimeEnv.init()`，检查 Kotlin 环境是否就绪。
2. 加载 `common-util`，初始化类访问器与项目扫描器，注册类路径追加回调。
3. 加载 `common-legacy-api` 和 `common-platform-api`。
4. 按 `INSTALL_MODULES` 的声明顺序加载选用的模块。

每个需要执行初始化逻辑的模块在 `META-INF/taboolib/extra.properties` 中声明入口。`main` 使用相对于框架包名的类名，可以用逗号分隔多个类。`main-method` 指定这些类的无参静态方法。

`common-env` 的入口如下。

```properties
main=common.env.RuntimeEnv
main-method=init
```

`common-util` 的两个入口按声明顺序调用。

```properties
main=common.inject.ClassVisitorHandler,common.io.ProjectScannerKt
main-method=init
```

自打包模式下，`loadAll()` 按 `bundled.properties` 中的 `入口类=方法名` 顺序调用内嵌模块，再检查 Kotlin 环境。此路径跳过框架模块的常规下载流程，基础依赖和第三方库仍可能需要联网获取。

## 每个插件的生命周期

共享模式下，`BukkitPlugin` 的构造函数先检查消费者与 Provider 的版本兼容性，并按消费者的模块声明补齐缺失模块。随后为当前插件认领并绑定 `TabooLibContext`。构造函数和平台回调退出时都会恢复先前的上下文。

| 时机 | 框架和业务插件的调用顺序 |
| --- | --- |
| 构造插件实例 | 进入 `CONST`，获取当前插件的 `Plugin` 实例，再进入 `INIT` |
| Bukkit 加载插件 | 进入 `LOAD`，调用业务插件的 `onLoad()` |
| Bukkit 启用插件 | 进入 `ENABLE`，调用 `onEnable()`，确认插件仍在运行后安排下一次调度 |
| 调度回调 | 重新绑定当前插件的上下文，进入 `ACTIVE`，调用 `onActive()` |
| Bukkit 禁用插件 | 调用业务插件的 `onDisable()`，进入 `DISABLE`，清理反射缓存 |

普通 Bukkit 使用主线程调度 `ACTIVE`，Folia 使用全局区域调度器。关闭时，[PluginLifecycle](https://github.com/wcpe/taboolib/blob/main/common/src/main/java/taboolib/common/platform/PluginLifecycle.java) 会在业务卸载回调抛出异常后继续尝试执行框架清理。模块分层和共享模式的更多细节见[架构文档](../docs/ARCHITECTURE.md)。
