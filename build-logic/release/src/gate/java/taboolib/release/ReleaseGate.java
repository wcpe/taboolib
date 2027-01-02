package taboolib.release;

import taboolib.artifacts.Artifacts;
import taboolib.artifacts.Digests;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.ZipFile;

/** 只接受正式候选目录，输出不含本机路径、服务端日志或远端响应正文。 */
final class ReleaseGate {
    static final String GROUP = Artifacts.PREFIX;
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
        return Artifacts.path(name, version);
    }

    static String sha(byte[] bytes) throws Exception {
        return ReleaseReceipt.hash(bytes);
    }

    static String sha(Path file) throws Exception {
        require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS), "缺少验收文件");
        return Digests.hash(file);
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

    static Properties passed(Path file, String binding) throws IOException {
        var proof = props(file);
        require("PASS".equals(proof.getProperty("status"))
                && proof.values().stream().noneMatch(v -> v.toString().startsWith("FAIL ")), "回执中存在失败项");
        String name = file.getFileName().toString();
        if (!name.startsWith("client-")) {
            String stage = name.substring(0, name.length() - ".properties".length()).replace('-', ' ');
            require(stage.equals(proof.getProperty("message")) && binding.equals(proof.getProperty("binding")),
                    "回执的插件、阶段或场景不符");
        }
        return proof;
    }

    static String binding(Candidate c, String platform, String mode, int round, String host) {
        boolean game = GAMES.contains(platform);
        String version = mode.equals("previous") ? c.previous : c.version;
        return ReleaseReceipt.binding(c.id, platform, version, game,
                game && !mode.equals("empty") ? "1.20.1" : null, round, host);
    }

    static void checkRound(Candidate c, Path dir, String platform, String mode, int round) throws Exception {
        boolean game = GAMES.contains(platform);
        boolean player = game && !mode.equals("empty");
        boolean live = player && round == 2;
        String binding = binding(c, platform, mode, round, sha(c.root.resolve("servers/" + platform + ".jar")));
        ReleaseReceipt.verify(dir, binding);
        Properties result = props(dir.resolve("result.properties"));
        require("PASS".equals(result.getProperty("status")) && "0".equals(result.getProperty("exit"))
                && "true".equals(result.getProperty("portReleased")) && "".equals(result.getProperty("failures"))
                && Boolean.toString(live).equals(result.getProperty("liveDisable")), "实机终态未通过");
        for (String role : List.of("Alpha", "Beta")) {
            String name = (game ? "Shared" : "Proxy") + role;
            Properties proof = passed(dir.resolve(name + "-disable.properties"), binding);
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
            passed(dir.resolve(name + "-ready.properties"), binding);
        }
        if (game) passed(dir.resolve("SharedAlpha-done.properties"), binding);
        if (player) {
            for (String stage : List.of("SharedAlpha-join", "SharedBeta-join", "SharedAlpha-quit",
                    live ? "SharedAlpha-peerDisabled" : "SharedBeta-quit", "SharedAlpha-reconnect", "SharedAlpha-rejoin")) {
                passed(dir.resolve(stage + ".properties"), binding);
            }
            for (String stage : List.of("join", "rejoin")) {
                Properties client = passed(dir.resolve("client-" + stage + ".properties"), binding);
                var fields = new ArrayList<>(List.of("status", "sign", "menu"));
                if (stage.equals("join")) fields.addAll(List.of("particle", "scoreboard", "removed", "team", "title", "actionbar"));
                for (String key : fields) require("PASS".equals(client.getProperty(key)), "玩家入服或重连回执缺项");
            }
        }
    }

    static Path checkScene(Candidate c, String platform, String mode) throws Exception {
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
        return home;
    }

    static List<String> modes(String platform) {
        return GAMES.contains(platform) ? List.of("current", "previous", "empty") : List.of("current", "previous");
    }

    static final List<String> PLATFORMS = List.of("paper", "folia", "bungee", "velocity", "afybroker");

    static void verify(Candidate c) throws Exception {
        verifyAttachment(c, c.attachment());
        List<String> failures = new ArrayList<>();
        List<String> receipts = new ArrayList<>();
        for (String platform : PLATFORMS) {
            if (platform.equals("afybroker") && Files.exists(c.root.resolve("runs/afybroker.skip"))) {
                require(!Files.exists(c.root.resolve("servers/afybroker.jar")) && !Files.exists(c.root.resolve("runs/afybroker-current")) && !Files.exists(c.root.resolve("runs/afybroker-previous"))
                        && Files.readString(c.root.resolve("runs/afybroker.skip")).strip().equals("未配置启动包"), "不能跳过已计划的代理场景");
                System.out.println("AfyBroker 未配置启动包，未执行，不计入通过轮次。");
                continue;
            }
            for (String mode : modes(platform)) {
                try {
                    Path home = checkScene(c, platform, mode);
                    for (int round = 1; round <= 2; round++) {
                        Path record = home.resolve("results-" + round + "/candidate.tsv");
                        receipts.add(Files.readAllLines(record).getFirst() + "\t" + sha(record));
                    }
                } catch (Exception ex) {
                    failures.add(platform + "-" + mode + (ex instanceof NoSuchFileException ? " 缺少回执或构件" : " 回执或摘要不符"));
                }
            }
        }
        require(failures.isEmpty(), String.join("，", failures));
        var hosts = servers();
        for (var entry : hosts.entrySet()) {
            require(sha(c.root.resolve("servers/" + entry.getKey() + ".jar")).equals(entry.getValue()), "验收启动包不符");
        }
        validateProof(c, hosts, receipts);
        Files.writeString(c.root.resolve("verified.tsv"), String.join("\n", receipts) + "\n");
        System.out.println("已核对 " + c.files.size() + " 个候选文件及 " + receipts.size() + " 轮实机回执。");
    }

    // 使用检出提交中的固定摘要，清单中不接收工作目录、地址或任意日志文本。
    static Map<String, String> servers() throws IOException {
        Map<String, String> hosts = new LinkedHashMap<>();
        List<String> lines;
        try (var stream = ReleaseGate.class.getResourceAsStream("/servers.tsv")) {
            require(stream != null, "缺少固定启动包清单");
            lines = new BufferedReader(new InputStreamReader(stream, java.nio.charset.StandardCharsets.UTF_8)).lines().toList();
        }
        for (String line : lines) {
            String[] fields = line.split("\t");
            require(fields.length == 4 && fields[2].matches("[0-9a-f]{64}")
                    && hosts.put(fields[0], fields[2]) == null, "固定启动包清单无效");
        }
        require(hosts.keySet().equals(Set.of("paper", "folia", "bungee", "velocity")), "启动包清单缺项");
        String optional = System.getenv("AFYBROKER_SHA256");
        if (optional != null && !optional.isEmpty()) {
            require(optional.matches("[0-9a-f]{64}"), "AfyBroker 摘要无效");
            hosts.put("afybroker", optional);
        }
        return hosts;
    }

    static void validateProof(Candidate c, Map<String, String> hosts, List<String> lines) {
        Set<String> expected = new HashSet<>();
        hosts.forEach((platform, hash) -> {
            for (String mode : modes(platform)) {
                for (int round = 1; round <= 2; round++) expected.add(binding(c, platform, mode, round, hash));
            }
        });
        require(!expected.isEmpty(), "缺少计划内的测试平台");
        Set<String> unique = new HashSet<>();
        for (String row : lines) {
            String[] fields = row.split("\t", -1);
            require(fields.length == 2 && expected.remove(fields[0]) && fields[1].matches("[0-9a-f]{64}")
                    && unique.add(fields[1]), "存在重复、未计划或无效的实机证明");
        }
        require(expected.isEmpty(), "实机证明缺项");
    }

    static void verifyAttachment(Candidate c, Path file) throws Exception {
        require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) > 0
                && sha(file).equals(c.provider()), "提供者附件缺失或摘要不一致，不能确认交付");
    }

    /** 已存在的附件只能复核，不能覆盖错误的交接输入。 */
    static void prepareAttachment(Candidate c) throws Exception {
        if (Files.notExists(c.attachment(), LinkOption.NOFOLLOW_LINKS)) {
            Files.copy(c.root.resolve("repo").resolve(path("provider", c.version) + ".jar"), c.attachment());
        }
        verifyAttachment(c, c.attachment());
    }

    private static Path rehearsalAttachment(Candidate c) {
        return c.root.resolve("attachment").resolve(c.attachment().getFileName());
    }

    static void prepareDelivery(Candidate c) throws Exception {
        Path delivery = c.root.resolve("delivery");
        Path attachment = rehearsalAttachment(c);
        require(Files.notExists(delivery, LinkOption.NOFOLLOW_LINKS)
                && Files.notExists(attachment.getParent(), LinkOption.NOFOLLOW_LINKS),
                "预演输出已存在，请使用新的工作目录");
        Files.createDirectory(delivery);
        Files.createDirectory(attachment.getParent());
        Files.copy(c.attachment(), attachment);
        verifyAttachment(c, attachment);
    }

    static void verifyDelivery(Candidate c) throws Exception {
        Path delivery = c.root.resolve("delivery");
        require(Files.isDirectory(delivery, LinkOption.NOFOLLOW_LINKS)
                && Files.isDirectory(c.root.resolve("attachment"), LinkOption.NOFOLLOW_LINKS), "预演交付目录缺失或无效");
        verifyAttachment(c, rehearsalAttachment(c));
        compare(c, key -> {
            Path file = delivery.resolve(key);
            return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) ? Files.readAllBytes(file) : null;
        }, false);
    }

    /** 发布作业使用独立检出和本地重构的候选，仅接收归档清单与脱敏证明。 */
    static void verifyHandoff(Candidate c, String proofHash, Map<String, String> hosts) throws Exception {
        Path archived = c.root.resolve("approved/manifest.tsv");
        require(sha(archived).equals(c.id), "重建结果与验收前归档的清单不同");
        Path proof = c.root.resolve("approved/verified.tsv");
        require(sha(proof).equals(proofHash), "实机证明传递摘要不符");
        validateProof(c, hosts, Files.readAllLines(proof));
        verifyAttachment(c, c.attachment());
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

    record Reply(int status, byte[] body) {}

    interface Request {
        Reply send() throws IOException, InterruptedException;
    }

    /** 预检的 404 代表空位，回读的 404 可能是短暂的仓库同步延迟。 */
    static byte[] fetch(Request request, boolean preflight, long backoff) throws Exception {
        for (int attempt = 0; attempt < 3; attempt++) {
            if (attempt > 0) Thread.sleep(backoff << (attempt - 1));
            Reply response;
            try {
                response = request.send();
            } catch (IOException ex) {
                continue;
            }
            int status = response.status();
            if (status == 200) return response.body();
            if (status == 404 && preflight) return null;
            if (status != 404 && status != 408 && status != 429 && status < 500) break;
        }
        throw new IOException("仓库不可用或交付文件仍不可见");
    }

    static byte[] fetch(HttpClient client, String path, boolean preflight) throws Exception {
        var request = HttpRequest.newBuilder(RELEASE.resolve(path)).timeout(Duration.ofSeconds(45)).GET().build();
        return fetch(() -> {
            var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            return new Reply(response.statusCode(), response.body());
        }, preflight, 2000);
    }

    public static void main(String[] args) throws Exception {
        try {
            if (args.length == 1) args = Files.readAllLines(Path.of(args[0])).toArray(String[]::new);
            Candidate c = read(Path.of(args[1]), args[2], args[3], args[4]);
            if (args[0].equals("manifest") || args[0].equals("inventory")) {
                if (args[0].equals("inventory")) CandidateComparison.write(c);
                System.out.println("已核对候选清单，SHA-256 为 " + c.id);
                return;
            }
            if (args[0].equals("prepare-attachment")) {
                prepareAttachment(c);
                return;
            }
            if (args[0].equals("attachment")) {
                verifyAttachment(c, c.attachment());
                return;
            }
            if (args[0].equals("verify")) {
                verify(c);
                return;
            }
            verifyHandoff(c, System.getenv("RELEASE_PROOF_SHA256"), servers());
            String expected = System.getenv("RELEASE_PROVIDER_SHA256");
            if (expected != null) require(c.provider().equals(expected), "提供者附件与交接摘要不符");
            switch (args[0]) {
                case "handoff" -> {}
                case "prepare-delivery" -> prepareDelivery(c);
                case "rehearse" -> {
                    verifyDelivery(c);
                    System.out.println("文件仓库逐件回读和提供者附件副本校验通过。");
                }
                case "preflight", "readback" -> {
                    try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
                        boolean preflight = args[0].equals("preflight");
                        compare(c, key -> fetch(client, key, preflight), preflight);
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
