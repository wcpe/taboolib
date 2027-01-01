package taboolib.common;

import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 每份引导器只汇总一次启动期的依赖 JAR。去重只存摘要，输出只含固定文案和数量。 */
public final class CacheStatistics {

    private static final Map<String, Boolean> candidates = new HashMap<>();
    private static final Set<String> maven = new HashSet<>();
    private static final Set<String> gradle = new HashSet<>();
    private static final Set<String> relocations = new HashSet<>();
    private static final Set<String> downloads = new HashSet<>();
    private static int relocationHits;
    private static int remoteDownloads;
    private static String summary;

    private CacheStatistics() {
    }

    private static String key(File file) {
        return PrimitiveIO.getHash(file.toPath().toAbsolutePath().normalize().toString());
    }

    /** 版本协商和解析器可能只探测候选文件，等注入成功后才计数。 */
    public static synchronized void candidate(File file, boolean fromMaven) {
        if (summary == null && file.getName().endsWith(".jar")) {
            candidates.put(key(file), fromMaven);
        }
    }

    public static synchronized void used(File source) {
        if (summary != null || candidates.isEmpty()) return;
        String id = key(source);
        Boolean fromMaven = candidates.remove(id);
        if (fromMaven != null) {
            (fromMaven ? maven : gradle).add(id);
        }
    }

    /** 本次启动自己生成的文件即使被再次读取，也不能算作共享缓存命中。 */
    public static synchronized void relocated(File target, boolean hit) {
        if (summary == null && RuntimeCache.isShared() && relocations.add(key(target)) && hit) {
            relocationHits++;
        }
    }

    /** 仅记录成功取回的远程 JAR。不同源重试同一构件只记一次，不保留仓库地址。 */
    public static synchronized void remote(String repository, String relativePath) {
        if (summary != null || repository == null || relativePath == null || !relativePath.endsWith(".jar")) return;
        if (repository.regionMatches(true, 0, "http://", 0, 7) || repository.regionMatches(true, 0, "https://", 0, 8)) {
            if (downloads.add(PrimitiveIO.getHash(relativePath))) remoteDownloads++;
        }
    }

    /** 引导结束后只保留计数，不再持有去重用的构件摘要。 */
    static synchronized int remoteDownloads() {
        return remoteDownloads;
    }

    public static synchronized String snapshot() {
        if (summary != null) return summary;
        String mode = RuntimeCache.isShared() ? "共享模式" : "实例模式";
        return "依赖缓存统计（" + mode + "，单位 JAR） Maven 命中 " + maven.size()
                + "，Gradle 命中 " + gradle.size() + "，共享重定位命中 " + relocationHits
                + "，远程下载 " + remoteDownloads;
    }

    /** 只有首次完成引导时返回需要打印的消息，后续消费者不再重复输出。 */
    static synchronized String finish() {
        if (summary != null) return null;
        summary = snapshot();
        candidates.clear();
        maven.clear();
        gradle.clear();
        relocations.clear();
        downloads.clear();
        return summary;
    }
}
