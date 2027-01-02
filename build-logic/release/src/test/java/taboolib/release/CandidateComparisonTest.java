package taboolib.release;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import taboolib.artifacts.Artifacts;
import taboolib.artifacts.Digests;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class CandidateComparisonTest {
    private static final String VERSION = "1.2.0-rc.1";
    private static final String REVISION = "a".repeat(40);
    private static final String PREVIOUS = "1.1.0";
    private static final String PREFIX = Artifacts.path("common", VERSION);

    @Test
    void 平台路径分隔符和遍历次序不影响清单字节() {
        var entries = new LinkedHashMap<String, String>();
        entries.put(PREFIX + ".pom", "b".repeat(64));
        entries.put(PREFIX + ".jar", "a".repeat(64));
        var windows = new LinkedHashMap<String, String>();
        entries.reversed().forEach((path, hash) -> windows.put(path.replace('/', '\\'), hash));
        String expected = VERSION + "\t" + REVISION + "\t" + PREVIOUS + "\t1\n"
                + "a".repeat(64) + "\t" + PREFIX + ".jar\n"
                + "b".repeat(64) + "\t" + PREFIX + ".pom\n";
        for (var files : List.of(entries, windows)) {
            assertEquals(expected, Artifacts.manifest(VERSION, REVISION, PREVIOUS, 1, files));
        }
        windows.putAll(entries);
        assertThrows(IllegalArgumentException.class, () -> Artifacts.manifest(VERSION, REVISION, PREVIOUS, 1, windows));
    }

    private byte[] zip(Map<String, byte[]> entries, int level) throws IOException {
        var buffer = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(buffer)) {
            zip.setLevel(level);
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return buffer.toByteArray();
    }

    @Test
    void 源码换行和归档次序可以区分类文件变化() throws Exception {
        var entries = new LinkedHashMap<String, byte[]>();
        entries.put("taboolib/Example.java", "示例\n".getBytes(UTF_8));
        entries.put("taboolib/Example.class", new byte[]{10});
        String path = PREFIX + ".jar";
        var original = CandidateComparison.inspect(path, zip(entries, 1));
        assertEquals("归档元数据、压缩或条目顺序",
                original.difference(CandidateComparison.inspect(path, zip(entries.reversed(), 9))));
        entries.put("taboolib/Example.java", "示例\r\n".getBytes(UTF_8));
        var crlf = CandidateComparison.inspect(path, zip(entries, 1));
        assertNotEquals(original.raw(), crlf.raw());
        assertEquals("文本换行", original.difference(crlf));
        entries.put("taboolib/Example.class", new byte[]{13, 10});
        assertEquals("类文件字节、文本换行", original.difference(CandidateComparison.inspect(path, zip(entries, 1))));
        assertEquals("文本换行", CandidateComparison.inspect("a.pom", "a\n".getBytes(UTF_8))
                .difference(CandidateComparison.inspect("a.pom", "a\r\n".getBytes(UTF_8))));
    }

    @Test
    void 提供者内嵌平台包中的类也纳入比对() throws IOException {
        var fingerprints = new ArrayList<CandidateComparison.Fingerprint>();
        for (int value : List.of(1, 2)) {
            byte[] nested = zip(Map.of("Example.class", new byte[]{(byte) value}), 1);
            var provider = zip(Map.of("META-INF/libraries/taboolib/BUKKIT.jar", nested), 1);
            fingerprints.add(CandidateComparison.inspect("provider.jar", provider));
        }
        assertEquals("类文件字节", fingerprints.getFirst().difference(fingerprints.getLast()));
    }

    @Test
    void 对照前必须确认版本提交基线和完整坐标集合(@TempDir Path root) throws Exception {
        var path = PREFIX + ".pom";
        var pom = root.resolve("repo").resolve(path);
        Files.createDirectories(pom.getParent());
        Files.writeString(pom, "<project/>\n");
        var candidate = new ReleaseGate.Candidate(root, VERSION, REVISION, PREVIOUS, "", Map.of(path, Digests.hash(pom)));
        CandidateComparison.write(candidate);
        var lines = Files.readAllLines(root.resolve("comparison.tsv"));
        assertEquals(Map.of(path, "一致"), CandidateComparison.compare(lines, lines));
        String header = lines.getFirst();
        String row = lines.getLast();
        for (var bad : List.of(List.of(header.replace(VERSION, "1.3.0"), row),
                List.of(header.replace(REVISION, "b".repeat(40)), row),
                List.of(header.replace(PREVIOUS, "1.0.0"), row), List.of(header, row, row),
                List.of(header, row.replace(".pom", ".jar")), List.of(header, row.replace("common", "..")))) {
            assertThrows(IllegalStateException.class, () -> CandidateComparison.compare(lines, bad));
        }
        Files.writeString(pom, "<project/>\r\n");
        assertThrows(IllegalStateException.class, () -> CandidateComparison.write(candidate));
    }
}
