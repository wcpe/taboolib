package taboolib.common;

import taboolib.common.classloader.IsolatedClassLoader;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** 为自带旧 ASM 的 Velocity 准备引导依赖，防止宿主的核心库与框架的新版扩展混用。 */
final class LegacyAsmBootstrap {

    private LegacyAsmBootstrap() {
    }

    static boolean required(ClassLoader loader) {
        try {
            Class.forName(PrimitiveLoader.ASM_GROUP + ".Opcodes", false, loader).getField("ASM9");
        } catch (ClassNotFoundException ignored) {
            // 宿主没有提供 ASM，直接使用框架下载的版本。
        } catch (NoSuchFieldException ignored) {
            return true;
        }
        return false;
    }

    static void install(List<String[]> dependencies) {
        try {
            // 隔离加载器优先读取引导期下载的 ASM。跨加载器只传 JDK 类型。
            Class<?> type = Class.forName(PrimitiveLoader.JR_GROUP + ".JarRelocator", true, IsolatedClassLoader.INSTANCE);
            Constructor<?> constructor = type.getConstructor(File.class, File.class, Map.class);
            Method run = type.getMethod("run");
            String from = PrimitiveLoader.ASM_GROUP + ".";
            String to = PrimitiveLoader.ASM_GROUP + "9.";
            Map<String, String> rules = Collections.singletonMap(from, to);
            for (String[] dependency : dependencies) {
                File source = PrimitiveLoader.locateLibraryJar(dependency[0], dependency[1], dependency[2]);
                if (source == null) {
                    throw new IllegalStateException("缺少引导依赖：" + dependency[1]);
                }
                // 保留原始重定位器的包名，供引导器和环境模块使用。它只引用框架私有的 ASM。
                List<String[]> mapping = Collections.singletonList(new String[]{from, to});
                File target = RuntimeCache.relocate(dependency[1] + "-bootstrap-",
                        () -> PrimitiveLoader.relocateCacheHash(source, mapping), false, output -> {
                    try {
                        run.invoke(constructor.newInstance(source, output, rules));
                    } catch (ReflectiveOperationException ex) {
                        throw new IOException("旧版 Velocity 引导依赖重定位失败", ex);
                    }
                });
                ClassAppender.addPath(target.toPath(), false, true);
            }
        } catch (Throwable ex) {
            throw new IllegalStateException("无法为旧版 Velocity 准备独立的 ASM 运行库", ex);
        }
    }
}
