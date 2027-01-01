package taboolib.common;

import java.util.Locale;

/** 依赖来源在引导时确定，与缓存目录和类加载隔离模式无关。 */
public enum DependencySource {

    DEFAULT, PRODUCTION, OFFLINE;

    public static final DependencySource CURRENT = select(
            System.getProperty("!taboolib.dependency.source".substring(1)), System.getenv("TABOOLIB_DEPENDENCY_SOURCE"));

    static DependencySource select(String property, String environment) {
        String value = property == null || property.trim().isEmpty() ? environment : property;
        if (value == null || value.trim().isEmpty()) return DEFAULT;
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            throw new IllegalArgumentException("依赖来源仅支持 default、production 或 offline");
        }
    }

    public static boolean offline() {
        return CURRENT == OFFLINE;
    }

    /** 不携带原始异常、仓库或本机路径，坐标只接受普通标识符。 */
    public static IllegalStateException missing(String coordinate) {
        String name = coordinate.matches("[a-zA-Z0-9_.+-]+(:[a-zA-Z0-9_.+-]+){1,5}") ? coordinate : "未知构件";
        return new IllegalStateException("离线依赖缺失、损坏或版本不固定：" + name
                + "。请固定版本，使用 production 和相同仓库、缓存模式预热后再切换到 offline。");
    }
}
