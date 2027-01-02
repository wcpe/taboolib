package taboolib.release;

import taboolib.artifacts.Artifacts;
import taboolib.artifacts.Digests;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.zip.ZipInputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static taboolib.release.ReleaseGate.require;

/** 双平台诊断单独生成，不能作为发布证明或替代原始 SHA-256。 */
final class CandidateComparison {
    record Fingerprint(String raw, String classes, String resources, String normalized) {
        String difference(Fingerprint other) {
            if (raw.equals(other.raw)) return "一致";
            var changes = new ArrayList<String>();
            if (!classes.equals(other.classes)) changes.add("类文件字节");
            if (!resources.equals(other.resources)) {
                changes.add(normalized.equals(other.normalized) ? "文本换行" : "资源或文本内容");
            }
            return changes.isEmpty() ? "归档元数据、压缩或条目顺序" : String.join("、", changes);
        }
    }

    private final Map<String, String> classes = new TreeMap<>();
    private final Map<String, String> resources = new TreeMap<>();
    private final Map<String, String> normalized = new TreeMap<>();

    private static String hash(Map<String, String> entries) {
        var text = new StringBuilder();
        entries.forEach((name, digest) -> text.append(name.length()).append(':').append(name).append(digest));
        return Digests.hash(text.toString().getBytes(UTF_8));
    }

    private void resource(String name, byte[] content) {
        var raw = Digests.hash(content);
        require(resources.putIfAbsent(name, raw) == null, "归档资源条目重复");
        String text = new String(content, UTF_8);
        boolean plain = text.indexOf(0) < 0 && Arrays.equals(content, text.getBytes(UTF_8));
        normalized.put(name, plain ? Digests.hash(text.replace("\r\n", "\n").getBytes(UTF_8)) : raw);
    }

    private void archive(String prefix, byte[] bytes) throws IOException {
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (entry.isDirectory()) continue;
                String name = prefix + entry.getName();
                byte[] data = zip.readAllBytes();
                if (prefix.isEmpty() && name.matches("META-INF/libraries/taboolib/[A-Z]+[.]jar")) {
                    // Provider 平台补充包也按条目比较，不能把嵌套类变化归入普通资源。
                    archive(name + "!/", data);
                } else if (name.endsWith(".class")) {
                    require(classes.putIfAbsent(name, Digests.hash(data)) == null, "归档类条目重复");
                } else {
                    resource(name, data);
                }
            }
        }
    }

    static Fingerprint inspect(String path, byte[] data) throws IOException {
        var index = new CandidateComparison();
        if (path.endsWith(".jar")) index.archive("", data);
        else index.resource(path, data);
        return new Fingerprint(Digests.hash(data), hash(index.classes), hash(index.resources), hash(index.normalized));
    }

    static void write(ReleaseGate.Candidate candidate) throws IOException {
        var text = new StringBuilder(String.join("\t", candidate.version(), candidate.commit(), candidate.previous())).append('\n');
        for (String path : new TreeSet<>(candidate.files().keySet())) {
            var row = inspect(path, Files.readAllBytes(candidate.root().resolve("repo").resolve(path)));
            require(row.raw.equals(candidate.files().get(path)), "生成对照摘要时构件发生变化");
            text.append(String.join("\t", path, row.raw, row.classes, row.resources, row.normalized)).append('\n');
        }
        Files.writeString(candidate.root().resolve("comparison.tsv"), text);
    }

    private static Map<String, Fingerprint> read(List<String> rows, String version) {
        Map<String, Fingerprint> result = new TreeMap<>();
        for (String line : rows.subList(1, rows.size())) {
            String[] fields = line.split("\t", -1);
            require(fields.length == 5 && fields[0].startsWith(Artifacts.PREFIX), "对照记录无效");
            String module = fields[0].substring(Artifacts.PREFIX.length()).split("/", -1)[0];
            require(module.matches("[a-z0-9-]+"), "对照构件名无效");
            String prefix = Artifacts.path(module, version);
            require(List.of(prefix + ".pom", prefix + ".jar", prefix + "-sources.jar").contains(fields[0]), "对照坐标不符");
            for (int i = 1; i < fields.length; i++) require(fields[i].matches("[a-f0-9]{64}"), "对照摘要无效");
            var row = new Fingerprint(fields[1], fields[2], fields[3], fields[4]);
            require(result.putIfAbsent(fields[0], row) == null, "对照坐标重复");
        }
        return result;
    }

    static Map<String, String> compare(List<String> linux, List<String> windows) {
        require(linux.size() > 1 && windows.size() > 1, "缺少对照构件");
        String[] header = linux.getFirst().split("\t", -1);
        require(header.length == 3 && linux.getFirst().equals(windows.getFirst())
                && header[1].matches("[a-f0-9]{40}") && header[2].matches("[0-9]+[.][0-9]+[.][0-9]+"),
                "双平台版本、提交或历史基线不同");
        var left = read(linux, header[0]);
        var right = read(windows, header[0]);
        require(left.keySet().equals(right.keySet()), "双平台候选构件集合不同");
        Map<String, String> changes = new TreeMap<>();
        left.forEach((path, row) -> changes.put(path, row.difference(right.get(path))));
        return changes;
    }

    public static void main(String[] args) throws IOException {
        var rows = compare(Files.readAllLines(Path.of(args[0])), Files.readAllLines(Path.of(args[1])));
        var result = new StringBuilder("## Linux 与 Windows 候选对照\n\n");
        result.append("版本、提交和历史基线一致，已逐件核对 ").append(rows.size()).append(" 个构件。正式交付仍校验原始摘要。\n\n");
        result.append("| 公开构件 | 比对结果 |\n| --- | --- |\n");
        rows.forEach((path, change) -> result.append("| `").append(path.substring(Artifacts.PREFIX.length()))
                .append("` | ").append(change).append(" |\n"));
        String summary = System.getenv("GITHUB_STEP_SUMMARY");
        if (summary == null) System.out.print(result);
        else Files.writeString(Path.of(summary), result, StandardOpenOption.APPEND);
    }
}
