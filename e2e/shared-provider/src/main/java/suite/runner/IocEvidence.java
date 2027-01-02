package suite.runner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Properties;

/** 按实际发生的先后顺序核对两套容器。结果只含固定的插件名、阶段和状态。 */
record IocEvidence(Path directory, String first, int round) {
    static final List<String> PLUGINS = List.of("IocAlpha", "IocBeta");

    IocEvidence {
        if (!PLUGINS.contains(first) || round < 1 || round > 2) throw new IllegalArgumentException("无效的双容器场景");
    }

    private String second() {
        return PLUGINS.get(1 - PLUGINS.indexOf(first));
    }

    String survivor() {
        return round == 1 ? first : second();
    }

    boolean finished() {
        return Files.isRegularFile(directory.resolve("ioc-done")) || Files.exists(directory.resolve("ioc-failed"));
    }

    void verify(int exit, boolean released, Exception failure) throws IOException {
        Path path = directory.resolve("ioc.events");
        var events = Files.isRegularFile(path) ? Files.readAllLines(path) : List.<String>of();
        var checks = new LinkedHashMap<String, Boolean>();
        int expected = 0;
        for (String id : PLUGINS) {
            var stages = new ArrayList<>(List.of("load", "created", "enable", "framework", "condition", "ready", "cross"));
            if (id.equals(survivor())) stages.addAll(List.of("released", "survived"));
            stages.addAll(List.of("disable", "destroyed", "cleared"));
            expected += stages.size();
            int last = -1;
            for (String stage : stages) {
                String event = id + " " + stage;
                int at = events.indexOf(event);
                checks.put(id + "." + stage, at > last && Collections.frequency(events, event) == 1);
                last = Math.max(last, at);
            }
        }
        checks.put("complete", events.size() == expected && Files.isRegularFile(directory.resolve("ioc-done")) &&
                !Files.exists(directory.resolve("ioc-failed")));
        checks.put("loadOrder", ordered(events, first + " load", second() + " load"));
        checks.put("enableOrder", ordered(events, first + " enable", second() + " enable"));
        String stopped = round == 1 ? second() : first;
        // 先进入对方，再回调发起方。内层调用返回后，外层才会记录 cross。
        checks.put("crossOrder", ordered(events, survivor() + " ready", stopped + " cross", survivor() + " cross"));
        checks.put("disableOrder", ordered(events, survivor() + " cross", stopped + " disable",
                stopped + " cleared", survivor() + " released"));
        checks.put("execution", failure == null);
        checks.put("exit", exit == 0);
        checks.put("portReleased", released);
        var failures = checks.keySet().stream().filter(key -> !checks.get(key)).toList();
        var result = new Properties();
        checks.forEach((key, ok) -> result.setProperty(key, ok ? "PASS" : "FAIL"));
        result.setProperty("status", failures.isEmpty() ? "PASS" : "FAIL");
        result.setProperty("first", first);
        result.setProperty("survivor", survivor());
        try (var stream = Files.newOutputStream(directory.resolve("result.properties"))) {
            result.store(stream, null);
        }
        if (!failures.isEmpty()) throw new IllegalStateException("双容器回归失败 " + failures);
    }

    private static boolean ordered(List<String> events, String... stages) {
        int last = -1;
        for (String stage : stages) {
            int at = events.indexOf(stage);
            if (at <= last) return false;
            last = at;
        }
        return true;
    }
}
