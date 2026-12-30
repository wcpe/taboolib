package taboolib.platform;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import taboolib.common.LifeCycle;
import taboolib.common.PrimitiveIO;
import taboolib.common.PrimitiveSettings;
import taboolib.common.TabooLib;
import taboolib.common.TabooLibContext;
import taboolib.common.classloader.IsolatedClassLoader;
import taboolib.common.platform.Platform;
import taboolib.common.platform.PlatformSide;
import taboolib.common.platform.Plugin;
import taboolib.common.platform.PluginLifecycle;

import java.io.File;
import java.net.URLClassLoader;
import java.nio.file.Path;

import static taboolib.common.PrimitiveIO.t;

/**
 * TabooLib
 * taboolib.platform.BungeePlugin
 *
 * @author sky
 * @since 2021/6/26 8:22 下午
 */
@SuppressWarnings({"DuplicatedCode", "CallToPrintStackTrace"})
@PlatformSide(Platform.VELOCITY)
@com.velocitypowered.api.plugin.Plugin(
        id = "@plugin_id@",
        name = "@plugin_name@",
        version = "@plugin_version@"
)
public class VelocityPlugin {

    @Nullable
    private static Plugin pluginInstance;
    private static VelocityPlugin instance;

    static {
        PrimitiveIO.debug("Velocity 插件进程级引导完成，用时 {0} 毫秒。", TabooLib.execution(() -> {
            try {
                // 初始化 IsolatedClassLoader
                IsolatedClassLoader.init(VelocityPlugin.class);
            } catch (Throwable ex) {
                if (PrimitiveSettings.IS_DISABLE_WHEN_PRIMITIVE_LOADER_ERROR) {
                    TabooLib.setStopped(true);
                    PrimitiveIO.error(
                            t(
                                    "无法初始化原始加载器，为避免数据丢失，服务器将会被强制关闭！",
                                    "Failed to initialize primitive loader. To avoid data loss, the server will be forced to shut down!"
                            )
                    );
                    ex.printStackTrace();
                    try {
                        Thread.sleep(3000);
                    } catch (Throwable ignored) {
                    }
                    Runtime.getRuntime().halt(-1);
                } else {
                    TabooLib.setStopped(true);
                    PrimitiveIO.error(
                            t(
                                    "无法初始化原始加载器，插件 \"{0}\" 将被禁用！",
                                    "Failed to initialize primitive loader, the plugin \"{0}\" will be disabled!"
                            ),
                            PrimitiveIO.getRunningFileName()
                    );
                    throw ex;
                }
            }
        }));
    }

    private final ProxyServer server;
    private final Logger logger;
    private final Path configDirectory;

    /**
     * 本插件实例认领的上下文（共享框架模式下每个插件各一份）。
     */
    private TabooLibContext pluginContext;

    @Inject
    public VelocityPlugin(final ProxyServer server, final Logger logger, @DataDirectory final Path configDirectory) {
        this.logger = logger;
        this.server = server;
        this.configDirectory = configDirectory;
        // 自定义入口可以只提供描述符。Velocity 注入的数据目录名就是插件标识。
        // sourceFile 用插件 jar 的位置推导：先尝试类加载器 URL，再回落 ProtectionDomain。
        com.velocitypowered.api.plugin.Plugin annotation = getClass().getAnnotation(com.velocitypowered.api.plugin.Plugin.class);
        File sourceFile = null;
        ClassLoader classLoader = getClass().getClassLoader();
        if (classLoader instanceof URLClassLoader) {
            java.net.URL[] urls = ((URLClassLoader) classLoader).getURLs();
            if (urls.length > 0) {
                try {
                    sourceFile = new File(urls[0].toURI());
                } catch (Throwable ignored) {
                }
            }
        }
        if (sourceFile == null) {
            try {
                sourceFile = new File(getClass().getProtectionDomain().getCodeSource().getLocation().toURI());
            } catch (Throwable ignored) {
            }
        }
        String pluginName = annotation != null && !annotation.id().isEmpty()
                ? annotation.id()
                : configDirectory.getFileName().toString();
        // 消费者先补齐自身模块，再认领独立上下文。静态兜底只保存框架入口。
        taboolib.common.SharedFrameworkCheck.runSharedFrameworkSupport(VelocityPlugin.class, getClass(), sourceFile);
        pluginContext = TabooLibContext.claim(pluginName, sourceFile, this);
        if (!pluginContext.isSharedConsumer()) {
            instance = this;
        }
        pluginContext.setPluginClassLoader(classLoader);
        TabooLibContext prev = TabooLibContext.bind(pluginContext);
        try {
            // CONST 点火：共享模式下 static 块只执行一次，每插件的 CONST 必须在这里进行。
            // 单插件场景下顺序与旧版一致（原 clinit CONST 同样早于构造函数 INIT，且中间无业务代码）。
            TabooLib.lifeCycle(LifeCycle.CONST);
            if (!pluginContext.isSharedConsumer()) {
                pluginInstance = Plugin.getInstance();
            }
            // 生命周期任务
            TabooLib.lifeCycle(LifeCycle.INIT);
        } finally {
            TabooLibContext.unbind(prev);
        }
    }

