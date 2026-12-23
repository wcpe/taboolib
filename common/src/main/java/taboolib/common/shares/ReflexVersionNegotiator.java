package taboolib.common.shares;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reflex 版本协商器：决定本插件的 reflex/analyser 应进入哪个共享命名空间。
 * <p>
 * 规则（与已批准计划 §2.2 一致）：
 * <ol>
 *     <li><b>ABI 分组</b>：对每个候选版本的 jar 计算 {@link AbiFingerprint}，
 *     指纹相同者归为一组——只有同组才可以合并（实测 reflex 1.2.4 与 1.2.5-wcpe.1
 *     的 {@code ClassStructure.getFields()} 描述符不同，跨组合并必抛
 *     {@link NoSuchMethodError}）；</li>
 *     <li><b>组内取最高版本</b>：用 {@link LeafLibraryVersion} 比较器在组内选
 *     最高版本作为目标版本，命名空间以目标版本号为键；</li>
 *     <li><b>跨组共存</b>：不同指纹各自命名空间共存，互不影响。</li>
 * </ol>
 * 协商结果只依赖输入，不持有全局状态，可重入。
 */
public final class ReflexVersionNegotiator {

    /**
     * 协商模式。
     */
    public enum Mode {
        /**
         * ABI 指纹分组 + 组内最高版本（默认）。
         */
        MERGE_BY_ABI,
        /**
         * 只按版本号字符串分组——最保守，跨版本一律不合并。
         */
        SAME_VERSION_ONLY,
        /**
         * 不做跨插件共享（等价关闭共享空间）。
         */
        OFF;

        @NotNull
        public static Mode parse(@Nullable String value) {
            if (value == null) {
                return MERGE_BY_ABI;
            }
            switch (value.trim().toLowerCase()) {
                case "same-version-only":
                    return SAME_VERSION_ONLY;
                case "off":
                    return OFF;
                case "merge-by-abi":
                default:
                    return MERGE_BY_ABI;
            }
        }
    }

    /**
     * 一个候选版本：版本号 + 可计算指纹的 jar 文件。
     */
    public static final class Candidate {

        private final String version;
        private final File jar;

        public Candidate(@NotNull String version, @NotNull File jar) {
            this.version = version;
            this.jar = jar;
        }

        @NotNull
        public String getVersion() {
            return version;
        }

        @NotNull
        public File getJar() {
            return jar;
        }
    }

    /**
     * 协商结果。
     */
    public static final class Result {

        private final String targetVersion;
        private final String namespaceKey;
        private final boolean merged;
        private final String fingerprint;

        Result(String targetVersion, String namespaceKey, boolean merged, @Nullable String fingerprint) {
            this.targetVersion = targetVersion;
            this.namespaceKey = namespaceKey;
            this.merged = merged;
            this.fingerprint = fingerprint;
        }

        /**
         * 目标版本号（组内最高版本；未合并时等于请求版本）。
         */
        @NotNull
        public String getTargetVersion() {
            return targetVersion;
        }

        /**
         * 共享命名空间键（版本号 sanitize 后的形式，如 {@code v1_2_5_wcpe_1}）。
         */
        @NotNull
        public String getNamespaceKey() {
            return namespaceKey;
        }

        /**
         * 是否发生了跨版本合并（目标版本与请求版本不同）。
         */
        public boolean isMerged() {
            return merged;
        }

        /**
         * 所在 ABI 组的指纹；无法计算指纹时为 null（按独立版本处理）。
         */
        @Nullable
        public String getFingerprint() {
            return fingerprint;
        }
    }

    private ReflexVersionNegotiator() {
    }

    /**
     * 把版本号 sanitize 为合法的包名片段：{@code 1.2.5-wcpe.1} → {@code v1_2_5_wcpe_1}。
     * 包名中不允许 {@code -} 与 {@code .}，统一替换为 {@code _}；前缀 {@code v} 防止数字开头。
     */
    @NotNull
    public static String sanitizeVersionKey(@NotNull String version) {
        return "v" + version.replaceAll("[^0-9A-Za-z_]", "_");
    }

    /**
     * 协商本插件应使用的共享命名空间。
     *
     * @param requestedVersion 本插件构建时声明的 reflex 版本
     * @param requestedJar     本插件请求版本的 jar（已下载，用于计算指纹）
     * @param candidates       本地已知的全部候选版本（含请求版本自身）
     * @param mode             协商模式
     * @param packagePrefix    ABI 指纹统计的包前缀（如 {@code org/tabooproject/reflex}）
     * @return 协商结果；{@link Mode#OFF} 时返回 null 表示不共享
     */
    @Nullable
    public static Result negotiate(
            @NotNull String requestedVersion,
            @NotNull File requestedJar,
            @NotNull List<Candidate> candidates,
            @NotNull Mode mode,
            @Nullable String packagePrefix
    ) {
        if (mode == Mode.OFF) {
            return null;
        }
        if (mode == Mode.SAME_VERSION_ONLY) {
            return new Result(requestedVersion, sanitizeVersionKey(requestedVersion), false, null);
        }
        // MERGE_BY_ABI：计算全部候选的指纹，失败的单独成组（不阻断）
        Map<String, String> fingerprintByVersion = new HashMap<>();
        for (Candidate candidate : candidates) {
            fingerprintByVersion.computeIfAbsent(candidate.getVersion(), v -> {
                try {
                    return AbiFingerprint.of(candidate.getJar(), packagePrefix);
                } catch (IOException ex) {
                    return null;
                }
            });
        }
        String requestedFingerprint;
        try {
            requestedFingerprint = AbiFingerprint.of(requestedJar, packagePrefix);
        } catch (IOException ex) {
            // 指纹都算不出来，不做合并，退化为自身版本命名空间
            return new Result(requestedVersion, sanitizeVersionKey(requestedVersion), false, null);
        }
        // 同指纹分组
        List<LeafLibraryVersion> group = new ArrayList<>();
        group.add(LeafLibraryVersion.parse(requestedVersion));
        for (Map.Entry<String, String> entry : fingerprintByVersion.entrySet()) {
            if (entry.getValue() != null && entry.getValue().equals(requestedFingerprint)) {
                group.add(LeafLibraryVersion.parse(entry.getKey()));
            }
        }
        // 去重并选出组内最高版本
        LeafLibraryVersion highest = group.stream()
                .distinct()
                .max(LeafLibraryVersion::compareTo)
                .orElseGet(() -> LeafLibraryVersion.parse(requestedVersion));
        boolean merged = !highest.getRaw().equals(requestedVersion);
        return new Result(highest.getRaw(), sanitizeVersionKey(highest.getRaw()), merged, requestedFingerprint);
    }
}
