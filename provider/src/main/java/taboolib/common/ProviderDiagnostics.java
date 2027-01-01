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

    /** 分组仅用于帮助排版，每个主题都是主命令的直接子命令。 */
    private enum Topic {
        HELP("", "查看命令帮助"),
        VERSION("运行环境", "框架与平台版本"),
        PLUGINS("共享插件", "插件及声明的框架版本"),
        MODULES("模块与缓存", "内嵌与按需补全的模块"),
        CACHE("模块与缓存", "缓存模式与启动命中计数");

        final String key = name().toLowerCase(Locale.ROOT);
        final String group;
        final String description;

        Topic(String group, String description) {
            this.group = group;
            this.description = description;
        }

        static Topic resolve(String[] args) {
            if (args.length == 1) {
                for (Topic topic : values()) {
                    if (topic.key.equalsIgnoreCase(args[0])) return topic;
                }
            }
            return HELP;
        }
    }

    /** 主命令只显示汇总，明细按需读取。无效输入返回帮助。 */
    public static List<String> execute(boolean allowed, String platform, String version, String... args) {
        if (!allowed) return Collections.emptyList();
        List<String> lines = new ArrayList<>();
        if (args.length == 0) {
            lines.add("【TabooLib 运行概况】");
            lines.add("框架版本  " + version(PrimitiveSettings.TABOOLIB_VERSION));
            lines.add("服务平台  " + name(platform) + " " + version(version));
            lines.add("共享插件  " + TabooLibContext.consumers().size() + " 个");
            lines.add("内嵌模块  " + bundledModules().size() + " 个");
            lines.add("补全模块  " + PrimitiveLoader.supplementedSnapshot().size() + " 个");
            lines.add("缓存模式  " + (RuntimeCache.isShared() ? "共享缓存" : "实例缓存"));
            lines.add("启动远程下载  " + CacheStatistics.remoteDownloads() + " 个 JAR");
            lines.add("输入 /taboolib help 查看更多命令");
            return Collections.unmodifiableList(lines);
        }
        switch (Topic.resolve(args)) {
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
            case HELP:
                appendHelp(lines);
                break;
        }
        return Collections.unmodifiableList(lines);
    }

    private static void appendHelp(List<String> lines) {
        String group = "";
        for (Topic topic : Topic.values()) {
            if (!topic.group.equals(group)) {
                group = topic.group;
                lines.add("【" + group + "】");
            }
            lines.add("/taboolib " + topic.key + "  " + topic.description);
        }
    }

    /** 无匹配时返回空列表，阻止 Bukkit 回退到在线玩家名补全。 */
    public static List<String> complete(boolean allowed, String... args) {
        if (!allowed || args.length != 1) return Collections.emptyList();
        String prefix = args[0].toLowerCase(Locale.ROOT);
        List<String> choices = new ArrayList<>();
        for (Topic topic : Topic.values()) {
            if (topic.key.startsWith(prefix)) choices.add(topic.key);
        }
        return choices;
    }

    private static Set<String> bundledModules() {
        Set<String> bundled = PrimitiveLoader.bundledSnapshot();
        Collections.addAll(bundled, PrimitiveSettings.RUNTIME_PROPERTIES.getProperty("bundled-core", "").split(","));
        bundled.remove("");
        return bundled;
    }

    private static void appendModules(List<String> lines) {
        lines.add("已内嵌模块 " + modules(bundledModules()));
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