    /**
     * 在本插件上下文内执行（绑定/恢复线程上下文）。
     */
    private void withContext(Runnable task) {
        TabooLibContext ctx = pluginContext;
        if (ctx == null) {
            task.run();
            return;
        }
        TabooLibContext prev = TabooLibContext.bind(ctx);
        try {
            task.run();
        } finally {
            TabooLibContext.unbind(prev);
        }
    }

    @Subscribe
    public void e(ProxyInitializeEvent e) {
        withContext(() -> {
            Plugin plugin = pluginContext != null ? pluginContext.plugin : pluginInstance;
            // 生命周期任务
            TabooLib.lifeCycle(LifeCycle.LOAD);
            // 调用 Plugin 实现的 onLoad() 方法（按本插件上下文取实例，不用静态字段）
            if (plugin != null && !TabooLib.isStopped()) {
                plugin.onLoad();
            }
            // 生命周期任务
            TabooLib.lifeCycle(LifeCycle.ENABLE);
            // 判断插件是否关闭
            if (!TabooLib.isStopped()) {
                // 调用 Plugin 实现的 onEnable() 方法
                if (plugin != null) {
                    plugin.onEnable();
                }
            }
            // 再次判断插件是否关闭
            // 因为插件可能在 onEnable() 下关闭
            if (!TabooLib.isStopped()) {
                // 创建调度器，执行 onActive() 方法
                server.getScheduler().buildTask(this, this::invokeActive).schedule();
            }
        });
    }

    @Subscribe
    public void e(ProxyShutdownEvent e) {
        withContext(() -> PluginLifecycle.disable(pluginContext != null ? pluginContext.plugin : pluginInstance));
    }

    @Nullable
    public static Plugin getPluginInstance() {
        TabooLibContext context = TabooLibContext.current();
        return context.isClaimed() ? context.plugin : pluginInstance;
    }

    /**
     * 当前上下文归属的 VelocityPlugin 实例。
     * 按上下文的 owner 解析，缺少绑定时回落框架入口，不持有已卸载的消费者。
     */
    @NotNull
    public static VelocityPlugin getInstance() {
        Object owner = TabooLibContext.current().getOwner();
        if (owner instanceof VelocityPlugin) {
            return (VelocityPlugin) owner;
        }
        return instance;
    }

    /**
     * 运行 onActive() 方法
     */
    private void invokeActive() {
        // 本方法在调度线程上执行，
        // 线程上没有构造函数留下的线程绑定，必须在入口重新绑定本插件上下文
        withContext(() -> {
            // 生命周期任务
            TabooLib.lifeCycle(LifeCycle.ACTIVE);
            // 调用 Plugin 实现的 onActive() 方法
            Plugin plugin = pluginContext != null ? pluginContext.plugin : pluginInstance;
            if (plugin != null) {
                plugin.onActive();
            }
        });
    }

    public ProxyServer getServer() {
        return server;
    }

    public Logger getLogger() {
        return logger;
    }

    public Path getConfigDirectory() {
        return configDirectory;
    }
}
