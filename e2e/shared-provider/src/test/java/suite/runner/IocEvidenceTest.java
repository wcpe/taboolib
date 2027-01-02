package suite.runner;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class IocEvidenceTest {
    @TempDir Path directory;

    private List<String> complete() throws IOException {
        Files.createFile(directory.resolve("ioc-done"));
        var events = new ArrayList<String>();
        for (String phase : List.of("load", "created", "enable", "framework", "condition", "ready")) {
            events.add("IocAlpha " + phase);
            events.add("IocBeta " + phase);
        }
        events.addAll(List.of("IocBeta cross", "IocAlpha cross", "IocBeta disable",
                "IocBeta destroyed", "IocBeta cleared", "IocAlpha released", "IocAlpha survived",
                "IocAlpha disable", "IocAlpha destroyed", "IocAlpha cleared"));
        return events;
    }

    private void verify(List<String> events) throws IOException {
        Files.write(directory.resolve("ioc.events"), events);
        new IocEvidence(directory, "IocAlpha", 1).verify(0, true, null);
    }

    @Test
    void 任一阶段缺失或重复都不能通过() throws IOException {
        var events = complete();
        verify(events);
        for (String event : events) {
            var broken = new ArrayList<>(events);
            broken.remove(event);
            assertThrows(IllegalStateException.class, () -> verify(broken), event);
            broken.add(event);
            broken.add(event);
            assertThrows(IllegalStateException.class, () -> verify(broken), event);
        }
    }

    @Test
    void 真实顺序与轮次必须对应且先清理再验证幸存者() throws IOException {
        var events = complete();
        verify(events);
        assertThrows(IllegalStateException.class, () -> new IocEvidence(directory, "IocBeta", 1).verify(0, true, null));
        assertThrows(IllegalStateException.class, () -> new IocEvidence(directory, "IocAlpha", 2).verify(0, true, null));
        var reversed = new ArrayList<>(events);
        Collections.swap(reversed, reversed.indexOf("IocAlpha cross"), reversed.indexOf("IocBeta cross"));
        assertThrows(IllegalStateException.class, () -> verify(reversed));
        Collections.swap(events, events.indexOf("IocBeta cleared"), events.indexOf("IocAlpha released"));
        assertThrows(IllegalStateException.class, () -> verify(events));
    }

    @Test
    void 退出失败或实例未完成时拒绝通过() throws IOException {
        var evidence = new IocEvidence(directory, "IocAlpha", 1);
        assertFalse(evidence.finished());
        assertThrows(IllegalStateException.class, () -> evidence.verify(0, true, null));
        verify(complete());
        assertTrue(evidence.finished());
        assertThrows(IllegalStateException.class, () -> evidence.verify(1, true, null));
        assertThrows(IllegalStateException.class, () -> evidence.verify(0, false, null));
        assertThrows(IllegalStateException.class, () -> evidence.verify(0, true, new IOException()));
        Files.createFile(directory.resolve("ioc-failed"));
        assertThrows(IllegalStateException.class, () -> evidence.verify(0, true, null));
        Files.delete(directory.resolve("ioc-failed"));
        Files.delete(directory.resolve("ioc-done"));
        assertThrows(IllegalStateException.class, () -> evidence.verify(0, true, null));
    }

    @Test
    void 异常事件不进入公开回执() throws IOException {
        var events = complete();
        events.set(events.indexOf("IocBeta condition"), "非预期事件");
        var failure = assertThrows(IllegalStateException.class, () -> verify(events));
        assertFalse(failure.getMessage().contains("非预期事件"));
        var result = new Properties();
        try (var stream = Files.newInputStream(directory.resolve("result.properties"))) {
            result.load(stream);
        }
        assertEquals("FAIL", result.getProperty("status"));
        assertEquals("FAIL", result.getProperty("IocBeta.condition"));
        assertFalse(result.containsValue("非预期事件"));
    }
}
