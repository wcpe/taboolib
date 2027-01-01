package taboolib.common;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ProviderDiagnosticsTest {

    @TempDir
    Path temp;

    private TabooLibContext consumer(String name, String version) throws IOException {
        Path jar = Files.createTempFile(temp, "consumer", ".jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            if (version != null) {
                out.putNextEntry(new JarEntry("META-INF/taboolib/version.properties"));
                Properties properties = new Properties();
                properties.setProperty("taboolib", version);
                properties.store(out, null);
            }
        }
        TabooLibContext context = TabooLibContext.claim(name, jar.toFile(), new Object());
        context.recordConsumer(name);
        // 查询时源文件已不在，仍应能读取本次加载的声明。
        Files.delete(jar);
        return context;
    }

    private List<String> snapshot() {
        return ProviderDiagnostics.execute(true, "Paper", "1.21.1-R0.1-SNAPSHOT", "diag");
    }

    @Test
    void 主命令提供帮助并按主题查询() {
        List<String> help = ProviderDiagnostics.execute(true, "Paper", "1.21.1");
        assertEquals(help, ProviderDiagnostics.execute(true, "Paper", "1.21.1", "help"));
        assertTrue(help.stream().anyMatch(line -> line.startsWith("/taboolib diag ")));
        List<String> all = snapshot();
        for (String topic : new String[]{"version", "plugins", "modules", "cache"}) {
            assertTrue(help.stream().anyMatch(line -> line.startsWith("/taboolib diag " + topic + " ")));
            List<String> details = ProviderDiagnostics.execute(true, "Paper", "1.21.1-R0.1-SNAPSHOT", "DIAG", topic);
            assertFalse(details.isEmpty());
            assertTrue(all.containsAll(details));
            assertTrue(details.size() < all.size());
        }
        assertEquals(Collections.singletonList(CacheStatistics.snapshot()),
                ProviderDiagnostics.execute(true, "Paper", "1.21.1", "diag", "CaChe"));
        assertEquals(help, ProviderDiagnostics.execute(true, "Paper", "1.21.1", "unknown"));
        assertEquals(help, ProviderDiagnostics.execute(true, "Paper", "1.21.1", "diag", "unknown"));
        assertEquals(help, ProviderDiagnostics.execute(true, "Paper", "1.21.1", "diag", "plugins", "extra"));
    }

    @Test
    void 补全只返回当前层级的静态子命令且遵循权限() {
        assertEquals(Arrays.asList("help", "diag"), ProviderDiagnostics.complete(true, ""));
        assertEquals(Collections.singletonList("diag"), ProviderDiagnostics.complete(true, "D"));
        assertEquals(Arrays.asList("version", "plugins", "modules", "cache"),
                ProviderDiagnostics.complete(true, "diag", ""));
        assertEquals(Collections.singletonList("modules"), ProviderDiagnostics.complete(true, "DIAG", "Mo"));
        assertTrue(ProviderDiagnostics.complete(true, "help", "").isEmpty());
        assertTrue(ProviderDiagnostics.complete(true, "diag", "cache", "").isEmpty());
        assertTrue(ProviderDiagnostics.complete(false, "").isEmpty());
        assertTrue(ProviderDiagnostics.complete(false, "diag", "").isEmpty());
        assertTrue(ProviderDiagnostics.execute(false, "Paper", "1.21.1").isEmpty());
        assertTrue(ProviderDiagnostics.execute(false, "Paper", "1.21.1", "diag", "plugins").isEmpty());
    }

    @Test
    void 权限与同名重载不影响其他消费者() throws Exception {
        TabooLibContext.claim("TabooLib", null, null);
        TabooLibContext alpha = consumer("Alpha", "6.5.0");
        TabooLibContext beta = consumer("Beta", null);
        try {
            TabooLibContext previous = TabooLibContext.getBound();
            String cache = CacheStatistics.snapshot();
            List<String> lines = snapshot();
            assertEquals(Collections.emptyList(), ProviderDiagnostics.execute(false, "Paper", "1.21.1", "diag"));
            assertEquals(lines, ProviderDiagnostics.execute(true, "Paper", "1.21.1-R0.1-SNAPSHOT", "DIAG"));
            assertTrue(lines.contains("Alpha 声明版本 6.5.0"));
            assertTrue(lines.contains("Beta 声明版本 未知"));
            assertTrue(lines.contains(cache));
            assertThrows(UnsupportedOperationException.class, lines::clear);
            alpha.releaseResources();
            assertFalse(snapshot().contains("Alpha 声明版本 6.5.0"));
            TabooLibContext old = alpha;
            alpha = consumer("Alpha", "6.5.1");
            old.releaseResources();
            assertTrue(snapshot().contains("Alpha 声明版本 6.5.1"));
            assertTrue(snapshot().contains("Beta 声明版本 未知"));
            assertSame(previous, TabooLibContext.getBound());
            assertEquals(cache, CacheStatistics.snapshot());
        } finally {
            alpha.releaseResources();
            beta.releaseResources();
        }
    }

    @Test
    void 并发查询与释放不泄露元数据或保留过期条目() throws Exception {
        TabooLibContext.claim("TabooLib", null, null);
        TabooLibContext beta = consumer("Stable", "6.5.0");
        TabooLibContext hidden = consumer("bad/name", "file:" + temp);
        ExecutorService queries = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<String> safe = ProviderDiagnostics.execute(true, "bad/name", "file:" + temp, "diag");
            assertTrue(safe.contains("未知 声明版本 未知"));
            assertFalse(safe.toString().contains(temp.toString()));
            Future<?> reader = queries.submit(() -> {
                start.countDown();
                for (int i = 0; i < 200; i++) {
                    List<String> lines = snapshot();
                    assertTrue(lines.contains("Stable 声明版本 6.5.0"));
                    assertTrue(lines.stream().filter(line -> line.startsWith("Changing ")).count() <= 1);
                }
            });
            Future<?> writer = queries.submit(() -> {
                assertTrue(start.await(5, TimeUnit.SECONDS));
                for (int i = 0; i < 20; i++) {
                    consumer("Changing", "1." + i).releaseResources();
                }
                return null;
            });
            writer.get(15, TimeUnit.SECONDS);
            reader.get(15, TimeUnit.SECONDS);
            assertTrue(snapshot().stream().noneMatch(line -> line.startsWith("Changing ")));
        } finally {
            queries.shutdownNow();
            hidden.releaseResources();
            beta.releaseResources();
        }
    }
}
