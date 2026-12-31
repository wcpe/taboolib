package taboolib.common;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import taboolib.common.classloader.IsolatedClassLoader;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** 每个进程都有独立的工作目录、框架静态状态和类加载器。 */
class RuntimeCacheProcessTest {

    @TempDir
    Path home;

    private static final String PATH = "org/example/demo/1/demo-1.jar";

    private final Map<Process, Path> probeLogs = new HashMap<>();

    private void jar(Path path, int data) throws IOException {
        Files.createDirectories(path.getParent());
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(path))) {
            out.putNextEntry(new JarEntry("demo.txt"));
            out.write(data);
        }
    }

    private Process start(String dir, String remote, Path root, boolean instance) throws Exception {
        return start(dir, remote, root, instance, Collections.emptyMap());
    }

    private Process start(String dir, String remote, Path root, boolean instance, Map<String, String> overrides) throws Exception {
        Path server = Files.createDirectories(home.resolve(dir));
        List<String> entries = new ArrayList<>();
        for (Class<?> type : new Class<?>[]{Probe.class, PrimitiveLoader.class, Class.forName("me.lucko.jarrelocator.JarRelocator"),
                Class.forName("org.objectweb.asm.ClassReader"), Class.forName("org.objectweb.asm.commons.Remapper")}) {
            entries.add(new File(type.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath());
        }
        // 直接继承终端会绕过 Gradle 的测试日志级别。每个进程独立写文件，避免并发时管道写满。
        Path log = server.resolve("probe.log");
        ProcessBuilder process = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/java").getPath(),
                "-Xmx64m", "-Duser.home=" + home, "-Djava.io.tmpdir=" + server, "-cp", String.join(File.pathSeparator, entries),
                Probe.class.getName(), remote).directory(server.toFile())
                .redirectErrorStream(true).redirectOutput(log.toFile());
        // 不继承宿主机的构建工具路径、凭据或给子 JVM 注入参数的环境变量。
        Map<String, String> env = process.environment();
        env.keySet().removeIf(key -> !key.equalsIgnoreCase("SystemRoot") && !key.equals("LANG") && !key.startsWith("LC_"));
        env.put("HOME", home.toString());
        env.put("USERPROFILE", home.toString());
        env.putAll(overrides);
        if (root != null) env.put("TABOOLIB_CACHE_ROOT", root.toString());
        if (instance) env.put("TABOOLIB_CACHE_MODE", "instance");
        Process child = process.start();
        probeLogs.put(child, log);
        return child;
    }

    private void await(Process child) throws InterruptedException, IOException {
        try {
            boolean finished = child.waitFor(30, TimeUnit.SECONDS);
            String output = new String(Files.readAllBytes(probeLogs.remove(child)), StandardCharsets.UTF_8)
                    .replace(home.toString(), "<测试目录>");
            assertTrue(finished, "缓存探针超时\n" + output);
            assertEquals(0, child.exitValue(), output);
            // 成功时由测试框架收集，详细模式和测试报告仍可查看。
            System.err.print(output);
        } finally {
            child.destroyForcibly();
        }
    }

    private List<String> result(String server) throws IOException {
        return Files.readAllLines(home.resolve(server).resolve("result"));
    }

    private String summary(String server) throws IOException {
        return Files.readAllLines(home.resolve(server).resolve("summary")).get(0);
    }

    private Path gradleJar(Path gradleHome) throws IOException {
        Path source = home.resolve("demo-1.jar");
        jar(source, 1);
        Path gradle = gradleHome.resolve("caches/modules-2/files-2.1/org.example/demo/1")
                .resolve(PrimitiveIO.getHash(source.toFile())).resolve("demo-1.jar");
        Files.createDirectories(gradle.getParent());
        return Files.move(source, gradle);
    }

    @Test
    void 默认直接读取构建工具缓存且本地重新发布使重定位缓存失效() throws Exception {
        Path maven = home.resolve(".m2/repository").resolve(PATH);
        Path gradle = gradleJar(home.resolve(".gradle"));
        String empty = home.resolve("missing").toUri().toString();
        await(start("a", empty, null, false));
        assertEquals(gradle.toString(), result("a").get(0));
        assertEquals("依赖缓存统计（共享模式，单位 JAR） Maven 命中 0，Gradle 命中 1，共享重定位命中 0，远程下载 0", summary("a"));
        jar(maven, 2);
        await(start("b", empty, null, false));
        assertEquals(maven.toString(), result("b").get(0));
        assertEquals("依赖缓存统计（共享模式，单位 JAR） Maven 命中 1，Gradle 命中 0，共享重定位命中 0，远程下载 0", summary("b"));
        jar(maven, 3);
        await(start("c", empty, null, false));
        assertEquals(maven.toString(), result("c").get(0));
        assertNotEquals(result("b").get(1), result("c").get(1));
        assertTrue(result("c").get(1).startsWith(home.resolve(".taboolib").toString()));
        assertFalse(Files.exists(home.resolve(".taboolib/repository")));
        assertFalse(Files.exists(home.resolve("a/libraries")));
        assertFalse(Files.exists(home.resolve("b/cache")));
        assertFalse(Files.exists(home.resolve("c/libraries")));
    }

    @Test
    void 自定义构建缓存按优先级就地读取且独立模式跳过两者() throws Exception {
        Path root = home.resolve("shared cache");
        Path gradleHome = home.resolve("gradle home");
        Path gradle = gradleJar(gradleHome);
        Path maven = home.resolve("maven repo");
        // 默认目录也有同坐标构件，用于排除忽略自定义目录后误命中的情况。
        jar(home.resolve(".m2/repository").resolve(PATH), 2);
        Map<String, String> env = new HashMap<>();
        env.put("GRADLE_USER_HOME", gradleHome.toString());
        env.put("MAVEN_REPO_LOCAL", maven.toString());
        String empty = home.resolve("missing").toUri().toString();
        await(start("gradle", empty, root, false, env));
        assertEquals(gradle.toString(), result("gradle").get(0));
        jar(maven.resolve(PATH), 3);
        await(start("maven", empty, root, false, env));
        assertEquals(maven.resolve(PATH).toString(), result("maven").get(0));
        for (String dir : new String[]{"gradle", "maven"}) {
            assertTrue(result(dir).get(1).startsWith(root.toString()));
            assertFalse(Files.exists(home.resolve(dir).resolve("libraries")));
        }
        assertFalse(Files.exists(root.resolve("repository")));
        assertFalse(Files.exists(home.resolve(".taboolib")));

        Path local = home.resolve("instance/libraries").resolve(PATH);
        jar(local, 4);
        Files.write(local.resolveSibling("demo-1.jar.sha1"), PrimitiveIO.getHash(local.toFile()).getBytes(StandardCharsets.US_ASCII));
        await(start("instance", empty, root, true, env));
        assertEquals(local.toString(), result("instance").get(0));
        assertTrue(result("instance").get(1).startsWith(home.resolve("instance/cache/taboolib").toString()));
    }

    @Test
    void 解析含空格的仓库参数和设置文件中的自定义环境变量() throws Exception {
        Path settings = Files.createDirectories(home.resolve(".m2")).resolve("settings.xml");
        String xml = "<settings><localRepository>${env.TEST_CACHE_BASE}/repository</localRepository></settings>";
        Files.write(settings, xml.getBytes(StandardCharsets.UTF_8));
        Path base = home.resolve("settings home");
        Path fromSettings = base.resolve("repository").resolve(PATH);
        Path fromOptions = home.resolve("option repo").resolve(PATH);
        jar(fromSettings, 1);
        jar(fromOptions, 2);
        Map<String, String> env = new HashMap<>();
        env.put("TEST_CACHE_BASE", base.toString());
        String empty = home.resolve("missing").toUri().toString();
        await(start("settings", empty, null, false, env));
        assertEquals(fromSettings.toString(), result("settings").get(0));
        env.put("MAVEN_OPTS", "-Xmx512m -Dmaven.repo.local=\"" + home.resolve("option repo") + "\" -Dfile.encoding=UTF-8");
        await(start("options", empty, null, false, env));
        assertEquals(fromOptions.toString(), result("options").get(0));
    }

    @Test
    void 识别共享只读缓存及构建工具启动参数和全局设置() throws Exception {
        String empty = home.resolve("missing").toUri().toString();
        Path readOnly = home.resolve("read-only");
        Path shared = gradleJar(readOnly);
        await(start("shared", empty, null, false,
                Collections.singletonMap("GRADLE_RO_DEP_CACHE", readOnly.resolve("caches").toString())));
        assertEquals(shared.toString(), result("shared").get(0));
        assertTrue(summary("shared").contains("Gradle 命中 1"));

        Path gradleHome = home.resolve("gradle opts");
        Path gradle = gradleJar(gradleHome);
        await(start("gradle", empty, null, false,
                Collections.singletonMap("GRADLE_OPTS", "-Dgradle.user.home=\"" + gradleHome + "\"")));
        assertEquals(gradle.toString(), result("gradle").get(0));

        Path mavenHome = home.resolve("maven-home");
        Path settings = Files.createDirectories(mavenHome.resolve("conf")).resolve("settings.xml");
        String xml = "<settings><localRepository>${user.home}/global</localRepository></settings>";
        Files.write(settings, xml.getBytes(StandardCharsets.UTF_8));
        Path global = home.resolve("global").resolve(PATH);
        jar(global, 2);
        Map<String, String> env = new HashMap<>();
        env.put("MAVEN_HOME", mavenHome.toString());
        await(start("global-settings", empty, null, false, env));
        assertEquals(global.toString(), result("global-settings").get(0));

        Path repo = home.resolve("from-args");
        jar(repo.resolve(PATH), 3);
        env.put("MAVEN_ARGS", "-B -Dmaven.repo.local=\"" + repo + "\"");
        await(start("args", empty, null, false, env));
        assertEquals(repo.resolve(PATH).toString(), result("args").get(0));
    }

    @Test
    void 旧实例离线升级能直接读取原有依赖且不写回() throws Exception {
        Path original = home.resolve("previous/libraries").resolve(PATH);
        jar(original, 1);
        await(start("previous", home.resolve("missing").toUri().toString(), null, false));
        assertEquals(original.toString(), result("previous").get(0));
        assertEquals("依赖缓存统计（共享模式，单位 JAR） Maven 命中 0，Gradle 命中 0，共享重定位命中 0，远程下载 0", summary("previous"));
        assertTrue(result("previous").get(1).startsWith(home.resolve(".taboolib").toString()));
        try (Stream<Path> files = Files.list(original.getParent())) {
            assertEquals(1, files.count());
        }
    }

    @Test
    void 共享目录的符号链接和真实路径共用同一份缓存() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileStore(home).supportsFileAttributeView("posix"));
        Path root = Files.createDirectory(home.resolve("real")).toRealPath();
        Path alias = Files.createSymbolicLink(home.resolve("alias"), root);
        String empty = home.resolve("missing").toUri().toString();
        jar(home.resolve(".m2/repository").resolve(PATH), 1);
        await(start("link", empty, alias, false));
        await(start("direct", empty, root, false));
        assertTrue(result("link").get(1).startsWith(root.toString()));
        assertEquals(result("link"), result("direct"));
        assertTrue(summary("link").contains("共享重定位命中 0"));
        assertTrue(summary("direct").contains("共享重定位命中 1"));
    }

    @Test
    void 用户目录不可用时回退到实例目录() throws Exception {
        Path instance = home.resolve("fallback");
        Path repo = home.resolve("remote");
        Path source = repo.resolve(PATH);
        jar(source, 1);
        Files.write(repo.resolve(PATH + ".sha1"), PrimitiveIO.getHash(source.toFile()).getBytes(StandardCharsets.US_ASCII));
        await(start("fallback", repo.toUri().toString(), Files.createFile(home.resolve("occupied")), false));
        assertEquals(instance.resolve("libraries").resolve(PATH).toString(), result("fallback").get(0));
        assertEquals("依赖缓存统计（实例模式，单位 JAR） Maven 命中 0，Gradle 命中 0，共享重定位命中 0，远程下载 0", summary("fallback"));
        assertTrue(result("fallback").get(1).startsWith(instance.resolve("cache/taboolib").toString()));
    }

    @Test
    void 多个新实例并发冷启动只下载一次且可切回独立模式() throws Exception {
        Path source = home.resolve("demo-1.jar");
        jar(source, 1);
        byte[] data = Files.readAllBytes(source);
        byte[] digest = PrimitiveIO.getHash(source.toFile()).getBytes(StandardCharsets.US_ASCII);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/" + PATH, exchange -> {
            boolean checksum = exchange.getRequestURI().getPath().endsWith(".sha1");
            if (!checksum) requests.incrementAndGet();
            byte[] bytes = checksum ? digest : data;
            exchange.sendResponseHeaders(200, bytes.length);
            try (java.io.OutputStream body = exchange.getResponseBody()) {
                body.write(bytes);
            }
        });
        server.start();
        Path root = home.resolve("自定义目录");
        String repo = "http://127.0.0.1:" + server.getAddress().getPort();
        List<Process> children = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) children.add(start("server-" + i, repo, root, false));
            for (Process process : children) await(process);
            assertEquals(1, requests.get());
            List<String> shared = result("server-0");
            assertTrue(shared.get(0).startsWith(root.toString()));
            assertTrue(shared.get(1).startsWith(root.toString()));
            int downloaders = 0;
            int hits = 0;
            for (int i = 0; i < 4; i++) {
                String serverName = "server-" + i;
                assertEquals(shared, result(serverName));
                String message = summary(serverName);
                if (message.contains("远程下载 1")) downloaders++;
                if (message.contains("共享重定位命中 1")) hits++;
            }
            assertEquals(1, downloaders);
            assertEquals(3, hits, "只有首个生成重定位包的进程未命中");
            try (Stream<Path> files = Files.walk(root)) {
                assertFalse(files.anyMatch(path -> path.toString().endsWith(".part")));
            }
            jar(home.resolve(".m2/repository").resolve(PATH), 2);
            await(start("isolated", repo, root, true));
            assertEquals(2, requests.get());
            assertEquals("依赖缓存统计（实例模式，单位 JAR） Maven 命中 0，Gradle 命中 0，共享重定位命中 0，远程下载 1", summary("isolated"));
            assertEquals(home.resolve("isolated/libraries").resolve(PATH).toString(), result("isolated").get(0));
            assertTrue(result("isolated").get(1).startsWith(home.resolve("isolated/cache/taboolib").toString()));
        } finally {
            server.stop(0);
            children.forEach(Process::destroyForcibly);
        }
    }

    public static class Probe {
        public static void main(String[] args) throws Exception {
            // 模拟按需引导，配置类由父加载器提供，缓存逻辑由子加载器定义。
            URL[] urls = {PrimitiveLoader.class.getProtectionDomain().getCodeSource().getLocation(),
                    Probe.class.getProtectionDomain().getCodeSource().getLocation()};
            try (IsolatedClassLoader child = new IsolatedClassLoader(urls, Probe.class.getClassLoader())) {
                if (child.loadClass(PrimitiveLoader.class.getName()) == PrimitiveLoader.class
                        || child.loadClass(PrimitiveSettings.class.getName()) != PrimitiveSettings.class
                        || child.loadClass(CacheStatistics.class.getName()) != CacheStatistics.class) {
                    throw new AssertionError("未进入隔离加载路径");
                }
                IsolatedClassLoader.INSTANCE = child;
                child.loadClass(Probe.class.getName()).getMethod("run", String.class).invoke(null, args[0]);
                String line = CacheStatistics.finish();
                CacheStatistics.remote("https://example.invalid/", "late.jar");
                if (line == null || !line.equals(CacheStatistics.snapshot()) || CacheStatistics.finish() != null) {
                    throw new AssertionError("汇总应只生成一次并忽略启动后请求");
                }
                Files.write(new File("summary").toPath(), Collections.singletonList(line));
            }
        }

        public static void run(String repo) throws Throwable {
            File jar = PrimitiveLoader.downloadJar(new String[]{repo}, "org.example", "demo", "1");
            if (jar == null) throw new AssertionError("未能从预期仓库解析测试依赖");
            // 仓库探测不能计为成功注入。模拟自举依赖的重复加载和重定位。
            if (!CacheStatistics.snapshot().contains("Maven 命中 0，Gradle 命中 0")) {
                throw new AssertionError("候选构件不应计入命中");
            }
            PrimitiveLoader.loadFile(jar, true, true, Collections.emptyList(), false);
            File repeated = PrimitiveLoader.downloadJar(new String[]{repo}, "org.example", "demo", "1");
            PrimitiveLoader.loadFile(repeated, true, true, Collections.emptyList(), false);
            List<String[]> rules = Collections.singletonList(new String[]{"a.", "b."});
            File relocated = PrimitiveLoader.relocateJar(jar, rules);
            if (relocated == null || !relocated.equals(PrimitiveLoader.relocateJar(jar, rules))) {
                throw new AssertionError("测试依赖重定位失败");
            }
            try (JarFile result = new JarFile(relocated)) {
                if (result.getEntry("demo.txt") == null || !PrimitiveLoader.cacheMarkerFile(relocated).isFile()) {
                    throw new AssertionError("重定位缓存不完整");
                }
            }
            Files.write(new File("result").toPath(), java.util.Arrays.asList(jar.getAbsolutePath(), relocated.getAbsolutePath()));
        }
    }
}
