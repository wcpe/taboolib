package taboolib.release;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** 两端共用相同的封存格式，原始回执不离开实机作业。 */
public final class ReleaseReceipt {
    private ReleaseReceipt() {}

    public static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    public static String binding(String candidate, String platform, String consumer, boolean mixed,
                                 String playerVersion, int round, String serverSha) {
        String fields = String.join("\t", candidate, platform, consumer, mixed ? "mixed" : "proxy",
                playerVersion == null ? "-" : playerVersion, Integer.toString(round), serverSha);
        return hash(fields.getBytes(StandardCharsets.UTF_8));
    }

    private static String snapshot(Path dir, String binding) throws IOException {
        var lines = new ArrayList<String>();
        lines.add(binding);
        try (var paths = Files.list(dir)) {
            for (Path path : paths.filter(p -> p.getFileName().toString().endsWith(".properties")).sorted().toList()) {
                String name = path.getFileName().toString();
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || !name.matches("[A-Za-z0-9.-]+")) {
                    throw new IOException("回执文件无效");
                }
                lines.add(name + "\t" + hash(Files.readAllBytes(path)));
            }
        }
        return String.join("\n", lines) + "\n";
    }

    public static void seal(Path dir, String binding) throws IOException {
        Files.writeString(dir.resolve("candidate.tsv"), snapshot(dir, binding), StandardOpenOption.CREATE_NEW);
    }

    public static void verify(Path dir, String binding) throws IOException {
        if (!Files.readString(dir.resolve("candidate.tsv")).equals(snapshot(dir, binding))) {
            throw new IllegalStateException("回执内容、场景或候选摘要不符");
        }
    }
}
