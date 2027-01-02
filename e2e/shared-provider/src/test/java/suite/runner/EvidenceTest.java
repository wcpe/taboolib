package suite.runner;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class EvidenceTest {
    @TempDir Path directory;

    @Test
    void 两个代理同时完成且退出释放端口才能通过() throws IOException {
        Evidence checks = new Evidence(directory, true, false, false, false, false, false, false);
        for (String plugin : checks.plugins()) {
            for (String stage : new String[] { "ready", "disable" }) {
                var data = new Properties();
                data.put("status", "PASS");
                for (String key : "load enable active framework config resource language peer disable shutdown modules task event chain".split(" ")) {
                    data.setProperty(key, "PASS");
                }
                try (var stream = Files.newOutputStream(directory.resolve(plugin + "-" + stage + ".properties"))) {
                    data.store(stream, null);
                }
            }
        }
        assertTrue(checks.ready());
        assertDoesNotThrow(() -> checks.verify(0, true, null));
        assertThrows(IllegalStateException.class, () -> checks.verify(1, true, null));
        assertThrows(IllegalStateException.class, () -> checks.verify(0, false, null));
        var failure = new IOException("测试进程中断");
        var error = assertThrows(IllegalStateException.class, () -> checks.verify(0, true, failure));
        assertSame(failure, error.getCause());
        Files.delete(directory.resolve("ProxyBeta-disable.properties"));
        assertThrows(IllegalStateException.class, () -> checks.verify(0, true, null));
    }

    @Test
    void 启用脚本时必须提供脚本验证结果() {
        Evidence checks = new Evidence(directory, true, false, false, true, false, false, false);
        var data = new Properties();
        data.put("ketherBuiltin", "FAIL");
        data.put("ketherLocale", "PASS");
        var missing = checks.missing("ProxyAlpha", data);
        assertTrue(missing.contains("ketherBuiltin"));
        assertFalse(missing.contains("ketherLocale"));
    }

    @Test
    void 混用在线停用场景必须覆盖重连且不等待已停用插件的离开事件() {
        Evidence checks = new Evidence(directory, false, true, true, false, true, true, false);
        var alpha = checks.missing("SharedAlpha", new Properties());
        var beta = checks.missing("SharedBeta", new Properties());
        assertTrue(alpha.contains("menuSurvived"));
        assertTrue(alpha.contains("independentCleanup"));
        assertTrue(alpha.contains("signReply"));
        assertTrue(alpha.contains("playerQuit.2"));
        assertTrue(alpha.contains("TestDataSerializer"));
        assertTrue(beta.contains("disabledOnline"));
        assertFalse(beta.contains("playerQuit.1"));
    }

    @Test
    void 重载必须验证新实例及再次停用() {
        Evidence checks = new Evidence(directory, false, true, false, false, false, false, true);
        var alpha = checks.missing("SharedAlpha", new Properties());
        assertTrue(alpha.containsAll(List.of("scanOrder", "sameName", "reloadPeer", "reloadAction", "reloadCleanup")));
        var beta = checks.missing("SharedBeta", new Properties());
        assertTrue(beta.containsAll(List.of("scanOrder", "sameName")));
        assertFalse(beta.contains("reloadPeer"));
        Properties data = new Properties();
        for (String key : List.of("load", "enable", "active", "disable", "shutdown")) data.setProperty(key, "PASS");
        assertEquals(List.of("reloadScan"), checks.missing("SharedBetaReloaded", data));
        data.setProperty("reloadScan", "PASS");
        assertTrue(checks.missing("SharedBetaReloaded", data).isEmpty());
    }

    @Test
    void 客户端只报告成功无法替代实际交互凭据() {
        var record = new Properties();
        record.setProperty("status", "PASS");
        assertEquals(8, Evidence.missingClient(false, record).size());
        assertEquals(2, Evidence.missingClient(true, record).size());
        record.setProperty("menu", "PASS");
        record.setProperty("sign", "PASS");
        assertTrue(Evidence.missingClient(true, record).isEmpty());
        assertTrue(Evidence.missingClient(false, record).contains("actionbar"));
    }

    @Test
    void 测试子进程只保留必要环境() {
        ProcessBuilder process = new ProcessBuilder();
        process.environment().put("PRIVATE_BUILD_OPTION", "example");
        process.environment().put("JAVA_TOOL_OPTIONS", "-Dexample");
        SharedDriver.isolate(process, directory);
        assertEquals(directory.toString(), process.environment().get("HOME"));
        assertFalse(process.environment().containsKey("PRIVATE_BUILD_OPTION"));
        assertFalse(process.environment().containsKey("JAVA_TOOL_OPTIONS"));
    }

    @Test
    void 未覆盖协议拒绝启动机器人() {
        assertEquals(763, McbotPlayer.protocol("1.20.1"));
        assertEquals(767, McbotPlayer.protocol("1.21.1"));
        assertThrows(IllegalArgumentException.class, () -> McbotPlayer.protocol("1.20.4"));
        assertThrows(IllegalArgumentException.class, () -> ClientPackets.Layout.of(765));
    }
}
