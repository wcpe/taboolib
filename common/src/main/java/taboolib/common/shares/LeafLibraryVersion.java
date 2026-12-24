package taboolib.common.shares;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 叶子库版本号比较器。
 * <p>
 * 仅用于"同一 ABI 兼容组内"选择最高版本，不承担兼容性判断（兼容性由
 * {@link AbiFingerprint} 决定）。形态样本：
 * {@code 1.2.1}、{@code 1.2.5-wcpe.1}、{@code 1.2.6-c62cfeb}、
 * {@code 6.3.0-wcpe.14}、{@code 6.2.4-wcpe-SNAPSHOT}、{@code 6.3.0-0e3a911}。
 * <p>
 * 规则：
 * <ol>
 *     <li>{@code major.minor.patch} 数字逐段比较，缺失段按 0 处理；</li>
 *     <li>同数字下无后缀 &gt; 有后缀（semver 预发布规则）；</li>
 *     <li>都有后缀时 {@code wcpe.N} 的 N 参与比较，其余后缀按字符串稳定 tie-break。</li>
 * </ol>
 * 该类不持有任何状态，线程安全。
 */
public final class LeafLibraryVersion implements Comparable<LeafLibraryVersion> {

    private static final Pattern VERSION_PATTERN = Pattern.compile(
            "^(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?(?:-([0-9A-Za-z._-]+))?$"
    );
    private static final Pattern WCPE_SUFFIX = Pattern.compile("^wcpe\\.(\\d+)$");

    private final String raw;
    private final long major;
    private final long minor;
    private final long patch;
    @Nullable
    private final String qualifier;

    private LeafLibraryVersion(String raw, long major, long minor, long patch, @Nullable String qualifier) {
        this.raw = raw;
        this.major = major;
        this.minor = minor;
        this.patch = patch;
        this.qualifier = qualifier;
    }

    /**
     * 解析版本号；无法解析时按"全 0 + 原字符串作后缀"处理，保证比较稳定而不是抛错。
     */
    @NotNull
    public static LeafLibraryVersion parse(@NotNull String version) {
        Matcher matcher = VERSION_PATTERN.matcher(version.trim());
        if (!matcher.matches()) {
            return new LeafLibraryVersion(version, 0, 0, 0, version);
        }
        long major = parseLong(matcher.group(1));
        long minor = parseLong(matcher.group(2));
        long patch = parseLong(matcher.group(3));
        return new LeafLibraryVersion(version, major, minor, patch, matcher.group(4));
    }

    private static long parseLong(@Nullable String segment) {
        if (segment == null) {
            return 0;
        }
        try {
            return Long.parseLong(segment);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    @NotNull
    public String getRaw() {
        return raw;
    }

    /**
     * 主版本号（major）。用于「同主版才允许向前兼容」的判定。
     */
    public long getMajor() {
        return major;
    }

    /**
     * 次版本号（minor）。
     */
    public long getMinor() {
        return minor;
    }

    /**
     * 修订号（patch）。
     */
    public long getPatch() {
        return patch;
    }

    @Override
    public int compareTo(@NotNull LeafLibraryVersion other) {
        int cmp = Long.compare(major, other.major);
        if (cmp != 0) return cmp;
        cmp = Long.compare(minor, other.minor);
        if (cmp != 0) return cmp;
        cmp = Long.compare(patch, other.patch);
        if (cmp != 0) return cmp;
        // 同数字：无后缀 > 有后缀
        if (qualifier == null && other.qualifier == null) return 0;
        if (qualifier == null) return 1;
        if (other.qualifier == null) return -1;
        return compareQualifier(qualifier, other.qualifier);
    }

    /**
     * 后缀比较：wcpe.N 的 N 数值优先，其余按分段后的数字/字符串稳定比较。
     */
    private static int compareQualifier(@NotNull String a, @NotNull String b) {
        Matcher ma = WCPE_SUFFIX.matcher(a);
        Matcher mb = WCPE_SUFFIX.matcher(b);
        boolean aWcpe = ma.matches();
        boolean bWcpe = mb.matches();
        // 两者都是 wcpe.N：按 N 数值比较
        if (aWcpe && bWcpe) {
            return Long.compare(parseLong(ma.group(1)), parseLong(mb.group(1)));
        }
        // 一个是 wcpe.N 一个不是：wcpe 视为 fork 修订，约定大于同数字的散列/快照后缀
        if (aWcpe) return 1;
        if (bWcpe) return -1;
        // 都不是：逐段（. 分隔）比较，数字段按数值、其余按字符串
        List<String> pa = splitSegments(a);
        List<String> pb = splitSegments(b);
        int len = Math.max(pa.size(), pb.size());
        for (int i = 0; i < len; i++) {
            if (i >= pa.size()) return -1;
            if (i >= pb.size()) return 1;
            int cmp = compareSegment(pa.get(i), pb.get(i));
            if (cmp != 0) return cmp;
        }
        return 0;
    }

    private static List<String> splitSegments(String qualifier) {
        List<String> out = new ArrayList<>();
        for (String s : qualifier.split("[.]")) {
            out.add(s);
        }
        return out;
    }

    private static int compareSegment(@NotNull String a, @NotNull String b) {
        boolean aNum = isNumeric(a);
        boolean bNum = isNumeric(b);
        if (aNum && bNum) {
            return Long.compare(parseLong(a), parseLong(b));
        }
        // 数字段排在非数字段之前（与 semver 数字标识符小于字母标识符一致）
        if (aNum) return -1;
        if (bNum) return 1;
        return a.compareTo(b);
    }

    private static boolean isNumeric(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) return false;
        }
        return true;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof LeafLibraryVersion)) return false;
        return raw.equals(((LeafLibraryVersion) o).raw);
    }

    @Override
    public int hashCode() {
        return raw.hashCode();
    }

    @Override
    public String toString() {
        return raw;
    }
}
