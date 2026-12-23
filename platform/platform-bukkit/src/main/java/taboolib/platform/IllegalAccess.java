package taboolib.platform;

import org.bukkit.Bukkit;
import org.bukkit.plugin.PluginDescriptionFile;
import taboolib.common.PrimitiveIO;
import taboolib.common.TabooLib;

import java.lang.reflect.Field;
import java.util.Set;

public class IllegalAccess {

    /**
     * 与 {@link taboolib.common.ClassAppender} 相同的方式获取 Unsafe。
     * <p>
     * 用于直接读写 PluginClassLoader 的私有字段（description / seenIllegalAccess），
     * 替代原来对 {@code reflex.UnsafeAccess} 的依赖——后者是叶子库类，跨插件共享后
     * 被重定位到统一命名空间，静态引用会找不到。
     */
    private static sun.misc.Unsafe unsafe() throws Exception {
        Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (sun.misc.Unsafe) field.get(null);
    }

    /**
     * 移除 Spigot 的访问警告：
     * Loaded class {0} from {1} which is not a depend, softdepend or loadbefore of this plugin
     * <p>
     * 由于 Kotlin 可能来自共享库，这个警告十分二逼
     */
    @SuppressWarnings({"DataFlowIssue", "unchecked"})
    public static void inject() {
        PrimitiveIO.debug("已屏蔽 IllegalAccess 警告，用时 {0} 毫秒。", TabooLib.execution(() -> {
            try {
                sun.misc.Unsafe unsafe = unsafe();
                ClassLoader classLoader = BukkitPlugin.class.getClassLoader();
                // 获取插件描述文件
                Field descriptionField = classLoader.getClass().getDeclaredField("description");
                PluginDescriptionFile description = get(unsafe, classLoader, descriptionField);
                // 获取 seenIllegalAccess 容器
                Field seenIllegalAccessField = classLoader.getClass().getDeclaredField("seenIllegalAccess");
                Set<String> accessSelf = get(unsafe, classLoader, seenIllegalAccessField);
                // 获取其他插件
                for (org.bukkit.plugin.Plugin plugin : Bukkit.getPluginManager().getPlugins()) {
                    if (plugin.getClass().getName().endsWith("platform.BukkitPlugin")) {
                        // 伪造双方的警告记录
                        Set<String> accessOther = get(unsafe, plugin.getClass().getClassLoader(), seenIllegalAccessField);
                        accessOther.add(description.getName());
                        accessSelf.add(plugin.getName());
                    }
                }
            } catch (Throwable ignored) {
            }
        }));
    }

    /**
     * 用 Unsafe 直接读取对象字段（无需 setAccessible，与 reflex.UnsafeAccess 行为一致）。
     */
    @SuppressWarnings("unchecked")
    private static <T> T get(sun.misc.Unsafe unsafe, Object target, Field field) {
        return (T) unsafe.getObject(target, unsafe.objectFieldOffset(field));
    }
}
