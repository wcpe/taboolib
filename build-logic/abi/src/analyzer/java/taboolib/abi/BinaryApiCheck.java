package taboolib.abi;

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
    // 名称和描述符分开保存。仅在输出已有报告和匹配迁移例外时拼接旧格式的差异键。
    record Signature(String name, String descriptor) implements Comparable<Signature> {
        boolean method() { return descriptor.startsWith("("); }

        @Override public int compareTo(Signature other) {
            int order = name.compareTo(other.name);
            return order != 0 ? order : descriptor.compareTo(other.descriptor);
        }

        @Override public String toString() {
            return name + (method() ? "" : ":") + descriptor;
        }
    }

    record Type(int flags, String parent, Set<String> interfaces, Map<Signature, Integer> members) {}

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
        var platforms = new HashSet<String>();
        try (var zip = new ZipInputStream(stream)) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                String path = entry.getName();
                if (prefix.isEmpty() && path.matches("META-INF/libraries/taboolib/[A-Z]+\\.jar")) {
                    String platform = path.substring(path.lastIndexOf('/') + 1, path.length() - 4);
                    if (!platforms.add(platform)) throw new IOException("重复的平台补充包：" + platform);
                    scan(new ByteArrayInputStream(zip.readAllBytes()), types, platform + "/");
                } else if (path.endsWith(".class") && !path.startsWith("META-INF/")) {
                    ClassReader reader = new ClassReader(zip.readAllBytes());
                    String id = prefix + reader.getClassName();
                    if (types.putIfAbsent(id, parse(reader)) != null) {
                        throw new IOException("同一归属下存在重复类型：" + id);
                    }
                }
            }
        }
    }

    private static Type parse(ClassReader reader) {
        String name = reader.getClassName();
        class Reader extends ClassVisitor {
            Reader() { super(Opcodes.ASM9); }
            int flags = reader.getAccess();
            final Map<Signature, Integer> members = new TreeMap<>();
            final Set<Signature> seen = new HashSet<>();

            private void add(String member, String descriptor, int access) {
                var key = new Signature(member, descriptor);
                if (!seen.add(key)) throw new IllegalArgumentException("同一类型中存在重复成员：" + name);
                if (visible(access)) members.put(key, access);
            }

            @Override public void visitInnerClass(String inner, String owner, String simple, int access) {
                if (name.equals(inner)) flags = access;
            }

            @Override public FieldVisitor visitField(int access, String field, String desc, String sig, Object value) {
                add(field, desc, access);
                return null;
            }

            @Override public MethodVisitor visitMethod(int access, String method, String desc, String sig, String[] exceptions) {
                // 桥接方法及 Kotlin 默认参数入口可能已有调用方。
                add(method, desc, access);
                return null;
            }
        }
        var visitor = new Reader();
        reader.accept(visitor, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return new Type(visitor.flags, reader.getSuperName(), Set.of(reader.getInterfaces()), visitor.members);
    }

    private static boolean visible(int flags) {
        return (flags & (ACC_PUBLIC | ACC_PROTECTED)) != 0;
    }

    private static boolean incompatible(int before, int after) {
        return ((before ^ after) & ACC_STATIC) != 0
                || (before & ACC_PUBLIC & ~after) != 0 || ((ACC_FINAL | ACC_ABSTRACT) & after & ~before) != 0;
    }

    /** 非公开和重定位类型只用于解析父链，不自动成为独立的稳定 API。 */
    record Member(String owner, int flags, boolean fromInterface) {
        boolean inheritedByChild(Signature key) {
            return !key.method() || (!key.name().equals("<init>") && !(fromInterface && (flags & ACC_STATIC) != 0));
        }
    }
    record Surface(Map<Signature, Member> members, Set<String> parents, Set<String> unresolved) {}

    static final class Hierarchy {
        final Map<String, Type> declaredTypes;
        final Map<String, Type> dependencies;
        final Map<String, Surface> cache = new HashMap<>();
        final Set<String> visiting = new HashSet<>();

        Hierarchy(Map<String, Type> declaredTypes, Map<String, Type> dependencies) {
            this.declaredTypes = declaredTypes;
            this.dependencies = dependencies;
        }

        String resolve(String prefix, String name) {
            return declaredTypes.containsKey(prefix + name) ? prefix + name : name;
        }

        Surface surface(String id) {
            Surface known = cache.get(id);
            if (known != null) return known;
            if (!visiting.add(id)) throw new IllegalStateException("父类型存在循环");
            Type type = declaredTypes.getOrDefault(id, dependencies.get(id));
            Map<Signature, Member> members = new TreeMap<>();
            Set<String> parents = new HashSet<>();
            Set<String> unresolved = new TreeSet<>();
            if (type == null && id.startsWith("java/")) {
                // 只从 JDK 读取字节码，不初始化待检查的类或调用方的类加载器。
                try (var in = ClassLoader.getPlatformClassLoader().getResourceAsStream(id + ".class")) {
                    if (in != null) type = parse(new ClassReader(in));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
            if (type == null) {
                unresolved.add(id);
            } else {
                String prefix = prefix(id);
                List<String> bases = new ArrayList<>();
                if (type.parent != null && !type.parent.equals("java/lang/Object")) bases.add(type.parent);
                bases.addAll(new TreeSet<>(type.interfaces));
                for (String name : bases) {
                    String base = resolve(prefix, name);
                    Surface inherited = surface(base);
                    parents.add(base);
                    parents.addAll(inherited.parents);
                    unresolved.addAll(inherited.unresolved);
                    inherited.members.forEach((key, value) -> {
                        if (value.inheritedByChild(key)) members.merge(key, value, this::moreSpecific);
                    });
                }
                boolean face = (type.flags & ACC_INTERFACE) != 0;
                type.members.forEach((key, flags) -> members.put(key, new Member(id, flags, face)));
            }
            Surface result = new Surface(members, parents, unresolved);
            visiting.remove(id);
            cache.put(id, result);
            return result;
        }

        private Member moreSpecific(Member a, Member b) {
            if (!a.fromInterface || a.owner.equals(b.owner)) return a;
            if (!b.fromInterface || surface(b.owner).parents.contains(a.owner)) return b;
            if (surface(a.owner).parents.contains(b.owner)) return a;
            return (a.flags & ACC_ABSTRACT) == 0 ? a : b;
        }
    }

    static String prefix(String name) {
        int slash = name.indexOf('/');
        return slash > 0 && name.substring(0, slash).matches("[A-Z]+") ? name.substring(0, slash + 1) : "";
    }

    static boolean apiType(String id, int flags) {
        return visible(flags) && (flags & ACC_SYNTHETIC) == 0 && exported(id.substring(prefix(id).length()));
    }

    static boolean experimental(String id) {
        return id.contains("/experimental/");
    }

    static Set<String> compare(String module, Map<String, Type> old, Map<String, Type> current) {
        return compare(module, new Hierarchy(old, Map.of()), new Hierarchy(current, Map.of()));
    }

    static Set<String> compare(String module, Hierarchy before, Hierarchy after) {
        Set<String> changes = new TreeSet<>();
        before.declaredTypes.forEach((name, previous) -> {
            if (!apiType(name, previous.flags)) return;
            String id = module + " " + name;
            Type next = after.declaredTypes.get(name);
            if (next == null || !apiType(name, next.flags)) {
                changes.add(id + " 删除类型");
                return;
            }
            Surface old = before.surface(name);
            Surface current = after.surface(name);
            if (incompatible(previous.flags, next.flags) || ((previous.flags ^ next.flags) & ACC_INTERFACE) != 0
                    || !Objects.equals(previous.parent, next.parent) || !next.interfaces.containsAll(previous.interfaces)) {
                changes.add(id + " 修改类型契约");
            }
            // 没有成员的标记接口也参与类型转换，不能只比较方法和直接父接口。
            for (String parent : old.parents) {
                if (!current.parents.contains(parent)) {
                    Type declaration = before.declaredTypes.getOrDefault(parent, before.dependencies.get(parent));
                    if (declaration == null || visible(declaration.flags)) changes.add(id + " 丢失父类型 " + parent);
                }
            }
            for (String base : current.unresolved) {
                if (!old.unresolved.contains(base)) changes.add(id + " 新增未解析父类型 " + base);
            }
            old.members.forEach((key, member) -> {
                Member now = current.members.get(key);
                if (now == null) changes.add(id + " 删除成员 " + key);
                else if (incompatible(member.flags, now.flags)) changes.add(id + " 修改成员契约 " + key);
            });
            current.members.forEach((key, member) -> {
                if ((member.flags & ACC_ABSTRACT) != 0 && !old.members.containsKey(key)) {
                    changes.add(id + " 新增抽象方法 " + key);
                }
            });
        });
        return changes;
    }

    /** 跨模块父链只用无歧义的同版定义。Provider 的平台补充包各自独立，不能覆盖其他平台。 */
    static Map<String, Hierarchy> load(Map<String, Path> artifacts) throws IOException {
        Map<String, Map<String, Type>> jars = new TreeMap<>();
        Map<String, Type> shared = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (var entry : artifacts.entrySet()) {
            Map<String, Type> types = read(entry.getValue());
            jars.put(entry.getKey(), types);
            if (!entry.getKey().equals("provider")) {
                types.forEach((name, type) -> {
                    Type other = shared.putIfAbsent(name, type);
                    if (other != null && !other.equals(type)) ambiguous.add(name);
                });
            }
        }
        ambiguous.forEach(shared::remove);
        Map<String, Hierarchy> result = new TreeMap<>();
        // 提供者启动时只能看到自身主包和当前平台的补充包，独立发布的模块不保证在场。
        jars.forEach((name, types) -> result.put(name, new Hierarchy(types, name.equals("provider") ? Map.of() : shared)));
        return result;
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
            boolean experimental = experimental(change.split(" ")[1]);
            if (migration == null && !experimental) ok = false;
            String status = migration != null ? "已确认" : experimental ? "实验接口" : "阻断";
            lines.add("- " + status + " `" + change + "`" + (migration == null ? "" : "，" + migration));
        }
        if (!accepted.isEmpty()) lines.add("- 阻断，存在未匹配的迁移例外，请删除过期条目。");
        return ok && accepted.isEmpty();
    }

    public static void main(String[] args) throws Exception {
        // 构建插件通过 UTF-8 参数文件传入路径，保留原有直接调用入口。
        if (args.length == 1) args = Files.readAllLines(Path.of(args[0])).toArray(String[]::new);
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
        var before = load(old);
        var after = load(current);
        for (var entry : old.entrySet()) {
            String module = entry.getKey();
            if (!current.containsKey(module)) changes.add(module + " * 删除模块");
            else changes.addAll(compare(module, before.get(module), after.get(module)));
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
