import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import javax.tools.ToolProvider;
import java.io.*;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.objectweb.asm.Opcodes.*;

/** 检查实际交付的 JVM 链接面，不把编译目录、源码签名或第三方库当作发布接口。 */
final class BinaryApiCheck {
    record Type(int flags, String parent, Set<String> interfaces, Map<String, Integer> members) {}

    static boolean exported(String name) {
        return (name.startsWith("taboolib/") || name.startsWith("top/wcpe/shared/taboolib/"))
                && !name.startsWith("taboolib/library/") && !name.startsWith("taboolib/kotlin/")
                && !name.startsWith("taboolib/kotlinx/") && !name.contains("/internal/")
                && !name.matches(".*\\$[0-9]+(?:\\$.*)?");
    }

    static Map<String, Type> read(Path jar) throws IOException {
        Map<String, Type> types = new TreeMap<>();
        try (var stream = Files.newInputStream(jar)) {
            scan(stream, types, "");
        }
        return types;
    }

    private static void scan(InputStream stream, Map<String, Type> types, String prefix) throws IOException {
        try (var zip = new ZipInputStream(stream)) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                String path = entry.getName();
                if (prefix.isEmpty() && path.matches("META-INF/libraries/taboolib/[A-Z]+\\.jar")) {
                    String platform = path.substring(path.lastIndexOf('/') + 1, path.length() - 4);
                    scan(new ByteArrayInputStream(zip.readAllBytes()), types, platform + "/");
                } else if (path.endsWith(".class") && exported(path.substring(0, path.length() - 6))) {
                    ClassReader reader = new ClassReader(zip.readAllBytes());
                    String name = reader.getClassName();
                    reader.accept(new ClassVisitor(Opcodes.ASM9) {
                        int flags = reader.getAccess();
                        final Map<String, Integer> members = new TreeMap<>();

                        @Override public void visitInnerClass(String inner, String owner, String simple, int access) {
                            if (name.equals(inner)) flags = access;
                        }

                        @Override public FieldVisitor visitField(int access, String field, String desc, String sig, Object value) {
                            if (visible(access)) members.put(field + ":" + desc, access);
                            return null;
                        }

                        @Override public MethodVisitor visitMethod(int access, String method, String desc, String sig, String[] exceptions) {
                            // 桥接方法及 Kotlin 默认参数入口可能已有调用方。
                            if (visible(access)) members.put(method + desc, access);
                            return null;
                        }

                        @Override public void visitEnd() {
                            if (visible(flags) && (flags & ACC_SYNTHETIC) == 0) {
                                types.put(prefix + name, new Type(flags, reader.getSuperName(), Set.of(reader.getInterfaces()), members));
                            }
                        }
                    }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                }
            }
        }
    }

    private static boolean visible(int flags) {
        return (flags & (ACC_PUBLIC | ACC_PROTECTED)) != 0;
    }

    private static boolean incompatible(int before, int after) {
        return ((before ^ after) & ACC_STATIC) != 0
                || (before & ACC_PUBLIC & ~after) != 0 || ((ACC_FINAL | ACC_ABSTRACT) & after & ~before) != 0;
    }

    static Set<String> compare(String module, Map<String, Type> old, Map<String, Type> current) {
        Set<String> changes = new TreeSet<>();
        old.forEach((name, previous) -> {
            String id = module + " " + name;
            Type next = current.get(name);
            if (next == null) {
                changes.add(id + " 删除类型");
                return;
            }
            if (incompatible(previous.flags, next.flags) || ((previous.flags ^ next.flags) & ACC_INTERFACE) != 0
                    || !Objects.equals(previous.parent, next.parent) || !next.interfaces.containsAll(previous.interfaces)) {
                changes.add(id + " 修改类型契约");
            }
            previous.members.forEach((key, flags) -> {
                Integer now = next.members.get(key);
                if (now == null) changes.add(id + " 删除成员 " + key);
                else if (incompatible(flags, now)) changes.add(id + " 修改成员契约 " + key);
            });
            next.members.forEach((key, flags) -> {
                if ((flags & ACC_ABSTRACT) != 0 && !previous.members.containsKey(key)) {
                    changes.add(id + " 新增抽象方法 " + key);
                }
            });
        });
        return changes;
    }

    static String digest(Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }

    static void verifyBaseline(Path lock, Map<String, Path> old) throws Exception {
        Set<String> expected = new HashSet<>();
        List<String> lines = Files.readAllLines(lock);
        if (lines.isEmpty() || !Integer.toString(lines.size() - 1).equals(lines.getFirst())) {
            throw new IllegalStateException("正式版基线清单缺项，请核对发布构件数量");
        }
        for (String line : lines.subList(1, lines.size())) {
            String[] row = line.split("  ", -1);
            if (row.length != 2 || !expected.add(row[1]) || !old.containsKey(row[1])
                    || !row[0].equals(digest(old.get(row[1])))) {
                throw new IllegalStateException("正式版构件缺失、重复或摘要不符");
            }
        }
        if (!expected.containsAll(Set.of("common", "provider")) || !expected.equals(old.keySet())) {
            throw new IllegalStateException("正式版清单不完整");
        }
    }

    /** 只用旧 common 编译。独立加载器的父级不含测试运行时，运行时只提供候选 Provider。 */
    static void oldClient(Path previous, Path provider, Path dir) throws Exception {
        Files.createDirectories(dir);
        Path output = Files.createTempDirectory(dir, "consumer-");
        Path source = output.resolve("Client.java");
        Files.writeString(source, """
                import taboolib.common.OpenResult;
                public class Client {
                    public static boolean call() {
                        OpenResult value = OpenResult.successful("ok");
                        return value.isSuccessful() && "ok".equals(value.getValue()) && OpenResult.unhandled().isUnhandled();
                    }
                }
                """);
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler.run(null, null, null, "--release", "8", "-Xlint:-options", "-proc:none",
                "-classpath", previous.toString(), source.toString()) != 0) {
            throw new IllegalStateException("旧消费者编译失败");
        }
        try (var loader = new URLClassLoader(new URL[]{output.toUri().toURL(), provider.toUri().toURL()},
                ClassLoader.getPlatformClassLoader())) {
            var origin = loader.loadClass("taboolib.common.OpenResult").getProtectionDomain().getCodeSource();
            if (!Files.isSameFile(Path.of(origin.getLocation().toURI()), provider)) {
                throw new IllegalStateException("运行时未使用候选 Provider");
            }
            if (!Boolean.TRUE.equals(loader.loadClass("Client").getMethod("call").invoke(null))) {
                throw new IllegalStateException("旧消费者调用失败");
            }
        } finally {
            Files.deleteIfExists(output.resolve("Client.class"));
            Files.deleteIfExists(source);
            Files.deleteIfExists(output);
        }
    }

    static boolean report(String baseline, Set<String> changes, List<String> rules, List<String> lines) {
        Map<String, String> accepted = new TreeMap<>();
        for (String rule : rules) {
            if (rule.isBlank() || rule.startsWith("#")) continue;
            String[] parts = rule.split("\\t", -1);
            if (parts.length != 4 || parts[2].isBlank() || parts[3].isBlank()) throw new IllegalArgumentException("迁移例外格式不完整");
            if (parts[0].equals(baseline) && accepted.put(parts[1], parts[2] + "，" + parts[3]) != null) {
                throw new IllegalArgumentException("迁移例外重复");
            }
        }
        boolean ok = true;
        for (String change : changes) {
            String migration = accepted.remove(change);
            boolean experimental = change.split(" ")[1].contains("/experimental/");
            if (migration == null && !experimental) ok = false;
            String status = migration != null ? "已确认" : experimental ? "实验接口" : "阻断";
            lines.add("- " + status + " `" + change + "`" + (migration == null ? "" : "，" + migration));
        }
        if (!accepted.isEmpty()) lines.add("- 阻断，存在未匹配的迁移例外，请删除过期条目。");
        return ok && accepted.isEmpty();
    }

    public static void main(String[] args) throws Exception {
        var old = new TreeMap<String, Path>();
        var current = new TreeMap<String, Path>();
        for (int i = 4; i < args.length; i += 3) {
            var map = args[i].equals("old") ? old : current;
            if (map.put(args[i + 1], Path.of(args[i + 2])) != null) throw new IllegalArgumentException("发布坐标重复");
        }
        verifyBaseline(Path.of(args[1]), old);
        Path file = Path.of(args[3]);
        Files.createDirectories(file.getParent());
        List<String> lines = new ArrayList<>();
        lines.add("## 二进制兼容性检查");
        lines.add("正式版 " + args[0] + "，基线构件 " + old.size() + " 个，候选构件 " + current.size() + " 个。");
        Set<String> changes = new TreeSet<>();
        for (var entry : old.entrySet()) {
            String module = entry.getKey();
            if (!current.containsKey(module)) changes.add(module + " * 删除模块");
            else changes.addAll(compare(module, read(entry.getValue()), read(current.get(module))));
        }
        boolean ok = report(args[0], changes, Files.readAllLines(Path.of(args[2])), lines);
        try {
            oldClient(old.get("common"), current.get("provider"), file.getParent().resolve("old-client"));
            lines.add("旧版编译的消费者直接调用候选 Provider 成功。未触及破坏项的调用方可保留原 JAR，命中破坏项时需迁移并重新编译。");
        } catch (Exception | LinkageError failure) {
            lines.add("旧消费者直接调用失败，阻断发布。");
            ok = false;
        }
        Files.write(file, lines);
        String summary = System.getenv("GITHUB_STEP_SUMMARY");
        if (summary != null) Files.write(Path.of(summary), lines, StandardOpenOption.APPEND);
        if (!ok) {
            lines.forEach(System.err::println);
            throw new IllegalStateException("二进制兼容性检查未通过");
        }
        System.out.println("二进制兼容性检查通过，已记录 " + changes.size() + " 项差异。");
    }
}
