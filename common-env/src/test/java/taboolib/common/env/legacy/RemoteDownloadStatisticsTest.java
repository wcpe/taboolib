package taboolib.common.env.legacy;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import taboolib.common.CacheStatistics;
import taboolib.common.PrimitiveIO;
import taboolib.common.env.DependencyScope;
import taboolib.common.env.aether.AetherResolver;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

@Isolated
class RemoteDownloadStatisticsTest {

    @TempDir
    File root;
    private HttpServer server;
    private String repository;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        repository = "http://127.0.0.1:" + server.getAddress().getPort() + "/" + root.getName();
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void serve(String path, byte[] content) {
        server.createContext("/" + root.getName() + "/" + path, exchange -> {
            exchange.sendResponseHeaders(200, content.length);
            try (OutputStream stream = exchange.getResponseBody()) {
                stream.write(content);
            }
        });
    }

    private Dependency publish(String name, boolean valid) throws IOException {
        Dependency dep = new Dependency("stats." + root.getName(), name, "1", DependencyScope.RUNTIME);
        File jar = dep.findFile(root, "jar");
        Files.createDirectories(jar.getParentFile().toPath());
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar.toPath()))) {
            out.putNextEntry(new JarEntry("sample"));
            out.write(1);
        }
        File pom = dep.findFile(root, "pom");
        String xml = "<project><modelVersion>4.0.0</modelVersion><groupId>" + dep.getGroupId()
                + "</groupId><artifactId>" + name + "</artifactId><version>1</version></project>";
        Files.write(pom.toPath(), xml.getBytes(StandardCharsets.UTF_8));
        for (String ext : new String[]{"jar", "pom"}) {
            File file = dep.findFile(root, ext);
            String hash = !valid && ext.equals("jar") ? PrimitiveIO.getHash("损坏") : PrimitiveIO.getHash(file);
            byte[] checksum = hash.getBytes(StandardCharsets.US_ASCII);
            Files.write(dep.findFile(root, ext + ".sha1").toPath(), checksum);
            serve(dep.path(ext), Files.readAllBytes(file.toPath()));
            serve(dep.path(ext + ".sha1"), checksum);
        }
        return dep;
    }

    private int downloads() {
        String message = CacheStatistics.snapshot();
        assertFalse(message.contains(root.getName()));
        assertFalse(message.contains("127.0.0.1"));
        Matcher count = Pattern.compile("远程下载 (\\d+)").matcher(message);
        assertTrue(count.find());
        return Integer.parseInt(count.group(1));
    }

    @Test
    void 解析器只统计通过校验的远程构件且不计传递描述文件和本地复用() throws IOException {
        AetherResolver resolver = new AetherResolver(repository);
        Dependency broken = publish("broken", false);
        Dependency valid = publish("valid", true);
        int before = downloads();
        assertThrows(RuntimeException.class, () -> resolver.resolve(broken.toString(), Collections.emptyList(), false, true));
        assertEquals(before, downloads());
        assertEquals(1, resolver.resolve(valid.toString(), Collections.singletonList(DependencyScope.RUNTIME), true, true).size());
        assertEquals(before + 1, downloads());
        resolver.resolve(valid.toString(), Collections.emptyList(), false, true);
        assertEquals(before + 1, downloads());
    }

    @Test
    void 旧版下载器的共享与实例路径均排除校验失败和本地仓库() throws IOException {
        Repository repo = new Repository(repository);
        Dependency broken = publish("broken", false);
        Dependency valid = publish("valid", true);
        int before = downloads();
        assertThrows(IOException.class, () -> repo.resolve(broken, "jar"));
        repo.downloadFile(broken, new File(root, "broken.jar"));
        new Repository(root.toURI().toString()).resolve(valid, "jar");
        repo.resolve(valid, "pom");
        assertEquals(before, downloads());
        repo.resolve(valid, "jar");
        repo.resolve(valid, "jar");
        assertEquals(before + 1, downloads());
        repo.downloadFile(publish("instance", true), new File(root, "instance.jar"));
        assertEquals(before + 2, downloads());
    }
}
