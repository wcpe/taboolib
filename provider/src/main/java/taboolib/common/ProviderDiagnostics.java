package taboolib.common;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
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

    private enum Topic {
        VERSION("框架与平台版本"),
        PLUGINS("共享消费者及声明版本"),
        MODULES("内嵌与按需补全的模块"),
        CACHE("缓存模式与启动命中计数");

        final String key = name().toLowerCase(Locale.ROOT);
        final String description;

        Topic(String description) {
            this.description = description;
        }
    }

    /** 无参数、帮助和无效输入只返回用法，不读取运行状态。 */
    public static List<String> execute(boolean allowed, String platform, String version, String... args) {
        if (!allowed) return Collections.emptyList();
        if (args.length == 0 || args.length > 2 || !"diag".equalsIgnoreCase(args[0])) return help();

        List<String> lines = new ArrayList<>();
        for (Topic topic : Topic.values()) {
            if (args.length == 2 && !topic.key.equalsIgnoreCase(args[1])) continue;
            switch (topic) {
                case VERSION:
                    lines.add("TabooLib 运行版本 " + version(PrimitiveSettings.TABOOLIB_VERSION)
                            + "，平台 " + name(platform) + " " + version(version));
                    break;
                case PLUGINS:
                    appendConsumers(lines);
                    break;
                case MODULES:
                    appendModules(lines);
                    break;
                case CACHE:
                    lines.add(CacheStatistics.snapshot());
                    break;
            }
        }
        return lines.isEmpty() ? help() : Collections.unmodifiableList(lines);
    }

    private static List<String> help() {
        List<String> lines = new ArrayList<>();
        lines.add("/taboolib help  查看命令帮助");
        lines.add("/taboolib diag  查看全部诊断");
        for (Topic topic : Topic.values()) {
            lines.add("/taboolib diag " + topic.key + "  " + topic.description);
        }
        return Collections.unmodifiableList(lines);
    }

    /** 无匹配时返回空列表而非 null，阻止 Bukkit 回退到在线玩家名补全。 */
    public static List<String> complete(boolean allowed, String... args) {
        if (!allowed) return Collections.emptyList();
        List<String> choices = new ArrayList<>();
        if (args.length == 1) {
            Collections.addAll(choices, "help", "diag");
        } else if (args.length == 2 && "diag".equalsIgnoreCase(args[0])) {
            for (Topic topic : Topic.values()) choices.add(topic.key);
        } else {
            return Collections.emptyList();
        }
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        choices.removeIf(choice -> !choice.startsWith(prefix));
        return choices;
    }

    private static void appendModules(List<String> lines) {
        Set<String> bundled = PrimitiveLoader.bundledSnapshot();
        Collections.addAll(bundled, PrimitiveSettings.RUNTIME_PROPERTIES.getProperty("bundled-core", "").split(","));
        lines.add("已内嵌模块 " + modules(bundled));
        lines.add("按需补全模块 " + modules(PrimitiveLoader.supplementedSnapshot()));
    }

    private static void appendConsumers(List<String> lines) {
        List<String> consumers = new ArrayList<>();
        for (Map.Entry<String, String> entry : TabooLibContext.consumers()) {
            consumers.add(name(entry.getKey()) + " 声明版本 " + version(entry.getValue()));
        }
        Collections.sort(consumers);
        lines.add("共享消费者 " + consumers.size() + " 个");
        lines.addAll(consumers);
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
