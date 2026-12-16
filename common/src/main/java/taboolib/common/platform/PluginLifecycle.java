package taboolib.common.platform;

import org.jetbrains.annotations.Nullable;
import taboolib.common.LifeCycle;
import taboolib.common.PrimitiveIO;
import taboolib.common.TabooLib;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 插件关闭流程。
 */
public final class PluginLifecycle {

    private PluginLifecycle() {
    }

    /**
     * 执行用户卸载回调、框架关闭生命周期与反射缓存清理。
     */
    public static void disable(@Nullable Plugin plugin) {
        Throwable failure = null;
        try {
            if (plugin != null && !TabooLib.isStopped()) {
                plugin.onDisable();
            }
        } catch (Throwable ex) {
            failure = ex;
        }

        failure = runCleanup(failure, () -> TabooLib.lifeCycle(LifeCycle.DISABLE));
        failure = runCleanup(failure, PluginLifecycle::clearReflexCaches);

        if (failure != null) {
            rethrow(failure);
        }
    }

    /**
     * 清理反射缓存。
     *
     * Reflex 是 compileOnly 依赖，且共享空间下被重定位到版本键命名空间（如
     * {@code taboolib.library.reflex.v1_2_5_wcpe_1}），编译期无法直接引用，只能动态查找。
     * 此时即便直接引用也会有 {@link LinkageError}，因此这里就地忽略链接错误，避免一个可选的
     * 清理步骤中断整个关闭流程；真正的清理异常仍需向上抛出。
     */
    private static void clearReflexCaches() {
        try {
            Class<?> reflexClass = findReflexClass();
            if (reflexClass == null) {
                PrimitiveIO.debug("跳过反射缓存清理，未找到 Reflex 类");
                return;
            }
            Method method = reflexClass.getMethod("clearCaches");
            method.invoke(null);
        } catch (LinkageError | ReflectiveOperationException ex) {
            PrimitiveIO.debug("跳过反射缓存清理，当前类加载器中缺少 Reflex 或方法不存在：{0}", ex.toString());
        }
    }

    /**
     * 动态查找 Reflex 类。
     * <p>
     * 候选命名空间依次为：
     * <ol>
     *     <li>PrimitiveLoader 经系统属性登记的共享命名空间（版本键，含合并结果）；</li>
     *     <li>沿用旧行为的插件前缀命名空间（从当前类名推导，兼容共享关闭路径）；</li>
     *     <li>统一叶子库命名空间与原始包名（理论兜底）。</li>
     * </ol>
     * 用系统属性而不是静态字段传值：common 模块的类可能存在两份副本（IsolatedClassLoader
     * 与插件加载器各一份），静态字段互不可见，而系统属性在 JVM 内全局唯一。
     */
    @Nullable
    private static Class<?> findReflexClass() {
        ClassLoader loader = PluginLifecycle.class.getClassLoader();
        for (String className : candidateClassNames()) {
            try {
                return Class.forName(className, false, loader);
            } catch (ClassNotFoundException ignored) {
            }
        }
        return null;
    }

    private static List<String> candidateClassNames() {
        List<String> candidates = new ArrayList<>();
        // 当前插件前缀（top.wcpe.allincore.taboolib.common.platform.PluginLifecycle → top.wcpe.allincore.taboolib）
        String self = PluginLifecycle.class.getName();
        String suffix = ".common.platform.PluginLifecycle";
        String pluginPackage = self.endsWith(suffix) ? self.substring(0, self.length() - suffix.length()) : null;
        // 1. PrimitiveLoader 登记的共享命名空间（键与登记端一致：前缀 + 插件包名）
        if (pluginPackage != null) {
            Object registered = System.getProperties().get("taboolib.shared-space.reflex-ns." + pluginPackage);
            if (registered instanceof String) {
                candidates.add(registered + ".Reflex");
            }
        }
        // 2. 旧行为：插件前缀命名空间（共享关闭路径）
        if (pluginPackage != null) {
            candidates.add(pluginPackage + ".library.reflex.Reflex");
        }
        // 3. 理论兜底
        candidates.add("taboolib.library.reflex.Reflex");
        candidates.add("org.tabooproject.reflex.Reflex");
        return candidates;
    }

    private static Throwable mergeFailure(@Nullable Throwable primary, Throwable secondary) {
        if (primary == null) {
            return secondary;
        }
        if (primary != secondary) {
            primary.addSuppressed(secondary);
        }
        return primary;
    }

    private static void rethrow(Throwable failure) {
        if (failure instanceof RuntimeException) {
            throw (RuntimeException) failure;
        }
        if (failure instanceof Error) {
            throw (Error) failure;
        }
        throw new RuntimeException(failure);
    }

    private static Throwable runCleanup(@Nullable Throwable failure, Runnable cleanup) {
        try {
            cleanup.run();
        } catch (Throwable ex) {
            return mergeFailure(failure, ex);
        }
        return failure;
    }

    /**
     * 执行不含用户插件回调的关闭流程。
     */
    public static void disable() {
        disable(null);
    }
}
