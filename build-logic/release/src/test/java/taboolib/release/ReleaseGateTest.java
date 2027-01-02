package taboolib.release;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ReleaseGateTest {
    @TempDir Path root;
    String binding;
    static final String VERSION = "1.2.0", PREVIOUS = "1.1.0", COMMIT = "a".repeat(40);

    ReleaseGate.Candidate stage() throws Exception {
        List<String> rows = new ArrayList<>();
        rows.add(String.join("\t", VERSION, COMMIT, PREVIOUS, "2"));
        for (String name : List.of("common", "provider")) {
            for (String ext : List.of(".pom", ".jar", "-sources.jar")) {
                if (name.equals("provider") && ext.startsWith("-")) continue;
                String relative = ReleaseGate.path(name, VERSION) + ext;
                Path f = root.resolve("repo").resolve(relative);
                Files.createDirectories(f.getParent());
                Files.writeString(f, relative);
                rows.add(ReleaseGate.sha(f) + "\t" + relative);
            }
        }
        Files.write(root.resolve("manifest.tsv"), rows);
        var candidate = ReleaseGate.read(root, VERSION, COMMIT, PREVIOUS);
        Files.copy(root.resolve("repo").resolve(ReleaseGate.path("provider", VERSION) + ".jar"), candidate.attachment());
        return candidate;
    }

    @Test void 缺实机回执和候选被替换均阻断() throws Exception {
        var candidate = stage();
        var failure = assertThrows(IllegalStateException.class, () -> ReleaseGate.verify(candidate));
        assertTrue(failure.getMessage().contains("paper-current"));
        assertTrue(failure.getMessage().contains("folia-previous"));
        assertFalse(failure.getMessage().contains(root.toString()));
        assertThrows(IllegalStateException.class, () -> ReleaseGate.read(root, VERSION, "b".repeat(40), PREVIOUS));
        Files.writeString(root.resolve("repo").resolve(ReleaseGate.path("common", VERSION) + ".jar"), "被替换");
        assertThrows(IllegalStateException.class, () -> ReleaseGate.read(root, VERSION, COMMIT, PREVIOUS));
    }

    @Test void 迁移前的场景标识和封存格式保持不变() throws Exception {
        // 由迁移前的协议实现对同一组固定输入生成。
        String id = ReleaseReceipt.binding("1".repeat(64), "paper", VERSION, true, "1.20.1", 2, "2".repeat(64));
        assertEquals("d52d2a8aaae902160446c885a2a737811d2e8a876600d7d60cd4e29b822a6e84", id);
        Files.writeString(root.resolve("result.properties"), "status=PASS\n");
        ReleaseReceipt.seal(root, id);
        assertEquals("d3f316759dcfdffd3eb900550bceb71e02388c9cf409928accd7562aaf1df422",
                ReleaseGate.sha(root.resolve("candidate.tsv")));
        ReleaseReceipt.verify(root, id);
    }

    @Test void 版本和历史基线必须匹配且不能省略源码包() throws Exception {
        stage();
        assertThrows(IllegalStateException.class, () -> ReleaseGate.read(root, "1.2.1", COMMIT, PREVIOUS));
        assertThrows(IllegalStateException.class, () -> ReleaseGate.read(root, VERSION, COMMIT, "1.0.0"));
        var manifest = root.resolve("manifest.tsv");
        var rows = Files.readAllLines(manifest);
        assertTrue(rows.removeIf(line -> line.endsWith("-sources.jar")));
        Files.write(manifest, rows);
        assertThrows(IllegalStateException.class, () -> ReleaseGate.read(root, VERSION, COMMIT, PREVIOUS));
    }

    @Test void 拒绝覆盖已有版本并逐件检查回读() throws Exception {
        var candidate = stage();
        ReleaseGate.Repository empty = relative -> null;
        ReleaseGate.Repository exact = relative -> Files.readAllBytes(root.resolve("repo").resolve(relative));
        ReleaseGate.compare(candidate, empty, true);
        assertThrows(IllegalStateException.class, () -> ReleaseGate.compare(candidate, exact, true));
        ReleaseGate.compare(candidate, exact, false);
        assertThrows(IllegalStateException.class, () -> ReleaseGate.compare(candidate, empty, false));
        assertThrows(IllegalStateException.class, () -> ReleaseGate.compare(candidate,
                key -> key.endsWith("-sources.jar") ? new byte[]{0} : exact.get(key), false));
        Files.writeString(candidate.attachment(), "其他版本");
        assertThrows(IllegalStateException.class, () -> ReleaseGate.verify(candidate));
    }

    private void record(String name, String... entries) throws IOException {
        Properties props = new Properties();
        props.setProperty("status", "PASS");
        if (name.startsWith("Shared")) {
            props.setProperty("binding", binding);
            props.setProperty("message", name.replace('-', ' '));
        }
        for (String key : entries) props.setProperty(key, "PASS");
        store(name, props);
    }

    private void store(String name, Properties props) throws IOException {
        try (var out = Files.newOutputStream(root.resolve(name + ".properties"))) {
            props.store(out, null);
        }
    }

    @Test void 不能复用旧轮次或缺失消费者回执() throws Exception {
        var c = stage();
        Path server = Files.createDirectories(root.resolve("servers")).resolve("paper.jar");
        Files.writeString(server, "server");
        Files.copy(server, server.resolveSibling("folia.jar"));
        binding = ReleaseGate.binding(c, "paper", "previous", 1, ReleaseGate.sha(server));
        Properties result = new Properties();
        result.putAll(Map.of("status", "PASS", "exit", "0", "portReleased", "true", "liveDisable", "false",
                "failures", "", "SharedAlpha", "7", "SharedBeta", "7"));
        store("result", result);
        for (String name : List.of("SharedAlpha", "SharedBeta")) {
            record(name + "-ready");
            String stop = name + "-disable";
            record(stop, "framework", "peer", "disable", "shutdown", "provider", "standalone", "lateModule");
            var proof = ReleaseGate.props(root.resolve(stop + ".properties"));
            proof.setProperty("providerSha256", c.provider());
            proof.setProperty("platform", "Paper (MC: 1.20.1)");
            store(stop, proof);
        }
        for (String name : List.of("SharedAlpha-join", "SharedBeta-join", "SharedAlpha-quit", "SharedBeta-quit",
                "SharedAlpha-reconnect", "SharedAlpha-rejoin", "SharedAlpha-done")) record(name);
        record("client-join", "sign", "menu", "particle", "scoreboard", "removed", "team", "title", "actionbar");
        record("client-rejoin", "sign", "menu");
        ReleaseReceipt.seal(root, binding);
        ReleaseGate.checkRound(c, root, "paper", "previous", 1);
        assertThrows(IllegalStateException.class, () -> ReleaseGate.checkRound(c, root, "paper", "previous", 2));
        assertThrows(IllegalStateException.class, () -> ReleaseGate.checkRound(c, root, "paper", "current", 1));
        assertThrows(IllegalStateException.class, () -> ReleaseGate.checkRound(c, root, "folia", "previous", 1));

        Path rejoin = root.resolve("SharedAlpha-rejoin.properties");
        byte[] original = Files.readAllBytes(rejoin);
        Files.delete(rejoin);
        assertThrows(IllegalStateException.class, () -> ReleaseGate.checkRound(c, root, "paper", "previous", 1));
        Files.copy(root.resolve("SharedBeta-ready.properties"), rejoin);
        assertThrows(IllegalStateException.class, () -> ReleaseGate.checkRound(c, root, "paper", "previous", 1));
        Files.delete(root.resolve("candidate.tsv"));
        ReleaseReceipt.seal(root, binding);
        assertThrows(IllegalStateException.class, () -> ReleaseGate.checkRound(c, root, "paper", "previous", 1));

        Files.write(rejoin, original);
        String other = ReleaseGate.binding(c, "paper", "current", 1, ReleaseGate.sha(server));
        Files.delete(root.resolve("candidate.tsv"));
        ReleaseReceipt.seal(root, other);
        assertThrows(IllegalStateException.class, () -> ReleaseGate.checkRound(c, root, "paper", "current", 1));
        Files.writeString(server, "different");
        assertThrows(IllegalStateException.class, () -> ReleaseGate.checkRound(c, root, "paper", "current", 1));
    }

    @Test void 发布前空位与回读延迟采用不同策略() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        ReleaseGate.Request retry = () -> switch (attempts.incrementAndGet()) {
            case 1 -> new ReleaseGate.Reply(404, null);
            case 2 -> throw new IOException("暂时无法连接");
            default -> new ReleaseGate.Reply(200, new byte[]{42});
        };
        assertNull(ReleaseGate.fetch(retry, true, 0));
        assertEquals(1, attempts.get());
        attempts.set(0);
        assertArrayEquals(new byte[]{42}, ReleaseGate.fetch(retry, false, 0));
        assertEquals(3, attempts.get());
        for (int status : List.of(404, 429, 503, 403)) {
            attempts.set(0);
            assertThrows(IOException.class, () -> ReleaseGate.fetch(() -> {
                attempts.incrementAndGet();
                return new ReleaseGate.Reply(status, null);
            }, false, 0));
            assertEquals(status == 403 ? 1 : 3, attempts.get());
        }
    }

    @Test void 干净发布作业拒绝其他批次和错配清单() throws Exception {
        var c = stage();
        Path approved = Files.createDirectory(root.resolve("approved"));
        Path manifest = Files.copy(root.resolve("manifest.tsv"), approved.resolve("manifest.tsv"));
        var hosts = Map.of("paper", "a".repeat(64), "velocity", "b".repeat(64));
        var lines = new ArrayList<String>();
        for (String platform : hosts.keySet()) {
            for (String mode : ReleaseGate.modes(platform)) {
                for (int round = 1; round <= 2; round++) {
                    String id = ReleaseGate.binding(c, platform, mode, round, hosts.get(platform));
                    lines.add(id + "\t" + ReleaseGate.sha(id.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                }
            }
        }
        Path file = Files.write(approved.resolve("verified.tsv"), lines);
        String digest = ReleaseGate.sha(file);
        ReleaseGate.verifyHandoff(c, digest, hosts);
        assertThrows(IllegalStateException.class, () -> ReleaseGate.verifyHandoff(c, "0".repeat(64), hosts));
        assertThrows(IllegalStateException.class, () -> ReleaseGate.verifyHandoff(c, digest, Map.of("paper", "b".repeat(64))));
        Files.writeString(manifest, "错误提交");
        assertThrows(IllegalStateException.class, () -> ReleaseGate.verifyHandoff(c, digest, hosts));
        lines.removeLast();
        assertThrows(IllegalStateException.class, () -> ReleaseGate.validateProof(c, hosts, lines));
        lines.add(lines.getFirst());
        assertThrows(IllegalStateException.class, () -> ReleaseGate.validateProof(c, hosts, lines));
    }
}
