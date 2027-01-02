package suite.runner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** 逐轮核对插件产生的真实回执。未触发的回调也要计为失败。 */
record Evidence(Path directory, boolean proxy, boolean mixed, boolean extended, boolean proxyKether,
                boolean player, boolean live, boolean reload) {
    List<String> plugins() {
        return proxy ? List.of("ProxyAlpha", "ProxyBeta") : List.of("SharedAlpha", "SharedBeta");
    }

    boolean exists(String stage) {
        return Files.isRegularFile(directory.resolve(stage + ".properties"));
    }

    boolean ready() {
        return plugins().stream().allMatch(name -> exists(name + "-ready"));
    }

    /** 结果只含公开的阶段名和数字，错误正文留在隔离工作目录。 */
    void verify(int exit, boolean released, Exception executionFailure) throws IOException {
        Properties result = new Properties();
        List<String> failures = new ArrayList<>();
        List<String> required = new ArrayList<>();
        for (String plugin : plugins()) {
            required.add(plugin + "-ready");
            required.add(plugin + "-disable");
        }
        if (!proxy) required.add("SharedAlpha-done");
        if (reload) {
            required.add("SharedBetaReloaded-active");
            required.add("SharedBetaReloaded-disable");
        }
        if (player) {
            required.addAll(List.of("SharedAlpha-join", "SharedBeta-join", "SharedAlpha-quit",
                    live ? "SharedAlpha-peerDisabled" : "SharedBeta-quit", "SharedAlpha-reconnect",
                    "SharedAlpha-rejoin", "client-join", "client-rejoin"));
        }
        for (String name : required) {
            Properties record = new Properties();
            if (exists(name)) {
                try (var stream = Files.newInputStream(directory.resolve(name + ".properties"))) {
                    record.load(stream);
                }
            }
            if (!"PASS".equals(record.getProperty("status")) ||
                    record.values().stream().anyMatch(v -> v.toString().startsWith("FAIL "))) failures.add(name);
            if (name.startsWith("client-")) {
                for (String key : missingClient(name.equals("client-rejoin"), record)) failures.add(name + "." + key);
            }
            if (name.endsWith("-disable")) {
                String id = name.substring(0, name.length() - "-disable".length());
                for (String key : missing(id, record)) failures.add(id + "." + key);
                long passed = record.values().stream().filter("PASS"::equals).count();
                result.setProperty(id, Long.toString(Math.max(0, passed - 1)));
            }
        }
        if (executionFailure != null) failures.add("场景执行异常");
        if (exit != 0) failures.add("服务端退出码异常");
        if (!released) failures.add("监听端口未释放");
        result.setProperty("status", failures.isEmpty() ? "PASS" : "FAIL");
        result.setProperty("exit", String.valueOf(exit));
        result.setProperty("portReleased", String.valueOf(released));
        result.setProperty("liveDisable", String.valueOf(live));
        result.setProperty("failures", String.join(", ", failures));
        try (var stream = Files.newOutputStream(directory.resolve("result.properties"))) {
            result.store(stream, null);
        }
        if (!failures.isEmpty()) throw new IllegalStateException("共享回归失败 " + failures, executionFailure);
    }

    static List<String> missingClient(boolean returning, Properties record) {
        var expected = returning ? List.of("sign", "menu") :
                List.of("sign", "menu", "particle", "scoreboard", "removed", "team", "title", "actionbar");
        return expected.stream().filter(key -> !"PASS".equals(record.getProperty(key))).toList();
    }

    List<String> missing(String plugin, Properties record) {
        List<String> keys = new ArrayList<>(List.of("load", "enable", "active", "framework", "config", "resource",
                "language", "peer", "disable", "shutdown"));
        if (plugin.equals("SharedBetaReloaded")) {
            return List.of("load", "enable", "active", "reloadScan", "disable", "shutdown").stream()
                    .filter(key -> !"PASS".equals(record.getProperty(key))).toList();
        }
        if (proxy) {
            keys.addAll(List.of("modules", "task", "event", "chain"));
            if (proxyKether) keys.addAll(List.of("ketherBuiltin", "ketherLocale"));
        } else {
            keys.addAll(List.of("configReload", "queuedTask", "periodicOwner", "async", "callbackCounts",
                    "commandCallback", "serverEventOwner", "internalOwner", "lateModule", "provider",
                    "classFinder", "ketherBuiltin", "ketherAction", "ketherPeerAction", "ketherProperty",
                    "ketherWorkspace", "ketherLocale", "packetRegistration", "chainStart", "chainResumed",
                    "chainAsync", "chainGlobal", "chainResult", "ketherSettings", "classLookup"));
            if (mixed) keys.add("standalone");
            boolean alpha = plugin.equals("SharedAlpha");
            if (reload) {
                keys.addAll(List.of("scanOrder", "sameName"));
                if (alpha) keys.addAll(List.of("reloadPeer", "reloadAction", "reloadCleanup"));
            }
            if (alpha) {
                if (mixed) keys.add("independentCleanup");
                if (extended) keys.add("TestIncision");
                keys.addAll(List.of("ketherOverride", "disablePeer", "staleContainer", "unregisterListener",
                        "unregisterCommand", "unregisterKether", "ketherRestored", "watcherSurvived", "afterDisable",
                        "chainCleanup", "unregisterPermission"));
            }
            if (player) {
                keys.addAll(List.of("playerJoin.1", "region.1", "ketherWait.1", "packetHandshake.0",
                        "packetOutbound.0", "packetInbound.0", live && !alpha ? "disabledOnline" : "playerQuit.1"));
                if (alpha) {
                    if (extended) keys.addAll(List.of("TestSimpleAi", "TestDataSerializer"));
                    if (live) keys.add("menuSurvived");
                    keys.addAll(List.of("playerJoin.2", "playerQuit.2", "region.2", "ketherWait.2", "packetHandshake.1",
                            "packetOutbound.1", "packetInbound.1", "signReply", "menuCompleted.1", "menuCompleted.2",
                            "TestNMSPacket", "TestNMSSign", "TestNMSBundle", "TestNMSEntity", "TestNMSItemRaw",
                            "TestNMSMessage", "TestNMSParticle", "TestNMSScoreboard", "TestNMSTag", "TestNMSTranslate",
                            "TestTellrawJson", "TestMinecraftLanguage"));
                }
            }
        }
        keys.removeIf(key -> "PASS".equals(record.getProperty(key)));
        if (!proxy && record.stringPropertyNames().stream()
                .filter(k -> k.startsWith("nms.") && "PASS".equals(record.getProperty(k))).count() < 17) {
            keys.add("NMS 检查未完成");
        }
        return keys;
    }
}
