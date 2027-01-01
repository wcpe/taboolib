import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.ZipFile;

/** 只接受正式候选目录，输出不含本机路径、服务端日志或远端响应正文。 */
final class ReleaseGate {
    static final String GROUP = "top/wcpe/taboolib/";
    static final URI RELEASE = URI.create("https://maven.wcpe.top/repository/maven-tabooproject-release/");
    static final List<String> GAMES = List.of("paper", "folia");

    record Candidate(Path root, String version, String commit, String previous, String id, Map<String,String> files) {
        String provider() {
            return files.get(path("provider", version) + ".jar");
        }
        Path attachment() {
            return root.resolve("TabooLibProvider-" + version + ".jar");
        }
    }

    static String path(String name, String version) {
        return GROUP + name + "/" + version + "/" + name + "-" + version;
    }

    static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    static String sha(Path file) throws Exception {
        require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS), "缺少验收文件");
        return sha(Files.readAllBytes(file));
    }

    static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    static Candidate read(Path root, String version, String commit, String previous) throws Exception {
        Path manifest = root.resolve("manifest.tsv");
        List<String> rows = Files.readAllLines(manifest);
        String[] header = rows.getFirst().split("\\t");
        require(header.length == 4 && version.equals(header[0]) && commit.equals(header[1]) && previous.equals(header[2])
                && commit.matches("[a-f0-9]{40}") && version.matches("[0-9]+\\.[0-9]+\\.[0-9]+(-[0-9A-Za-z.-]+)?")
                && previous.matches("[0-9]+\\.[0-9]+\\.[0-9]+") && !version.equals(previous), "版本或提交不符");
        Map<String,String> files = new TreeMap<>();
        Set<String> modules = new HashSet<>();
        for (String row : rows.subList(1, rows.size())) {
            String[] item = row.split("\\t");
            require(item.length == 2 && item[0].matches("[0-9a-f]{64}") && item[1].startsWith(GROUP), "摘要记录无效");
            String module = item[1].substring(GROUP.length()).split("/")[0];
            require(module.matches("[a-z0-9-]+") && files.put(item[1], item[0]) == null, "发布坐标重复或无效");
            modules.add(module);
        }
        Set<String> expected = new HashSet<>();
        for (String module : modules) {
            String prefix = path(module, version);
            expected.add(prefix + ".pom");
            expected.add(prefix + ".jar");
            if (!module.equals("provider")) expected.add(prefix + "-sources.jar");
        }
        require(modules.containsAll(List.of("common", "provider")) && modules.size() == Integer.parseInt(header[3])
                && files.keySet().equals(expected), "候选清单缺项或存在未声明的构件");
        for (var file : files.entrySet()) {
            require(file.getValue().equals(sha(root.resolve("repo").resolve(file.getKey()))), "候选构件摘要不符");
        }
        return new Candidate(root, version, commit, previous, sha(manifest), Map.copyOf(files));
    }

    static Properties props(Path file) throws IOException {
        var value = new Properties();
        try (var stream = Files.newInputStream(file)) { value.load(stream); }
        return value;
    }

    static Properties metadata(Path file, String name) throws IOException {
        try (var jar = new ZipFile(file.toFile())) {
            var value = new Properties();
            try (var stream = jar.getInputStream(jar.getEntry("META-INF/taboolib/" + name + ".properties"))) {
                value.load(stream);
            }
            return value;
        }
    }

    static Properties passed(Path file) throws IOException {
        var proof = props(file);
        require("PASS".equals(proof.getProperty("status"))
                && proof.values().stream().noneMatch(v -> v.toString().startsWith("FAIL ")), "回执中存在失败项");
        return proof;
    }

    static void checkRound(Candidate c, Path dir, String platform, String mode, int round) throws Exception {
        boolean game = GAMES.contains(platform);
        boolean player = game && !mode.equals("empty");
        boolean live = player && round == 2;
        String consumer = mode.equals("previous") ? c.previous : c.version;
        String binding = String.join("\t", c.id, platform, consumer, game ? "mixed" : "proxy",
                player ? "1.20.1" : "-", Integer.toString(round));
        require(Files.readString(dir.resolve("candidate.tsv")).strip().equals(binding), "回执与候选或轮次不一致");
        Properties result = props(dir.resolve("result.properties"));
        require("PASS".equals(result.getProperty("status")) && "0".equals(result.getProperty("exit"))
                && "true".equals(result.getProperty("portReleased")) && "".equals(result.getProperty("failures"))
                && Boolean.toString(live).equals(result.getProperty("liveDisable")), "实机终态未通过");
        for (String role : List.of("Alpha", "Beta")) {
            String name = (game ? "Shared" : "Proxy") + role;
            Properties proof = passed(dir.resolve(name + "-disable.properties"));
            String host = proof.getProperty("platform", "");
            require(game ? host.contains("(MC: 1.20.1)") && host.contains(platform.equals("folia") ? "Folia" : "Paper")
                    : host.equals(platform.toUpperCase(Locale.ROOT)), "回执平台或协议版本与计划不符");
            long passed = proof.values().stream().filter("PASS"::equals).count() - 1;
            require(passed > 0 && Long.toString(passed).equals(result.getProperty(name))
                    && c.provider().equals(proof.getProperty("providerSha256")), "运行时提供者或有效断言不符");
            var keys = new ArrayList<>(List.of("status", "framework", "peer", "disable", "shutdown"));
            if (game) keys.addAll(List.of("provider", "standalone", "lateModule"));
            if (!game && mode.equals("current")) keys.addAll(List.of("ketherBuiltin", "ketherLocale"));
            for (String key : keys) require("PASS".equals(proof.getProperty(key)), "缺少必要的消费者回执");
            passed(dir.resolve(name + "-ready.properties"));
        }
        if (game) passed(dir.resolve("SharedAlpha-done.properties"));
        if (player) {
            for (String stage : List.of("SharedAlpha-join", "SharedBeta-join", "SharedAlpha-quit",
                    live ? "SharedAlpha-peerDisabled" : "SharedBeta-quit", "SharedAlpha-reconnect", "SharedAlpha-rejoin")) {
                passed(dir.resolve(stage + ".properties"));
            }
            for (String stage : List.of("join", "rejoin")) {
                Properties client = passed(dir.resolve("client-" + stage + ".properties"));
                var fields = new ArrayList<>(List.of("status", "sign", "menu"));
                if (stage.equals("join")) fields.addAll(List.of("particle", "scoreboard", "removed", "team", "title", "actionbar"));
                for (String key : fields) require("PASS".equals(client.getProperty(key)), "玩家入服或重连回执缺项");
            }
        }
    }

    static void checkScene(Candidate c, String platform, String mode) throws Exception {
        Path folder = c.root.resolve("runs/" + platform + "-" + mode);
        Path home;
        try (var entries = Files.list(folder)) {
            List<Path> runs = entries.toList();
            require(runs.size() == 1, "场景缺失或混入旧回执");
            home = runs.getFirst();
        }
        Path plugins = home.resolve("plugins");
        require(sha(plugins.resolve(c.attachment().getFileName())).equals(c.provider()), "服务端插件目录中的候选不符");
        boolean game = GAMES.contains(platform);
        String version = mode.equals("previous") ? c.previous : c.version;
        Set<String> supplements = new HashSet<>();
        for (String plugin : game ? List.of("SharedAlpha", "SharedBeta", "SharedStandalone") : List.of("ProxyAlpha", "ProxyBeta")) {
            Path jar = plugins.resolve(plugin + "-1.0.jar");
            require(version.equals(metadata(jar, "version").getProperty("taboolib")), "消费者编译版本不一致");
            if (!plugin.equals("SharedStandalone")) {
                Collections.addAll(supplements, metadata(jar, "env").getProperty("module").split(","));
            }
        }
        Properties env = metadata(c.attachment(), "env");
        for (String key : List.of("bundled-modules", "bundled-modules." + (game ? "BUKKIT" : platform.toUpperCase(Locale.ROOT)))) {
            supplements.removeAll(Arrays.asList(env.getProperty(key, "").split(",")));
        }
        require(!supplements.isEmpty(), "未实际覆盖共享补全");
        for (String name : supplements) {
            String key = path(name, c.version) + ".jar";
            require(c.files.containsKey(key) && sha(home.resolve("libraries").resolve(key)).equals(c.files.get(key)), "运行期补全构件不符");
        }
        for (int round = 1; round <= 2; round++) checkRound(c, home.resolve("results-" + round), platform, mode, round);
    }

    static void verify(Candidate c) throws Exception {
        require(sha(c.attachment()).equals(c.provider()), "附件与 Maven Provider 不一致");
        List<String> failures = new ArrayList<>();
        int rounds = 0;
        for (String platform : List.of("paper", "folia", "bungee", "velocity", "afybroker")) {
            if (platform.equals("afybroker") && Files.exists(c.root.resolve("runs/afybroker.skip"))) {
                require(!Files.exists(c.root.resolve("afybroker.jar")) && !Files.exists(c.root.resolve("runs/afybroker-current")) && !Files.exists(c.root.resolve("runs/afybroker-previous"))
                        && Files.readString(c.root.resolve("runs/afybroker.skip")).strip().equals("未配置启动包"), "不能跳过已计划的代理场景");
                System.out.println("AfyBroker 未配置启动包，未执行，不计入通过轮次。");
                continue;
            }
            for (String mode : GAMES.contains(platform) ? List.of("current", "previous", "empty") : List.of("current", "previous")) {
                try {
                    checkScene(c, platform, mode);
                    rounds += 2;
                } catch (Exception ex) {
                    failures.add(platform + "-" + mode + (ex instanceof NoSuchFileException ? " 缺少回执或构件" : " 回执或摘要不符"));
                }
            }
        }
        require(failures.isEmpty(), String.join("，", failures));
        System.out.println("已核对 " + c.files.size() + " 个候选文件及 " + rounds + " 轮实机回执。");
    }

    interface Repository {
        byte[] get(String path) throws Exception;
    }

    static void compare(Candidate c, Repository repo, boolean preflight) throws Exception {
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Future<Boolean>> checks = new ArrayList<>();
            for (var file : c.files.entrySet()) {
                checks.add(pool.submit(() -> {
                    byte[] data = repo.get(file.getKey());
                    return preflight ? data == null : data != null && sha(data).equals(file.getValue());
                }));
            }
            for (var check : checks) require(check.get(), preflight ? "目标版本已存在，拒绝覆盖" : "交付构件缺失或摘要不符");
        }
    }

    static byte[] fetch(HttpClient client, String path) throws Exception {
        var request = HttpRequest.newBuilder(RELEASE.resolve(path)).timeout(Duration.ofSeconds(45)).GET().build();
        for (int i = 0; i < 3; i++) {
            var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() == 200) return response.body();
            if (response.statusCode() == 404) return null;
            Thread.sleep(2000L << i);
        }
        throw new IOException("仓库不可用");
    }

    public static void main(String[] args) throws Exception {
        try {
            Candidate c = read(Path.of(args[1]), args[2], args[3], args[4]);
            verify(c);
            switch (args[0]) {
                case "verify" -> {}
                case "rehearse" -> compare(c, key -> Files.readAllBytes(c.root.resolve("delivery").resolve(key)), false);
                case "preflight", "readback" -> {
                    try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
                        compare(c, key -> fetch(client, key), args[0].equals("preflight"));
                    }
                }
                default -> throw new IllegalArgumentException();
            }
        } catch (IllegalStateException ex) {
            System.err.println("发布已阻断：" + ex.getMessage());
            System.exit(1);
        } catch (Exception ex) {
            System.err.println("发布已阻断，请核对候选清单、测试回执和仓库状态。");
            System.exit(1);
        }
    }
}
