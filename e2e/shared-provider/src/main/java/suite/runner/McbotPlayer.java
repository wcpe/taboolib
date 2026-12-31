package suite.runner;

import top.wcpe.mc.testkit.bot.mcbot.distribution.McbotBinaryResolver;
import top.wcpe.mc.testkit.bot.mcbot.ipc.McbotClient;
import top.wcpe.mc.testkit.bot.mcbot.ipc.McbotMatch;

import java.io.File;
import java.nio.file.Files;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** 复用 mc-testkit 的发行校验、控制协议、连接代次及真实动作栏回执。每次重连重新建立会话。 */
final class McbotPlayer {
    private static final String VERSION = "v0.35.0";

    static int protocol(String version) {
        return switch (version) {
            case "1.20", "1.20.1" -> 763;
            case "1.21", "1.21.1" -> 767;
            default -> throw new IllegalArgumentException("共享玩家场景仅支持 1.20/1.20.1、1.21/1.21.1");
        };
    }

    static void visit(Evidence evidence, int port, String version, boolean returning, long deadline) throws Exception {
        String stage = returning ? "rejoin" : "join";
        String override = System.getProperty("mcbotBin");
        File executable = McbotBinaryResolver.INSTANCE.resolve(VERSION, override == null ? null : new File(override),
                new File(System.getProperty("botCache")), Boolean.getBoolean("offline"));
        int protocol = protocol(version);
        Process bot = SharedDriver.isolate(new ProcessBuilder(executable.getAbsolutePath(), "-ipc"), evidence.directory())
                .redirectError(evidence.directory().resolve("mcbot-" + stage + ".log").toFile()).start();
        Thread cleanup = new Thread(() -> bot.destroyForcibly(), "shared-mcbot-cleanup");
        Runtime.getRuntime().addShutdownHook(cleanup);
        try (McbotClient client = new McbotClient(bot)) {
            client.negotiate(10_000, VERSION);
            try (ClientPackets packets = new ClientPackets(port, protocol);
                 var session = client.spawn("shared", "SharedTester", packets.address(), protocol, 60_000,
                         true, Set.of("wait_message", "switch_item"))) {
                var stream = client.subscribeMessages(session.getId(), 10_000, false, session);
                client.switchItem(session.getId(), returning ? 2 : 1, 10_000, stream, session);
                if (!returning) {
                    client.waitMessage(stream, new McbotMatch("E2E_ACTION", "action_bar", true), 0, 25_000);
                }
                packets.interact(evidence, returning, deadline);
                client.unsubscribeMessages(stream, 10_000);
                Properties record = packets.receipts();
                if (!returning) record.setProperty("actionbar", "PASS");
                record.setProperty("status", Evidence.missingClient(returning, record).isEmpty() ? "PASS" : "FAIL");
                try (var file = Files.newOutputStream(evidence.directory().resolve("client-" + stage + ".properties"))) {
                    record.store(file, null);
                }
            }
            client.quit(10_000);
            if (!bot.waitFor(10, TimeUnit.SECONDS) || bot.exitValue() != 0) {
                throw new IllegalStateException("mcbot 未正常退出");
            }
        } finally {
            if (bot.isAlive()) bot.destroyForcibly().waitFor();
            Runtime.getRuntime().removeShutdownHook(cleanup);
        }
    }
}
