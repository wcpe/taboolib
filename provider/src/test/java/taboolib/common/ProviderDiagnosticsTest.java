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

    private List<String> query(String... args) {
        return ProviderDiagnostics.execute(true, "Paper", "1.21.1-R0.1-SNAPSHOT", args);
    }

    @Test
    void 主命令显示运行概况和帮助提示且不列出明细() {
        List<String> overview = query();
        assertEquals("【TabooLib 运行概况】", overview.get(0));
        assertTrue(overview.stream().anyMatch(line -> line.startsWith("框架版本  ")));
        assertTrue(overview.contains("服务平台  Paper 1.21.1-R0.1-SNAPSHOT"));
        assertTrue(overview.contains("内嵌模块  0 个"));
        assertTrue(overview.contains("补全模块  0 个"));
        assertTrue(overview.contains("缓存模式  共享缓存"));
        assertTrue(overview.contains("启动远程下载  0 个 JAR"));
        assertEquals("输入 /taboolib help 查看更多命令", overview.get(overview.size() - 1));
        assertNotEquals(query("help"), overview);
        assertFalse(overview.contains(CacheStatistics.snapshot()));
        assertThrows(UnsupportedOperationException.class, overview::clear);
    }

    @Test
    void 帮助按用途分组且每个查询都只需一个参数() {
        List<String> help = query("help");
        assertEquals(help, query("HELP"));
        assertTrue(help.contains("【运行环境】"));
        assertTrue(help.contains("【共享插件】"));
        assertTrue(help.contains("【模块与缓存】"));
        for (String topic : Arrays.asList("version", "plugins", "modules", "cache")) {
            assertTrue(help.stream().anyMatch(line -> line.startsWith("/taboolib " + topic + " ")));
            assertNotEquals(help, query(topic));
        }
        assertEquals(1, query("version").size());
        assertTrue(query("version").get(0).endsWith("平台 Paper 1.21.1-R0.1-SNAPSHOT"));
        assertEquals(2, query("modules").size());
        assertTrue(query("modules").get(0).startsWith("已内嵌模块 "));
        assertTrue(query("modules").get(1).startsWith("按需补全模块 "));
        assertEquals(Collections.singletonList(CacheStatistics.snapshot()), query("CaChe"));
    }

    @Test
    void 无效参数和已移除的中间层只返回帮助() {
        List<String> help = query("help");
        assertEquals(help, query("unknown"));
        assertEquals(help, query("diag"));
        assertEquals(help, query("diag", "plugins"));
        assertEquals(help, query("plugins", "extra"));
    }

    @Test
    void 仅补全一级命令且遵循权限() {
        assertEquals(Arrays.asList("help", "version", "plugins", "modules", "cache"),
                ProviderDiagnostics.complete(true, ""));
        assertEquals(Collections.singletonList("modules"), ProviderDiagnostics.complete(true, "Mo"));
        assertTrue(ProviderDiagnostics.complete(true, "d").isEmpty());
        assertTrue(ProviderDiagnostics.complete(true, "cache", "").isEmpty());
        assertTrue(ProviderDiagnostics.complete(true, "diag", "").isEmpty());
        assertTrue(ProviderDiagnostics.complete(false, "").isEmpty());
        assertTrue(ProviderDiagnostics.complete(false, "p").isEmpty());
        assertTrue(ProviderDiagnostics.execute(false, "Paper", "1.21.1").isEmpty());
        assertTrue(ProviderDiagnostics.execute(false, "Paper", "1.21.1", "plugins").isEmpty());
    }

    @Test
    void 权限与同名重载不影响其他消费者() throws Exception {
        TabooLibContext.claim("TabooLib", null, null);
        TabooLibContext alpha = consumer("Alpha", "6.5.0");
        TabooLibContext beta = consumer("Beta", null);
        try {
            TabooLibContext previous = TabooLibContext.getBound();
            String cache = CacheStatistics.snapshot();
            List<String> lines = query("plugins");
            List<String> overview = query();
            assertTrue(overview.contains("共享插件  2 个"));
            assertFalse(overview.toString().contains("Alpha"));
            assertEquals(Collections.emptyList(), ProviderDiagnostics.execute(false, "Paper", "1.21.1", "plugins"));
            assertEquals(lines, query("PLUGINS"));
            assertTrue(lines.contains("Alpha 声明版本 6.5.0"));
            assertTrue(lines.contains("Beta 声明版本 未知"));
            assertFalse(lines.contains(cache));
            assertThrows(UnsupportedOperationException.class, lines::clear);
            alpha.releaseResources();
            assertTrue(query().contains("共享插件  1 个"));
            assertTrue(overview.contains("共享插件  2 个"));
            assertFalse(query("plugins").contains("Alpha 声明版本 6.5.0"));
            TabooLibContext old = alpha;
            alpha = consumer("Alpha", "6.5.1");
            old.releaseResources();
            assertTrue(query().contains("共享插件  2 个"));
            assertTrue(query("plugins").contains("Alpha 声明版本 6.5.1"));
            assertTrue(query("plugins").contains("Beta 声明版本 未知"));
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
            List<String> safe = query("plugins");
            assertTrue(safe.contains("未知 声明版本 未知"));
            assertFalse(safe.toString().contains(temp.toString()));
            List<String> platform = ProviderDiagnostics.execute(true, "bad/name", "file:" + temp, "version");
            assertTrue(platform.get(0).endsWith("平台 未知 未知"));
            assertTrue(ProviderDiagnostics.execute(true, "bad/name", "file:" + temp).contains("服务平台  未知 未知"));
            Future<?> reader = queries.submit(() -> {
                start.countDown();
                for (int i = 0; i < 200; i++) {
                    List<String> lines = query("plugins");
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
            assertTrue(query("plugins").stream().noneMatch(line -> line.startsWith("Changing ")));
        } finally {
            queries.shutdownNow();
            hidden.releaseResources();
            beta.releaseResources();
        }
    }
}
