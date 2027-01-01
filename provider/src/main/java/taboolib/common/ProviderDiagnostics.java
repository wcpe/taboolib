package taboolib.common;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** 只将启动时已知的标识符和计数转换为文本，不访问插件实例或加载器。 */
public final class ProviderDiagnostics {

    private static final Pattern NAME = Pattern.compile("[a-zA-Z0-9_\u4e00-\u9fff][a-zA-Z0-9_.\u4e00-\u9fff-]{0,63}");
    private static final Pattern VERSION = Pattern.compile("[0-9]+(?:\\.[0-9]+){0,3}(?:[-+][a-zA-Z0-9.-]{1,48})?");
    private static final Pattern MODULE = Pattern.compile("[a-z][a-z0-9-]{0,63}");

    private ProviderDiagnostics() {
    }

    public static List<String> snapshot(boolean console, boolean authorizedPlayer, String platform, String version) {
        if (!console && !authorizedPlayer) return Collections.emptyList();
        List<String> lines = new ArrayList<>();
        lines.add("TabooLib 运行版本 " + version(PrimitiveSettings.TABOOLIB_VERSION)
                + "，平台 " + name(platform) + " " + version(version));
        lines.add(CacheStatistics.snapshot());
        Set<String> bundled = PrimitiveLoader.bundledSnapshot();
        Collections.addAll(bundled, PrimitiveSettings.RUNTIME_PROPERTIES.getProperty("bundled-core", "").split(","));
        lines.add("已内嵌模块 " + modules(bundled));
        lines.add("按需补全模块 " + modules(PrimitiveLoader.supplementedSnapshot()));
        List<String> consumers = new ArrayList<>();
        for (Map.Entry<String, String> entry : TabooLibContext.consumers()) {
            consumers.add(name(entry.getKey()) + " 声明版本 " + version(entry.getValue()));
        }
        Collections.sort(consumers);
        lines.add("共享消费者 " + consumers.size() + " 个");
        lines.addAll(consumers);
        return Collections.unmodifiableList(lines);
    }

    private static String modules(Set<String> values) {
        Set<String> sorted = new TreeSet<>();
        for (String value : values) {
            String module = value.trim();
            if (!module.isEmpty()) sorted.add(MODULE.matcher(module).matches() ? module : "未知");
        }
        return sorted.isEmpty() ? "无" : String.join(", ", sorted);
    }

    private static String name(String value) {
        return value != null && NAME.matcher(value).matches() ? value : "未知";
    }

    private static String version(String value) {
        return value != null && VERSION.matcher(value).matches() ? value : "未知";
    }
}
