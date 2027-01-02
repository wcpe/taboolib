package suite.runner;

import kotlin.Unit;
import taboolib.release.ReleaseReceipt;
import top.wcpe.mc.testkit.provision.ServerJarProvisioner;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;

/** 两轮使用同一份世界、插件数据、依赖缓存，回执和诊断按轮次隔离。 */
public final class SharedDriver {
    static final String LOCAL = "127.0.0.1";
    private static final Map<String, String> STOP = Map.of(
            "paper", "stop", "folia", "stop", "velocity", "shutdown", "bungee", "end", "afybroker", "stop");
    private final String platform = System.getProperty("platform", "paper");
    private final boolean proxy = !Set.of("paper", "folia").contains(platform);
    private final String iocFirst = System.getProperty("iocFirst");
    private final boolean mixed = Boolean.getBoolean("mixed");
    private final String playerVersion = System.getProperty("playerVersion");
    private final Path server;
    private final Path provider = required("providerJar");
    private final Path seed = proxy && System.getProperty("seed") == null ? null : required("seed");
    private final Path home;
    private final int port;
    private final Set<String> modules = new HashSet<>();

    private static Path required(String key) {
        String value = System.getProperty(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("缺少参数 -P" + key);
        return Path.of(value).toAbsolutePath();
    }

    SharedDriver() throws IOException {
        if (iocFirst != null && (!IocEvidence.PLUGINS.contains(iocFirst) || !platform.equals("paper") ||
                playerVersion != null || mixed || System.getProperty("candidateId") != null)) {
            throw new IllegalArgumentException("双容器回归仅支持独立的 Paper 无人服场景");
        }
        if (!STOP.containsKey(platform) || proxy && (mixed || playerVersion != null) ||
                playerVersion == null && Boolean.getBoolean("live")) {
            throw new IllegalArgumentException("请检查平台、混用与玩家模式的组合");
        }
        if (playerVersion != null) McbotPlayer.protocol(playerVersion);
        if (System.getProperty("serverJar") != null) {
            server = required("serverJar");
        } else {
            if (platform.equals("afybroker") || Boolean.getBoolean("offline")) {
                throw new IllegalArgumentException("AfyBroker 或离线运行需要提供 -PserverJar");
            }
            String type = platform.equals("bungee") ? "bungeecord" : platform;
            String version = System.getProperty("serverVersion", playerVersion);
            server = ServerJarProvisioner.Companion.create(required("botCache").toFile(), System::getenv)
                    .resolve(type, version, null, ignored -> Unit.INSTANCE).toPath();
        }
        home = Files.createTempDirectory(Files.createDirectories(required("runRoot")), "run-");
        try (ServerSocket socket = new ServerSocket()) {
            socket.bind(new InetSocketAddress(LOCAL, 0));
            port = socket.getLocalPort();
        }
    }

    private static Properties metadata(Path jar, String file) throws IOException {
        try (ZipFile archive = new ZipFile(jar.toFile())) {
            Properties result = new Properties();
            try (var data = archive.getInputStream(archive.getEntry("META-INF/taboolib/" + file + ".properties"))) {
                result.load(data);
            }
            return result;
        }
    }

    private void copySeed(Path source, Path dest) throws IOException {
        if (Files.isSymbolicLink(source)) throw new IOException("测试种子不允许符号链接");
        if (Files.isDirectory(source)) {
            Files.createDirectories(dest);
            try (var files = Files.list(source)) {
                for (Path path : files.toList()) {
                    // 必须使用待测框架，不能从种子目录带入另一版 TabooLib。
                    if (!path.endsWith("top")) copySeed(path, dest.resolve(path.getFileName()));
                }
            }
        } else if (Files.isRegularFile(source)) {
            Files.copy(source, dest, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void prepare() throws IOException {
        for (String dir : List.of("cache", "plugins", "tmp")) Files.createDirectory(home.resolve(dir));
        if (seed != null) {
            for (String dir : List.of("libraries", "assets")) copySeed(seed.resolve(dir), home.resolve(dir));
        }
        if (!proxy) {
            Files.copy(seed.resolve("eula.txt"), home.resolve("eula.txt"));
            if (Files.isDirectory(seed.resolve("cache"))) {
                try (var files = Files.newDirectoryStream(seed.resolve("cache"), "mojang*.jar")) {
                    for (Path path : files) Files.copy(path, home.resolve("cache").resolve(path.getFileName()));
                }
            }
        }
        var plugins = proxy ? List.of("ProxyAlpha", "ProxyBeta") : List.of("SharedAlpha", "SharedBeta");
        if (iocFirst != null) plugins = IocEvidence.PLUGINS;
        for (String name : plugins) {
            var jar = installPlugin(name);
            modules.addAll(Arrays.asList(metadata(jar, "env").getProperty("module").split(",")));
        }
        if (mixed) installPlugin("SharedStandalone");
        Files.copy(provider, home.resolve("plugins").resolve(provider.getFileName()));
        if (System.getProperty("modules") != null) supplyModules(required("modules"));
        configure();
        if (iocFirst != null) {
            Files.createDirectories(home.resolve("plugins/bStats"));
            Files.writeString(home.resolve("plugins/bStats/config.yml"), "enabled: false\n");
        }
    }

    private Path installPlugin(String name) throws IOException {
        var base = Path.of(System.getProperty("pluginsDir", name.replaceFirst("^Shared", "") + "/build/libs"));
        var jar = base.resolve(name + "-1.0.jar");
        String expected = System.getProperty("expectedFrameworkVersion");
        if (expected != null && !expected.equals(metadata(jar, "version").getProperty("taboolib"))) {
            throw new IllegalStateException(name + " 使用的框架版本不符合本次构建");
        }
        return Files.copy(jar, home.resolve("plugins").resolve(jar.getFileName()));
    }

    private void supplyModules(Path source) throws IOException {
        String version = metadata(provider, "version").getProperty("taboolib");
        String target = proxy ? platform.toUpperCase(Locale.ROOT) : "BUKKIT";
        var env = metadata(provider, "env");
        var missing = new HashSet<>(modules);
        for (String key : List.of("bundled-modules", "bundled-modules." + target)) {
            missing.removeAll(Arrays.asList(env.getProperty(key, "").split(",")));
        }
        for (String module : missing) {
            if (!module.matches("[A-Za-z][A-Za-z0-9-]*") || !version.matches("[0-9][A-Za-z0-9.-]*")) {
                throw new IOException("无效的框架模块或版本");
            }
            String filename = module + "-" + version + ".jar";
            Path relative = Path.of("top/wcpe/taboolib", module, version, filename);
            Path jar = source.resolve(relative);
            if (Files.isDirectory(source.resolve("module"))) {
                try (var files = Files.find(source.resolve("module"), 9,
                        (path, attr) -> attr.isRegularFile() && path.endsWith(Path.of("build/libs", filename)))) {
                    jar = files.findFirst().orElseThrow(() -> new IOException("尚未构建补全模块 " + module));
                }
            }
            Path dest = home.resolve("libraries").resolve(relative);
            Files.createDirectories(dest.getParent());
            Files.copy(jar, dest);
        }
    }

    private void configure() throws IOException {
        String bind = LOCAL + ":" + port;
        switch (platform) {
            case "velocity" -> {
                try (var zip = new ZipFile(server.toFile());
                     var config = zip.getInputStream(zip.getEntry("default-velocity.toml"))) {
                    String template = new String(config.readAllBytes(), StandardCharsets.UTF_8);
                    String changed = template.replaceFirst("(?m)^bind\\s*=.*$", "bind = \"" + bind + "\"");
                    if (changed.equals(template)) throw new IOException("无法指定 Velocity 的回环监听地址");
                    Files.writeString(home.resolve("velocity.toml"), changed);
                }
            }
            case "bungee" -> {
                Files.writeString(home.resolve("modules.yml"), "modules: []\n");
                Files.writeString(home.resolve("config.yml"), """
                        online_mode: true
                        listeners:
                          - host: %s
                            motd: 本地测试
                            max_players: 1
                            query_enabled: false
                            forced_hosts: {}
                            priorities: [lobby]
                        servers:
                          lobby:
                            address: 127.0.0.1:49999
                            restricted: false
                        """.formatted(bind));
            }
            case "afybroker" -> { /* 随启动命令设置回环地址 */ }
            default -> {
                Files.writeString(home.resolve("server.properties"), """
                        server-ip=127.0.0.1
                        server-port=%d
                        max-players=8
                        enable-query=false
                        enable-rcon=false
                        online-mode=%s
                        enforce-secure-profile=false
                        network-compression-threshold=-1
                        view-distance=3
                        simulation-distance=3
                        difficulty=peaceful
                        spawn-monsters=false
                        generate-structures=false
                        level-type=minecraft:flat
                        generator-settings={"layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:stone","height":2},{"block":"minecraft:grass_block","height":1}],"biome":"minecraft:plains"}
                        """.formatted(port, playerVersion == null));
                Files.writeString(home.resolve("bukkit.yml"), "settings:\n  allow-end: false\n  connection-throttle: 0\n");
                if (platform.equals("folia")) copySeed(Path.of("../templates/folia/config"), home.resolve("config"));
            }
        }
    }

    // 仅传递启动所必需的进程环境，不把构建凭据、用户级缓存或 JVM 注入参数交给测试服和机器人。
    static ProcessBuilder isolate(ProcessBuilder process, Path work) {
        var env = process.environment();
        env.keySet().removeIf(key -> !key.equalsIgnoreCase("PATH") && !key.equalsIgnoreCase("SystemRoot")
                && !key.equals("LANG") && !key.startsWith("LC_"));
        env.put("HOME", work.toString());
        env.put("USERPROFILE", work.toString());
        return process.directory(work.toFile());
    }

    private String binding(int round) throws IOException {
        if (System.getProperty("candidateId") == null) return null;
        String sha = ReleaseReceipt.hash(Files.readAllBytes(server));
        if (!sha.equals(System.getProperty("serverSha"))) throw new IOException("启动包摘要与固定版本不符");
        return ReleaseReceipt.binding(System.getProperty("candidateId"), platform,
                System.getProperty("expectedFrameworkVersion"), mixed, playerVersion, round, sha);
    }

    private Process start(Evidence evidence, String binding, IocEvidence ioc) throws IOException {
        var command = new ProcessBuilder(System.getProperty("serverJava",
                Path.of(System.getProperty("java.home"), "bin/java").toString()),
                "-Xms256m", "-Xmx1800m", "-XX:ActiveProcessorCount=3", "-Dfile.encoding=UTF-8", "-Duser.language=zh", "-Duser.country=CN",
                "-Duser.home=" + home, "-Djava.io.tmpdir=" + home.resolve("tmp"), "-Dio.netty.eventLoopThreads=2", "-Dterminal.jline=false",
                "-Dterminal.ansi=false", "-Dshared.test.results=" + evidence.directory(), "-Dshared.test.mixed=" + mixed,
                "-Dshared.test.live=" + evidence.live(), "-Dshared.test.player=" + evidence.player(),
                "-Dshared.test.platform=" + platform.toUpperCase(Locale.ROOT),
                "-Dtaboolib.cache.mode=instance", "-jar", server.toString());
        if (binding != null) command.command().add(1, "-Dshared.test.candidate=" + binding);
        if (ioc != null) command.command().add(1, "-Dshared.test.survivor=" + ioc.survivor());
        isolate(command, home);
        if (!proxy) {
            command.command().add("--nogui");
            command.environment().put("MC_TESTKIT_E2E_RESULT_FILE", evidence.directory().resolve("result.properties").toString());
        } else if (platform.equals("afybroker")) {
            command.environment().put("AFYBROKER_HOST", LOCAL);
            command.environment().put("AFYBROKER_PORT", Integer.toString(port));
        }
        return command.redirectErrorStream(true)
                .redirectOutput(evidence.directory().resolve("console.log").toFile()).start();
    }

    private void stop(Process child) throws InterruptedException {
        if (child.isAlive()) {
            try (var stdin = child.getOutputStream()) {
                stdin.write((STOP.get(platform) + "\n").getBytes(StandardCharsets.UTF_8));
                stdin.flush();
            } catch (IOException ignored) { /* 子进程可能已自行结束，随后仍核对退出码。 */ }
        }
        if (!child.waitFor(80, TimeUnit.SECONDS)) {
            child.destroy();
            if (!child.waitFor(15, TimeUnit.SECONDS)) child.destroyForcibly().waitFor();
            throw new IllegalStateException("服务端未能正常停止");
        }
    }

    private boolean released() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(LOCAL, port), 1000);
            return false;
        } catch (IOException closed) {
            return true;
        }
    }

    private void run(int round) throws Exception {
        Evidence evidence = new Evidence(Files.createDirectory(home.resolve("results-" + round)), proxy, mixed,
                modules.contains("bukkit-nms-ai"), modules.contains("minecraft-kether"), playerVersion != null,
                playerVersion != null && (round == 2 || Boolean.getBoolean("live")));
        System.out.printf("共享回归 %s 第 %d 轮，记录目录 %s%n", platform, round, home.getFileName());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(Long.getLong("timeout", 420));
        String binding = binding(round);
        var ioc = iocFirst == null ? null : new IocEvidence(evidence.directory(), iocFirst, round);
        Process child = start(evidence, binding, ioc);
        Thread cleanup = new Thread(() -> child.destroyForcibly(), "shared-server-cleanup");
        Runtime.getRuntime().addShutdownHook(cleanup);
        Exception executionFailure = null;
        try {
            boolean joined = false;
            boolean rejoined = false;
            while (child.isAlive()) {
                if (ioc != null) {
                    if (ioc.finished()) break;
                } else if (proxy ? evidence.ready() : evidence.exists("SharedAlpha-done")) {
                    break;
                }
                if (System.nanoTime() >= deadline) throw new IllegalStateException("等待共享插件回执超时");
                if (playerVersion != null && !joined && evidence.ready()) {
                    McbotPlayer.visit(evidence, port, playerVersion, false, deadline);
                    joined = true;
                }
                if (joined && !rejoined && evidence.exists("SharedAlpha-reconnect")) {
                    McbotPlayer.visit(evidence, port, playerVersion, true, deadline);
                    rejoined = true;
                }
                Thread.sleep(200);
            }
        } catch (Exception e) {
            executionFailure = e;
        } finally {
            try {
                stop(child);
            } finally {
                if (child.isAlive()) child.destroyForcibly();
                Runtime.getRuntime().removeShutdownHook(cleanup);
            }
        }
        if (ioc == null) evidence.verify(child.exitValue(), released(), executionFailure);
        else ioc.verify(child.exitValue(), released(), executionFailure);
        if (binding != null) ReleaseReceipt.seal(evidence.directory(), binding);
        System.out.printf("共享回归 %s 第 %d 轮通过%n", platform, round);
    }

    public static void main(String[] args) throws Exception {
        int rounds = Integer.parseInt(System.getProperty("rounds", "2"));
        if (rounds != 1 && rounds != 2) throw new IllegalArgumentException("只支持一轮或两轮");
        SharedDriver driver = new SharedDriver();
        if (driver.iocFirst != null && rounds != 2) throw new IllegalArgumentException("双容器回归必须完整重启");
        driver.prepare();
        for (int round = 1; round <= rounds; round++) driver.run(round);
    }
}
