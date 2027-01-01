package taboolib.module.metrics;

import kotlin.Unit;
import taboolib.common.LifeCycle;
import taboolib.common.TabooLibContext;
import taboolib.common.platform.Platform;
import taboolib.common.platform.function.AdapterKt;
import taboolib.common.platform.function.ExecutorKt;
import taboolib.common.platform.function.IOKt;
import taboolib.module.configuration.Configuration;
import taboolib.module.configuration.Type;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

public class Metrics implements AutoCloseable {

    private static final String SERVER_ID = "serverUuid";
    private MetricsBase metricsBase;

    /**
     * Creates a new Metrics instance.
     *
     * @param serviceId The id of the service. It can be found at <a
     *                  href="https://bstats.org/what-is-my-plugin-id">What is my plugin id?</a>
     */
    public Metrics(int serviceId, String pluginVersion, Platform runningPlatform) {
        if (Platform.CURRENT != runningPlatform) {
            return;
        }
        String platform;
        switch (runningPlatform) {
            case BUKKIT:
                platform = "bukkit";
                break;
            case BUNGEE:
                platform = "bungeecord";
                break;
            case VELOCITY:
                platform = "velocity";
                break;
            default:
                throw new IllegalStateException("Unsupported");
        }
        Configuration config;
        try {
            config = loadConfig(new File(IOKt.getDataFolder().getParentFile(), "bStats/config.yml"));
        } catch (IOException | RuntimeException ex) {
            IOKt.warning("无法读写 bStats/config.yml，本次不启用统计（" + ex.getClass().getSimpleName() + "）。");
            return;
        }
        if (config == null) {
            return;
        }
        TabooLibContext owner = TabooLibContext.current();
        metricsBase = new MetricsBase(
                platform,
                config.getString(SERVER_ID),
                serviceId,
                true,
                json -> appendPlatformData(json, runningPlatform),
                json -> appendServiceData(json, pluginVersion),
                task -> ExecutorKt.submit(false, false, 0, 0, r -> {
                    task.run();
                    return Unit.INSTANCE;
                }),
                () -> !owner.stopped && owner.currentLifeCycle != LifeCycle.DISABLE,
                (message, error) -> IOKt.warning(message),
                IOKt::info,
                config.getBoolean("logFailedRequests", false),
                config.getBoolean("logSentData", false),
                config.getBoolean("logResponseStatusText", false));
    }

    /** 服主关闭统计时不生成标识、不改写共享配置，也不创建发送任务。 */
    static Configuration loadConfig(File file) throws IOException {
        Configuration config = Configuration.Companion.empty(Type.YAML, false);
        Path path = file.toPath().toAbsolutePath();
        if (Files.notExists(path)) {
            Files.createDirectories(path.getParent());
        } else {
            // 解析失败交给调用方处理，不能把读取失败当作首次安装。
            try (Reader reader = Files.newBufferedReader(path)) {
                config.loadFromReader(reader);
            }
            // YAML 根节点不是键值表时解析器会返回空配置，保留原文件。
            if (config.getKeys(false).isEmpty() && Files.size(path) > 0) {
                throw new IOException("bStats 配置缺少有效的键值");
            }
            if (!config.getBoolean("enabled", true)) {
                return null;
            }
        }
        String id = config.getString(SERVER_ID);
        if (id != null && !id.trim().isEmpty()) {
            return config;
        }
        // 兼容旧模块的 serverUUID，保留旧键供同服尚未升级的插件读取。
        String legacyId = config.getString("serverUUID");
        config.set(SERVER_ID, legacyId == null || legacyId.trim().isEmpty() ? UUID.randomUUID().toString() : legacyId);
        if (!config.contains("enabled")) {
            config.set("enabled", true);
        }
        for (String key : new String[]{"logFailedRequests", "logSentData", "logResponseStatusText"}) {
            if (!config.contains(key)) {
                config.set(key, false);
            }
        }
        config.saveToFile(file);
        return config;
    }

    /**
     * Adds a custom chart.
     *
     * @param chart The chart to add.
     */
    public void addCustomChart(CustomChart chart) {
        if (metricsBase != null) {
            metricsBase.addCustomChart(chart);
        }
    }

    /** 提前关闭当前统计实例。插件停用时也会自动释放。 */
    @Override
    public void close() {
        if (metricsBase != null) {
            metricsBase.close();
        }
    }

    private void appendPlatformData(JsonBuilder builder, Platform platform) {
        builder.appendField("playerAmount", AdapterKt.onlinePlayers().size());
        builder.appendField("javaVersion", System.getProperty("java.version"));
        builder.appendField("osName", System.getProperty("os.name"));
        builder.appendField("osArch", System.getProperty("os.arch"));
        builder.appendField("osVersion", System.getProperty("os.version"));
        builder.appendField("coreCount", Runtime.getRuntime().availableProcessors());
        Map<String, Object> platformData = IOKt.getPlatformData();
        for (Map.Entry<String, Object> entry : platformData.entrySet()) {
            if (entry.getValue() instanceof Integer) {
                builder.appendField(entry.getKey(), (int) entry.getValue());
            } else {
                builder.appendField(entry.getKey(), entry.getValue().toString());
            }
        }
    }

    private void appendServiceData(JsonBuilder builder, String version) {
        builder.appendField("pluginVersion", version);
    }
}