package taboolib.module.metrics;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import taboolib.common.platform.Platform;
import taboolib.module.configuration.Configuration;
import taboolib.module.configuration.Type;
import taboolib.module.metrics.charts.SimplePie;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MetricsConfigTest {

    @TempDir
    File directory;

    private Configuration config() {
        return Configuration.Companion.empty(Type.YAML, false);
    }

    private Configuration read(File file) {
        return Configuration.Companion.loadFromFile(file, Type.YAML, false);
    }

    @Test
    void 首次接入只生成标准标识并在下次复用() throws IOException {
        File file = new File(directory, "bStats/config.yml");
        Configuration initial = Metrics.loadConfig(file);
        assertTrue(initial.getBoolean("enabled"));
        String id = initial.getString("serverUuid");
        assertEquals(id, UUID.fromString(id).toString());
        assertFalse(initial.contains("serverUUID"));
        assertFalse(initial.getBoolean("logSentData", true));
        assertEquals(id, Metrics.loadConfig(file).getString("serverUuid"));
    }

    @Test
    void 关闭统计时不补写标识或修改其他设置() throws IOException {
        File file = new File(directory, "config.yml");
        for (String key : new String[]{null, "serverUuid", "serverUUID"}) {
            Configuration before = config();
            before.set("enabled", false);
            before.set("logFailedRequests", true);
            if (key != null) {
                before.set(key, "原有标识");
            }
            before.saveToFile(file);
            assertNull(Metrics.loadConfig(file));
            assertEquals(before.getValues(false), read(file).getValues(false));
        }
    }

    @Test
    void 沿用旧标识并保留日志开关和其他插件配置() throws IOException {
        File file = new File(directory, "config.yml");
        Configuration before = config();
        before.set("serverUUID", "旧标识");
        before.set("logFailedRequests", true);
        before.set("logSentData", true);
        before.set("logResponseStatusText", true);
        before.set("custom", "保留");
        before.saveToFile(file);
        assertEquals("旧标识", Metrics.loadConfig(file).getString("serverUuid"));
        Configuration after = read(file);
        assertEquals("旧标识", after.getString("serverUuid"));
        before.getValues(false).forEach((key, value) -> assertEquals(value, after.get(key)));
    }

    @Test
    void 两个标识冲突时优先使用标准键且不覆盖旧值() throws IOException {
        File file = new File(directory, "config.yml");
        Configuration before = config();
        before.set("serverUuid", "标准标识");
        before.set("serverUUID", "旧标识");
        before.saveToFile(file);
        assertEquals("标准标识", Metrics.loadConfig(file).getString("serverUuid"));
        assertEquals(before.getValues(false), read(file).getValues(false));
    }

    @Test
    void 标准标识为空白时仍复用旧标识() throws IOException {
        File file = new File(directory, "config.yml");
        Configuration before = config();
        before.set("serverUuid", " ");
        before.set("serverUUID", "旧标识");
        before.saveToFile(file);
        assertEquals("旧标识", Metrics.loadConfig(file).getString("serverUuid"));
    }

    @Test
    void 无法解析的配置不会被重置为开启() throws IOException {
        File file = new File(directory, "config.yml");
        Files.write(file.toPath(), "enabled: [".getBytes(StandardCharsets.UTF_8));
        assertThrows(RuntimeException.class, () -> Metrics.loadConfig(file));
        assertThrows(RuntimeException.class, () -> Metrics.loadConfig(file));
    }

    @Test
    void 非键值配置不会被当成新安装() throws IOException {
        File file = new File(directory, "config.yml");
        Files.write(file.toPath(), "- enabled: false".getBytes(StandardCharsets.UTF_8));
        assertThrows(IOException.class, () -> Metrics.loadConfig(file));
        assertThrows(IOException.class, () -> Metrics.loadConfig(file));
    }

    @Test
    void 平台不匹配时可以安全添加图表() {
        Metrics metrics = new Metrics(1, "1.0", Platform.BUKKIT);
        assertDoesNotThrow(() -> metrics.addCustomChart(new SimplePie("unused", () -> "never")));
    }
}
