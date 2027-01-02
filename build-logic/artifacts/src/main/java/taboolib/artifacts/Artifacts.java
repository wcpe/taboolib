package taboolib.artifacts;

import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Maven 相对路径采用固定分隔符，与构建机器的文件系统无关。 */
public final class Artifacts {
    public static final String GROUP = "top.wcpe.taboolib";
    public static final String PREFIX = GROUP.replace('.', '/') + "/";
    private static final Pattern MODULE = Pattern.compile("[a-z0-9-]+");
    private static final Pattern VERSION = Pattern.compile("[0-9]+\\.[0-9]+\\.[0-9]+(-[0-9A-Za-z.-]+)?");

    private Artifacts() {}

    public static String path(String module, String version) {
        if (!MODULE.matcher(module).matches() || !VERSION.matcher(version).matches()) {
            throw new IllegalArgumentException("候选发布坐标不符合要求");
        }
        return PREFIX + module + "/" + version + "/" + module + "-" + version;
    }

    public static String manifest(String version, String revision, String previous, int modules, Map<String, String> hashes) {
        var ordered = new TreeMap<String, String>();
        hashes.forEach((key, hash) -> {
            String path = key.replace('\\', '/');
            if (ordered.putIfAbsent(path, hash) != null) throw new IllegalArgumentException("候选路径重复");
        });
        var output = new StringBuilder(String.join("\t", version, revision, previous, Integer.toString(modules))).append('\n');
        ordered.forEach((path, hash) -> output.append(hash).append('\t').append(path).append('\n'));
        return output.toString();
    }
}
