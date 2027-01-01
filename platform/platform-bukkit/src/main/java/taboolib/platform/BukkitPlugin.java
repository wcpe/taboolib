package taboolib.platform;

import org.bukkit.Bukkit;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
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

import static taboolib.common.PrimitiveIO.t;

/**
 * TabooLib
 * taboolib.platform.BukkitPlugin
 *
 * @author sky
 * @since 2021/6/26 8:22 下午
 */
@SuppressWarnings({"DuplicatedCode", "CallToPrintStackTrace"})
@PlatformSide(Platform.BUKKIT)
public class BukkitPlugin extends JavaPlugin {

    @Nullable
    private static Plugin pluginInstance;
    private static BukkitPlugin instance;

    static {
        PrimitiveIO.debug("Bukkit 插件进程级引导完成，用时 {0} 毫秒。", TabooLib.execution(() -> {
            try {
                // 初始化 IsolatedClassLoader
                IsolatedClassLoader.init(BukkitPlugin.class);
                // 排除两个接口
                IsolatedClassLoader.INSTANCE.addExcludedClass("taboolib.platform.BukkitWorldGenerator");
                IsolatedClassLoader.INSTANCE.addExcludedClass("taboolib.platform.BukkitBiomeProvider");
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

    /**
     * 本插件实例认领的上下文（共享框架模式下每个插件各一份）。
     */
    private TabooLibContext pluginContext;

    public BukkitPlugin() {
        // 构造函数里平台描述对象（getName/getFile）尚未初始化，
        // 用插件 jar 的位置推导 sourceFile、以文件名（去后缀）作为临时上下文名
        File sourceFile = null;
        try {
            sourceFile = new File(getClass().getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (Throwable ignored) {
        }
        String tempName = sourceFile != null ? sourceFile.getName().replaceFirst("\\.[^.]+$", "") : getClass().getSimpleName();
        // 消费者先补齐自身模块，再认领独立上下文。静态兜底只保存框架入口。
        taboolib.common.SharedFrameworkCheck.runSharedFrameworkSupport(BukkitPlugin.class, getClass(), sourceFile);
        pluginContext = TabooLibContext.claim(tempName, sourceFile, this);
        if (!pluginContext.isSharedConsumer()) {
            instance = this;
        }
        pluginContext.setPluginClassLoader(getClass().getClassLoader());
        TabooLibContext prev = TabooLibContext.bind(pluginContext);
        try {
            // CONST 点火：共享模式下 static 块只执行一次，每插件的 CONST 必须在这里进行。
            // 单插件场景下顺序与旧版一致（原 clinit CONST 同样早于构造函数 INIT，且中间无业务代码）。
            TabooLib.lifeCycle(LifeCycle.CONST);
            if (!pluginContext.isSharedConsumer()) {
                pluginInstance = Plugin.getInstance();
            }
            // 修改访问提示（似乎有用）
            IllegalAccess.inject();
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

    @Override
    public void onLoad() {
        if (pluginContext != null && pluginContext.isSharedConsumer()) {
            pluginContext.recordConsumer(getName());
        }
        withContext(() -> {
            // 生命周期任务
            TabooLib.lifeCycle(LifeCycle.LOAD);
            // 调用 Plugin 实现的 onLoad() 方法（按本插件上下文取实例，不用静态字段）
            Plugin plugin = pluginContext != null ? pluginContext.plugin : pluginInstance;
            if (plugin != null && !TabooLib.isStopped()) {
                plugin.onLoad();
            }
        });
    }

    @Override
    public void onEnable() {
        withContext(() -> {
            Plugin plugin = pluginContext != null ? pluginContext.plugin : pluginInstance;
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
                if (Folia.isFolia) {
                    // ACTIVE 生命周期回调可能注册调度任务、初始化平台状态，
                    // 语义对应普通 Bukkit 的主线程下一 tick，Folia 下归属全局区域线程。
                    // 不能用异步调度线程：它没有全局状态所有权，插件在 onActive 里
                    // 读取在线名单、注册监听器或触碰世界状态都会违反线程模型。
                    FoliaExecutor.GLOBAL_REGION_SCHEDULER.run(this, task -> invokeActive());
                } else {
                    Bukkit.getScheduler().runTask(this, this::invokeActive);
                }
            }
        });
    }

    @Override
    public void onDisable() {
        withContext(() -> PluginLifecycle.disable(pluginContext != null ? pluginContext.plugin : pluginInstance));
    }

    @Override
    public ChunkGenerator getDefaultWorldGenerator(@NotNull String worldName, @Nullable String id) {
        Plugin plugin = pluginContext != null ? pluginContext.plugin : pluginInstance;
        if (plugin instanceof BukkitWorldGenerator) {
            return ((BukkitWorldGenerator) plugin).getDefaultWorldGenerator(worldName, id);
        }
        return null;
    }

    @Nullable
    @Override
    public BiomeProvider getDefaultBiomeProvider(@NotNull String worldName, @Nullable String id) {
        Plugin plugin = pluginContext != null ? pluginContext.plugin : pluginInstance;
        if (plugin instanceof BukkitBiomeProvider) {
            return ((BukkitBiomeProvider) plugin).getDefaultBiomeProvider(worldName, id);
        }
        return null;
    }

    @NotNull
    @Override
    public File getFile() {
        return super.getFile();
    }

    @Nullable
    public static Plugin getPluginInstance() {
        TabooLibContext context = TabooLibContext.current();
        return context.isClaimed() ? context.plugin : pluginInstance;
    }

    /**
     * 当前上下文归属的 BukkitPlugin 实例。
     * 按上下文的 owner 解析，缺少绑定时回落框架入口，不持有已卸载的消费者。
     */
    @NotNull
    public static BukkitPlugin getInstance() {
        Object owner = TabooLibContext.current().getOwner();
        if (owner instanceof BukkitPlugin) {
            return (BukkitPlugin) owner;
        }
        return instance;
    }

    /**
     * 运行 onActive() 方法
     */
    private void invokeActive() {
        // 本方法在调度线程上执行（Bukkit 主线程或 Folia 全局区域线程），
        // 线程上没有构造函数留下的事实绑定，必须在入口重新绑定本插件上下文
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
}
