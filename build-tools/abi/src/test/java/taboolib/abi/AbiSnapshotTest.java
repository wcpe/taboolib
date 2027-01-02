package taboolib.abi;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;
import static taboolib.abi.BinaryApiCheck.*;

class AbiSnapshotTest {
    @TempDir Path dir;

    private record FileEntry(String path, byte[] bytes) {}

    private static FileEntry type(String name, int access, String parent, String[] interfaces, Consumer<ClassWriter> body) {
        var writer = new ClassWriter(0);
        writer.visit(V1_8, access, name, null, parent, interfaces);
        body.accept(writer);
        writer.visitEnd();
        return new FileEntry(name + ".class", writer.toByteArray());
    }

    private static FileEntry type(String name, int access) {
        return type(name, access, "java/lang/Object", null, writer -> {});
    }

    private static byte[] jar(FileEntry... entries) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new JarOutputStream(bytes)) {
            for (var entry : entries) {
                out.putNextEntry(new JarEntry(entry.path));
                out.write(entry.bytes);
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private Path write(FileEntry... entries) throws IOException {
        return Files.write(Files.createTempFile(dir, "fixture-", ".jar"), jar(entries));
    }

    private Hierarchy hierarchy(FileEntry... entries) throws IOException {
        return load(Map.of("demo", write(entries))).get("demo");
    }

    private static AbiSnapshot roundTrip(String artifact, String platform, Hierarchy graph) {
        var actual = AbiSnapshot.capture(artifact, platform, graph);
        var encoded = actual.encode();
        var copy = AbiSnapshot.decode(encoded);
        assertEquals(actual, copy);
        assertArrayEquals(encoded, copy.encode());
        return actual;
    }

    @Test void 公开成员保留描述符桥接及默认参数入口() throws IOException {
        var api = type("taboolib/示例", ACC_PUBLIC | ACC_SUPER, "java/lang/Object", null, w -> {
            w.visitMethod(ACC_PRIVATE | ACC_NATIVE, "hidden", "()V", null, null).visitEnd();
            w.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, "COUNT", "I", null, 5).visitEnd();
            w.visitField(ACC_PROTECTED | ACC_VOLATILE, "items", "[Ltaboolib/library/Item;", null, null).visitEnd();
            var bridge = w.visitMethod(ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE, "get", "()Ljava/lang/Object;", null, null);
            bridge.visitCode();
            bridge.visitInsn(ACONST_NULL);
            bridge.visitInsn(ARETURN);
            bridge.visitMaxs(1, 1);
            bridge.visitEnd();
            var defaults = w.visitMethod(ACC_PUBLIC | ACC_STATIC | ACC_SYNTHETIC, "get$default", "(I)I", null, null);
            defaults.visitCode();
            defaults.visitVarInsn(ILOAD, 0);
            defaults.visitInsn(IRETURN);
            defaults.visitMaxs(1, 1);
            defaults.visitEnd();
            var init = w.visitMethod(ACC_PROTECTED, "<init>", "()V", null, null);
            init.visitCode();
            init.visitVarInsn(ALOAD, 0);
            init.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
            init.visitInsn(RETURN);
            init.visitMaxs(1, 1);
            init.visitEnd();
        });
        var snapshot = roundTrip("demo", "main", hierarchy(api));
        assertEquals("""
                abi\t1\ttop.wcpe.taboolib\tdemo\tmain
                type\tstable\ttaboolib/示例\tPUBLIC\tjava/lang/Object
                method\t<init>\t()V\tPROTECTED
                field\tCOUNT\tI\tFINAL,PUBLIC,STATIC
                method\tget\t()Ljava/lang/Object;\tBRIDGE,PUBLIC,SYNTHETIC
                method\tget$default\t(I)I\tPUBLIC,STATIC,SYNTHETIC
                field\titems\t[Ltaboolib/library/Item;\tPROTECTED,VOLATILE
                end\t1
                """, new String(snapshot.encode(), UTF_8));
    }

    @Test void 隐藏父类型只贡献继承成员且来源可追溯() throws IOException {
        var base = type("taboolib/internal/Base", 0, "java/lang/Object", null, w -> {
            var init = w.visitMethod(ACC_PUBLIC, "<init>", "(I)V", null, null);
            init.visitCode();
            init.visitVarInsn(ALOAD, 0);
            init.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
            init.visitInsn(RETURN);
            init.visitMaxs(1, 2);
            init.visitEnd();
            w.visitField(ACC_PROTECTED, "count", "I", null, null).visitEnd();
        });
        var contract = type("taboolib/library/Face", ACC_PUBLIC | ACC_ABSTRACT | ACC_INTERFACE,
                "java/lang/Object", null, w -> {
                    var helper = w.visitMethod(ACC_PUBLIC | ACC_STATIC, "helper", "()V", null, null);
                    helper.visitCode();
                    helper.visitInsn(RETURN);
                    helper.visitMaxs(0, 0);
                    helper.visitEnd();
                    w.visitMethod(ACC_PUBLIC | ACC_ABSTRACT, "read", "()I", null, null).visitEnd();
                });
        var api = type("taboolib/Api", ACC_PUBLIC | ACC_ABSTRACT, "taboolib/internal/Base",
                new String[]{"taboolib/library/Face", "external/Unknown"}, w -> {});
        var graph = load(Map.of("demo", write(api, base), "dependency", write(contract))).get("demo");
        var snapshot = roundTrip("demo", "main", graph);
        assertEquals(Set.of("taboolib/Api"), snapshot.types().keySet());
        var entry = snapshot.types().get("taboolib/Api");
        assertEquals("taboolib/internal/Base", entry.parent());
        assertEquals(Set.of("taboolib/library/Face", "external/Unknown"), entry.interfaces());
        assertEquals(Set.of("external/Unknown"), entry.surface().unresolved());
        assertEquals(Map.of(new Signature("count", "I"), new Member("taboolib/internal/Base", ACC_PROTECTED, false),
                new Signature("read", "()I"), new Member("taboolib/library/Face", ACC_PUBLIC | ACC_ABSTRACT, true)),
                entry.surface().members());
    }

    @Test void 和现有检查器使用同一组入口与实验分类() throws IOException {
        var graph = hierarchy(type("taboolib/Api", ACC_PUBLIC), type("taboolib/experimental/Future", ACC_PUBLIC),
                type("top/wcpe/shared/taboolib/Legacy", ACC_PROTECTED), type("taboolib/Hidden", 0),
                type("taboolib/internal/Private", ACC_PUBLIC), type("taboolib/Api$1", ACC_PUBLIC),
                type("taboolib/Generated", ACC_PUBLIC | ACC_SYNTHETIC), type("third/Api", ACC_PUBLIC),
                type("taboolib/kotlin/Lazy", ACC_PUBLIC), type("taboolib/kotlinx/Job", ACC_PUBLIC));
        var entries = roundTrip("demo", "main", graph).types();
        assertEquals(Set.of("taboolib/Api", "taboolib/experimental/Future", "top/wcpe/shared/taboolib/Legacy"), entries.keySet());
        var deleted = compare("demo", graph, new Hierarchy(Map.of(), Map.of()));
        assertEquals(entries.size(), deleted.size());
        for (var name : entries.keySet()) {
            String change = "demo " + name + " 删除类型";
            assertTrue(deleted.contains(change));
            assertEquals(experimental(name), report("1.0.0", Set.of(change), List.of(), new ArrayList<>()));
        }
        assertTrue(roundTrip("empty", "main", hierarchy()).types().isEmpty());
    }

    private FileEntry implementation(int value) {
        return type("taboolib/Impl", ACC_PUBLIC, "java/lang/Object", null, w -> {
            var code = w.visitMethod(ACC_PUBLIC, "value", "()I", null, null);
            code.visitCode();
            code.visitInsn(value);
            code.visitInsn(IRETURN);
            code.visitMaxs(1, 1);
            code.visitEnd();
        });
    }

    @Test void 调换打包顺序与仅修改方法体不改变快照() throws IOException {
        var other = type("taboolib/Other", ACC_PUBLIC);
        var first = roundTrip("demo", "main", hierarchy(implementation(ICONST_1), other));
        var second = roundTrip("demo", "main", hierarchy(other, implementation(ICONST_2)));
        assertArrayEquals(first.encode(), second.encode());
        assertNotEquals(first, roundTrip("other", "main", hierarchy(implementation(ICONST_1), other)));
    }

    @Test void 公开入口变为合成类时检查器和快照都视为移除() throws IOException {
        var old = hierarchy(type("taboolib/Api", ACC_PUBLIC));
        var current = hierarchy(type("taboolib/Api", ACC_PUBLIC | ACC_SYNTHETIC));
        assertTrue(roundTrip("demo", "main", current).types().isEmpty());
        assertEquals(Set.of("demo taboolib/Api 删除类型"), compare("demo", old, current));
    }

    @Test void 同名类在提供者主包和不同平台分别解析() throws IOException {
        var bukkit = new FileEntry("META-INF/libraries/taboolib/BUKKIT.jar", jar(implementation(ICONST_1)));
        var velocity = new FileEntry("META-INF/libraries/taboolib/VELOCITY.jar", jar(type("taboolib/Impl", ACC_PUBLIC | ACC_FINAL)));
        var graph = load(Map.of("provider", write(velocity, type("taboolib/Impl", ACC_PUBLIC), bukkit))).get("provider");
        var root = roundTrip("provider", "main", graph);
        var first = roundTrip("provider", "BUKKIT", graph);
        var second = roundTrip("provider", "VELOCITY", graph);
        assertTrue(root.types().get("taboolib/Impl").surface().members().isEmpty());
        assertEquals("BUKKIT/taboolib/Impl", first.types().get("taboolib/Impl").surface()
                .members().get(new Signature("value", "()I")).owner());
        assertEquals(ACC_PUBLIC | ACC_FINAL, second.types().get("taboolib/Impl").flags());
    }

    @Test void 同一归属的重复类和重复成员拒绝覆盖() throws IOException {
        var a = implementation(ICONST_1);
        var b = new FileEntry("other.class", type("taboolib/Impl", ACC_PUBLIC).bytes());
        assertThrows(IOException.class, () -> hierarchy(a, b));
        assertThrows(IOException.class, () -> hierarchy(b, a));
        var nested = new FileEntry("META-INF/libraries/taboolib/BUKKIT.jar", jar(a, b));
        assertThrows(IOException.class, () -> hierarchy(nested));
        var broken = type("taboolib/Duplicate", ACC_PUBLIC, "java/lang/Object", null, w -> {
            w.visitField(ACC_PUBLIC, "item", "I", null, null).visitEnd();
            w.visitField(ACC_PROTECTED, "item", "I", null, null).visitEnd();
        });
        assertThrows(IllegalArgumentException.class, () -> hierarchy(broken));
    }

    @Test void 转义保留控制字符和字面量反斜杠() throws IOException {
        String name = "行\t\r\n\\u0009 ";
        var api = type("taboolib/Api", ACC_PUBLIC, "java/lang/Object", null, w ->
                w.visitField(ACC_PUBLIC, name, "I", null, null).visitEnd());
        var snapshot = roundTrip("demo", "main", hierarchy(api));
        assertEquals("field\t行\\u0009\\u000d\\u000a\\u005cu0009\\u0020\tI\tPUBLIC",
                new String(snapshot.encode(), UTF_8).lines().toList().get(2));
    }

    @Test void 重复截断未知版本及非规范输入均拒绝() {
        String header = "abi\t1\ttop.wcpe.taboolib\tdemo\tmain\n";
        String type = "type\tstable\ttaboolib/Api\tPUBLIC\tjava/lang/Object\n";
        String field = "field\tid\tI\tPUBLIC\n";
        String end = "end\t1\n";
        byte[] input = (header + type + field + end).getBytes(UTF_8);
        for (int i = 0; i < input.length; i++) {
            var fragment = Arrays.copyOf(input, i);
            assertThrows(IllegalArgumentException.class, () -> AbiSnapshot.decode(fragment));
        }
        for (String invalid : List.of(header.replace("1", "2") + type + end, header + type + type + "end\t2\n",
                header + type.replace("taboolib/Api", "BUKKIT/taboolib/Api") + end,
                header + type.replace("stable", "experimental") + end,
                header + type + "method\t<init>\t()V\tPUBLIC,STATIC\n" + end,
                header + type + field + field + end, header + type + field + "field\tid\tI\tPROTECTED\n" + end,
                header + type + "other\n" + end, header + type + "interface\t\\u00\n" + end,
                header + type + "field\tx\tI\tUNKNOWN\n" + end, header + type + "method\tf\t()V\tPUBLIC\tclass\tother/Owner\n" + end,
                header + type + field + "field\ta\tJ\tPUBLIC\n" + end, header + type + "end\t2\n",
                header + type + end + end, header + type + end.replace("\n", "\r\n"))) {
            assertThrows(IllegalArgumentException.class, () -> AbiSnapshot.decode(invalid.getBytes(UTF_8)));
        }
        input[header.length() + type.length() + "field\t".length()] = (byte) 0xff;
        assertThrows(IllegalArgumentException.class, () -> AbiSnapshot.decode(input));
    }

    @Test void 不完整的父链及不可能的继承关系不能进入快照() {
        String header = "abi\t1\ttop.wcpe.taboolib\tprovider\tBUKKIT\ntype\tstable\ttaboolib/A\tPUBLIC\t";
        String base = "taboolib/Base\nbase\tBUKKIT/taboolib/Base\n";
        for (String body : List.of("taboolib/Base\n", "taboolib/A\nbase\tBUKKIT/taboolib/A\n",
                "taboolib/Base\nbase\tVELOCITY/taboolib/Base\n", "java/lang/Object\nbase\ttaboolib/Base\n",
                base + "method\t<init>\t()V\tPUBLIC\tclass\tBUKKIT/taboolib/Base\n",
                base + "method\tuse\t()I\tPUBLIC,STATIC\tinterface\tBUKKIT/taboolib/Base\n",
                base + "method\t<init>\t()I\tPUBLIC\n", base + "field\ta/b\tI\tPUBLIC\n",
                base + "field\tx\tV\tPUBLIC\n", base + "method\tx\t(\tPUBLIC\n")) {
            assertThrows(IllegalArgumentException.class, () -> AbiSnapshot.decode((header + body + "end\t1\n").getBytes(UTF_8)));
        }
    }

    @Test void 平台继承优先使用自己的父类且不能借用另一平台的定义() throws IOException {
        var child = type("taboolib/Child", ACC_PUBLIC, "taboolib/Impl", new String[]{"taboolib/Absent"}, w -> {});
        var graph = load(Map.of("provider", write(type("taboolib/Impl", ACC_PUBLIC),
                new FileEntry("META-INF/libraries/taboolib/BUKKIT.jar", jar(child, implementation(ICONST_1))),
                new FileEntry("META-INF/libraries/taboolib/VELOCITY.jar", jar(child, type("taboolib/Absent", ACC_PUBLIC)))))).get("provider");
        var bukkit = roundTrip("provider", "BUKKIT", graph).types().get("taboolib/Child").surface();
        var velocity = roundTrip("provider", "VELOCITY", graph).types().get("taboolib/Child").surface();
        assertEquals(Set.of("taboolib/Absent"), bukkit.unresolved());
        assertEquals("BUKKIT/taboolib/Impl", bukkit.members().get(new Signature("value", "()I")).owner());
        assertEquals(Set.of("taboolib/Impl", "VELOCITY/taboolib/Absent"), velocity.parents());
        assertTrue(velocity.members().isEmpty());
    }

    @Test void 接口与重载声明顺序不影响结果且快照不引用可变缓存() throws IOException {
        var a = type("taboolib/Api", ACC_PUBLIC | ACC_ABSTRACT, "java/lang/Object",
                new String[]{"external/X", "external/Y"}, w -> {
                    w.visitMethod(ACC_PUBLIC | ACC_ABSTRACT, "f", "(I)V", null, null).visitEnd();
                    w.visitMethod(ACC_PUBLIC | ACC_ABSTRACT, "f", "()V", null, null).visitEnd();
                });
        var b = type("taboolib/Api", ACC_PUBLIC | ACC_ABSTRACT, "java/lang/Object",
                new String[]{"external/Y", "external/X"}, w -> {
                    w.visitMethod(ACC_PUBLIC | ACC_ABSTRACT, "f", "()V", null, null).visitEnd();
                    w.visitMethod(ACC_PUBLIC | ACC_ABSTRACT, "f", "(I)V", null, null).visitEnd();
                });
        var graph = hierarchy(a);
        var snapshot = roundTrip("demo", "main", graph);
        graph.surface("taboolib/Api").members().clear();
        assertArrayEquals(snapshot.encode(), roundTrip("demo", "main", hierarchy(b)).encode());
    }
}
