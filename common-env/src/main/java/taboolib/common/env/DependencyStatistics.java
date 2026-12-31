package taboolib.common.env;

import taboolib.common.CacheStatistics;

import java.io.File;

/** 旧快照的按需加载插件可能用内嵌的旧引导器加载新版环境模块。 */
public final class DependencyStatistics {

    private static final boolean AVAILABLE = available();

    private DependencyStatistics() {
    }

    private static boolean available() {
        try {
            // 使用类引用，让打包时的重定位同时作用于探测和实际调用。
            CacheStatistics.class.getName();
            return true;
        } catch (NoClassDefFoundError ignored) {
            return false;
        }
    }

    public static void used(File source) {
        if (AVAILABLE) CacheStatistics.used(source);
    }

    public static void remote(String repository, String relativePath) {
        if (AVAILABLE) CacheStatistics.remote(repository, relativePath);
    }
}
