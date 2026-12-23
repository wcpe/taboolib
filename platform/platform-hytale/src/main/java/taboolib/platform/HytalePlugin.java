package taboolib.platform;

import com.hypixel.hytale.common.plugin.PluginManifest;
import com.hypixel.hytale.server.core.HytaleServer;
import com.hypixel.hytale.server.core.plugin.JavaPlugin;
import com.hypixel.hytale.server.core.plugin.JavaPluginInit;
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
import java.util.concurrent.TimeUnit;

import static taboolib.common.PrimitiveIO.t;

/**
 * TabooLib
 * taboolib.platform.HytalePlugin
 */
@SuppressWarnings({"Convert2Lambda", "DuplicatedCode", "CallToPrintStackTrace"})
@PlatformSide(Platform.HYTALE)
public class HytalePlugin extends JavaPlugin {

    @Nullable
    private static Plugin pluginInstance;
    private static HytalePlugin instance;

    static {
        PrimitiveIO.debug("Hytale 插件进程级引导完成，用时 {0} 毫秒。", TabooLib.execution(() -> {
            try {
                // 初始化 IsolatedClassLoader
                IsolatedClassLoader.init(HytalePlugin.class);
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

    public HytalePlugin(@NotNull JavaPluginInit init) {
        super(init);
        // Hytale 构造函数参数 JavaPluginInit 直接携带插件 jar 路径与清单：
        // sourceFile 取 init.getFile()，名字优先取清单中的插件名，取不到则用 jar 文件名（去后缀）。
        File sourceFile = init.getFile() != null ? init.getFile().toFile() : null;
        String pluginName = null;
        try {
            PluginManifest manifest = init.getPluginManifest();
            if (manifest != null && manifest.getName() != null && !manifest.getName().isEmpty()) {
                pluginName = manifest.getName();
            }
        } catch (Throwable ignored) {
        }
        if (pluginName == null) {
            pluginName = sourceFile != null ? sourceFile.getName().replaceFirst("\\.[^.]+$", "") : getClass().getSimpleName();
        }
        // 共享框架支撑：瘦消费者（框架类来自提供者）先做版本兼容校验（strict 失配直接拒载），
        // 再按自己 jar 的模块声明补齐缺失模块；自我托管的插件此调用为空操作。
        taboolib.common.SharedFrameworkCheck.runSharedFrameworkSupport(HytalePlugin.class, getClass(), sourceFile);
        // instance 赋值必须在校验之后：strict 拒载时构造函数抛出异常，
        // 若先赋值则 static instance 会长留一个加载失败的垃圾实例。
        instance = this;
        pluginContext = TabooLibContext.claim(pluginName, sourceFile, this);
        pluginContext.setPluginClassLoader(getClass().getClassLoader());
        TabooLibContext prev = TabooLibContext.bind(pluginContext);
        try {
            // CONST 点火：共享模式下 static 块只执行一次，每插件的 CONST 必须在这里进行。
            // 单插件场景下顺序与旧版一致（原 clinit CONST 同样早于构造函数 INIT，且中间无业务代码）。
            TabooLib.lifeCycle(LifeCycle.CONST);
            // 检索 TabooLib Plugin 实现（此时读的是本插件上下文）
            pluginInstance = Plugin.getInstance();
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
    protected void setup() {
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
    protected void start() {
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
                HytaleServer.SCHEDULED_EXECUTOR.schedule(new Runnable() {
                    @Override
                    public void run() {
                        invokeActive();
                    }
                }, 0, TimeUnit.MILLISECONDS);
            }
        });
    }

    @Override
    protected void shutdown() {
        withContext(() -> PluginLifecycle.disable(pluginContext != null ? pluginContext.plugin : pluginInstance));
    }

    /**
     * 获取插件文件
     */
    @NotNull
    public File getPluginFile() {
        return getFile().toFile();
    }

    /**
     * 获取数据目录
     */
    @NotNull
    public File getPluginDataFolder() {
        return getDataDirectory().toFile();
    }

    @Nullable
    public static Plugin getPluginInstance() {
        // 优先按当前上下文取（共享框架模式下各插件各归各），否则回落最近实例（旧行为）
        Plugin plugin = TabooLibContext.current().plugin;
        return plugin != null ? plugin : pluginInstance;
    }

    /**
     * 当前上下文归属的 HytalePlugin 实例。
     * 共享框架模式下 static instance 只保留「最近创建的实例」，不能代表调用方插件，
     * 因此优先经上下文的 owner 解析；无法归因时回落最近实例（单插件场景与旧行为一致）。
     */
    @NotNull
    public static HytalePlugin getInstance() {
        Object owner = TabooLibContext.current().getOwner();
        if (owner instanceof HytalePlugin) {
            return (HytalePlugin) owner;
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
}
