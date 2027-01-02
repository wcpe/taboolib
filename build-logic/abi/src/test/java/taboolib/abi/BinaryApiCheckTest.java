package taboolib.abi;

import taboolib.abi.BinaryApiCheck.Signature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class BinaryApiCheckTest {
    @TempDir Path dir;

    private Map<String, BinaryApiCheck.Type> sample(boolean iface, int value, String... methods) throws IOException {
        var file = Files.createTempFile(dir, "sample", ".jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(file))) {
            var type = new ClassWriter(0);
            type.visit(V1_8, ACC_PUBLIC | (iface ? ACC_INTERFACE | ACC_ABSTRACT : ACC_SUPER),
                    "taboolib/Example", null, "java/lang/Object", null);
            for (String signature : methods) {
                int split = signature.indexOf('(');
                var method = type.visitMethod(ACC_PUBLIC | (iface ? ACC_ABSTRACT : 0), signature.substring(0, split),
                        signature.substring(split), null, null);
                if (!iface) {
                    method.visitCode();
                    method.visitInsn(value == 1 ? ICONST_1 : ICONST_2);
                    method.visitInsn(IRETURN);
                    method.visitMaxs(1, 2);
                }
                method.visitEnd();
            }
            type.visitEnd();
            jar.putNextEntry(new JarEntry("taboolib/Example.class"));
            jar.write(type.toByteArray());
        }
        return BinaryApiCheck.read(file);
    }

    @Test void 删除类型和方法以及变更参数描述符均阻断() throws Exception {
        var old = sample(false, 1, "read()I");
        assertEquals(Set.of("demo taboolib/Example 删除类型"), BinaryApiCheck.compare("demo", old, Map.of()));
        for (var next : List.of(sample(false, 1), sample(false, 1, "read(I)I"))) {
            assertEquals(Set.of("demo taboolib/Example 删除成员 read()I"), BinaryApiCheck.compare("demo", old, next));
        }
    }

    @Test void 接口新增抽象方法阻断而兼容新增和实现变化通过() throws Exception {
        var before = sample(true, 1, "read()I");
        var after = sample(true, 1, "read()I", "other()I");
        assertEquals(Set.of("demo taboolib/Example 新增抽象方法 other()I"), BinaryApiCheck.compare("demo", before, after));
        var old = sample(false, 1, "read()I");
        assertTrue(BinaryApiCheck.compare("demo", old, sample(false, 2, "read()I")).isEmpty());
        assertTrue(BinaryApiCheck.compare("demo", old, sample(false, 1, "read()I", "other()I")).isEmpty());
    }

    @Test void 例外只匹配指定版本和精确变化() {
        var key = "demo taboolib/Example 删除类型";
        var rules = List.of("1.0.0\t" + key + "\t旧调用方\t改用新接口");
        assertFalse(BinaryApiCheck.report("1.0.1", Set.of(key), rules, new ArrayList<>()));
        assertFalse(BinaryApiCheck.report("1.0.0", Set.of(key, key + "2"), rules, new ArrayList<>()));
        assertTrue(BinaryApiCheck.report("1.0.0", Set.of(key), rules, new ArrayList<>()));
        assertFalse(BinaryApiCheck.report("1.0.0", Set.of(), rules, new ArrayList<>()));
        assertTrue(BinaryApiCheck.report("1.0.0", Set.of("demo taboolib/experimental/X 删除类型"), List.of(), new ArrayList<>()));
    }

    @Test void 缺少普通模块时即使下载清单同步缩小也要失败() throws Exception {
        Path file = Files.writeString(dir.resolve("artifact"), "demo");
        String hash = BinaryApiCheck.digest(file);
        Path lock = Files.writeString(dir.resolve("manifest"), "3\n" + hash + "  common\n" + hash + "  provider\n");
        assertThrows(IllegalStateException.class, () -> BinaryApiCheck.verifyBaseline(lock, Map.of("common", file, "provider", file)));
    }

    @Test void 基线不存在或摘要不符时拒绝继续() throws Exception {
        Path lock = dir.resolve("manifest");
        assertThrows(IOException.class, () -> BinaryApiCheck.verifyBaseline(lock, Map.of()));
        Files.writeString(lock, "1\n" + "0".repeat(64) + "  common\n");
        assertThrows(IllegalStateException.class, () -> BinaryApiCheck.verifyBaseline(lock, Map.of()));
        assertThrows(IllegalStateException.class, () -> BinaryApiCheck.verifyBaseline(lock, Map.of("common", lock)));
    }

    // 按真实类文件读取继承关系，不把父接口方法复制到公开入口上。
    private Map<String, BinaryApiCheck.Type> hierarchy(String base, int method, boolean extend) throws IOException {
        Path file = Files.createTempFile(dir, "hierarchy", ".jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(file))) {
            var parent = new ClassWriter(0);
            parent.visit(V1_8, ACC_INTERFACE | ACC_ABSTRACT | (base.contains("library/") ? ACC_PUBLIC : 0),
                    base, null, "java/lang/Object", null);
            if (method != 0) {
                var read = parent.visitMethod(method, "read", "()I", null, null);
                if ((method & ACC_ABSTRACT) == 0) {
                    read.visitCode();
                    read.visitInsn(ICONST_1);
                    read.visitInsn(IRETURN);
                    read.visitMaxs(1, 1);
                }
                read.visitEnd();
            }
            parent.visitEnd();
            jar.putNextEntry(new JarEntry(base + ".class"));
            jar.write(parent.toByteArray());
            var api = new ClassWriter(0);
            api.visit(V1_8, ACC_PUBLIC | ACC_INTERFACE | ACC_ABSTRACT, "taboolib/Api", null,
                    "java/lang/Object", extend ? new String[]{base} : null);
            api.visitEnd();
            jar.putNextEntry(new JarEntry("taboolib/Api.class"));
            jar.write(api.toByteArray());
        }
        return BinaryApiCheck.read(file);
    }

    @Test void 公开入口继承的默认方法消失时必须阻断() throws Exception {
        for (String parent : List.of("taboolib/Hidden", "taboolib/library/Parent")) {
            var old = hierarchy(parent, ACC_PUBLIC, true);
            var next = hierarchy(parent, 0, true);
            assertEquals(Set.of("demo taboolib/Api 删除成员 read()I"), BinaryApiCheck.compare("demo", old, next));
        }
    }

    @Test void 新增父接口引入抽象方法时必须阻断() throws Exception {
        var old = hierarchy("taboolib/Required", ACC_PUBLIC | ACC_ABSTRACT, false);
        var next = hierarchy("taboolib/Required", ACC_PUBLIC | ACC_ABSTRACT, true);
        assertEquals(Set.of("demo taboolib/Api 新增抽象方法 read()I"), BinaryApiCheck.compare("demo", old, next));
    }

    @Test void 新增默认方法及未变化的继承契约可以通过() throws Exception {
        var inherited = hierarchy("taboolib/Hidden", ACC_PUBLIC, true);
        assertTrue(BinaryApiCheck.compare("demo", inherited, inherited).isEmpty());
        assertTrue(BinaryApiCheck.compare("demo", hierarchy("taboolib/Hidden", 0, true), inherited).isEmpty());
        assertTrue(BinaryApiCheck.compare("demo", hierarchy("taboolib/Hidden", ACC_PUBLIC, false), inherited).isEmpty());
    }

    @Test void 跨模块父接口参与解析但不会单独导出() {
        var parent = new BinaryApiCheck.Type(ACC_INTERFACE | ACC_ABSTRACT, "java/lang/Object", Set.of(),
                Map.of(new Signature("read", "()I"), ACC_PUBLIC, new Signature("utility", "()I"), ACC_PUBLIC | ACC_STATIC));
        var api = new BinaryApiCheck.Type(ACC_PUBLIC | ACC_INTERFACE | ACC_ABSTRACT, "java/lang/Object",
                Set.of("taboolib/library/Parent"), Map.of());
        var types = Map.of("taboolib/Api", api);
        var old = new BinaryApiCheck.Hierarchy(types, Map.of("taboolib/library/Parent", parent));
        var reduced = new BinaryApiCheck.Type(parent.flags(), parent.parent(), Set.of(), Map.of());
        var current = new BinaryApiCheck.Hierarchy(types, Map.of("taboolib/library/Parent", reduced));
        assertEquals(Set.of("demo taboolib/Api 删除成员 read()I"), BinaryApiCheck.compare("demo", old, current));
        assertTrue(BinaryApiCheck.compare("demo", Map.of("taboolib/library/Parent", parent), Map.of()).isEmpty());
    }

    @Test void 类自身的具体实现优先且父构造器不会继承() {
        var base = new BinaryApiCheck.Type(ACC_PUBLIC, "java/lang/Object", Set.of(), Map.of(new Signature("<init>", "()V"), ACC_PUBLIC));
        var parent = new BinaryApiCheck.Type(ACC_INTERFACE | ACC_ABSTRACT, "java/lang/Object", Set.of(),
                Map.of(new Signature("read", "()I"), ACC_PUBLIC | ACC_ABSTRACT));
        var api = new BinaryApiCheck.Type(ACC_PUBLIC, "taboolib/internal/Base", Set.of("taboolib/internal/Required"),
                Map.of(new Signature("read", "()I"), ACC_PUBLIC));
        var graph = new BinaryApiCheck.Hierarchy(Map.of("taboolib/Api", api, "taboolib/internal/Base", base,
                "taboolib/internal/Required", parent), Map.of());
        var methods = graph.surface("taboolib/Api").members();
        assertFalse(methods.containsKey(new Signature("<init>", "()V")));
        assertEquals(ACC_PUBLIC, methods.get(new Signature("read", "()I")).flags());
    }

    @Test void 间接丢失标记接口也会破坏类型关系() {
        var api = new BinaryApiCheck.Type(ACC_PUBLIC | ACC_INTERFACE, "java/lang/Object", Set.of("taboolib/Hidden"), Map.of());
        var marker = new BinaryApiCheck.Type(ACC_PUBLIC | ACC_INTERFACE, "java/lang/Object", Set.of(), Map.of());
        var parent = new BinaryApiCheck.Type(ACC_INTERFACE, "java/lang/Object", Set.of("taboolib/Marker"), Map.of());
        var reduced = new BinaryApiCheck.Type(ACC_INTERFACE, "java/lang/Object", Set.of(), Map.of());
        var before = Map.of("taboolib/Api", api, "taboolib/Hidden", parent, "taboolib/Marker", marker);
        var after = Map.of("taboolib/Api", api, "taboolib/Hidden", reduced, "taboolib/Marker", marker);
        assertTrue(BinaryApiCheck.compare("demo", before, after).contains("demo taboolib/Api 丢失父类型 taboolib/Marker"));
    }

    @Test void 提供者不能借独立模块补齐被移除的父接口() throws Exception {
        var before = hierarchy("taboolib/library/Parent", ACC_PUBLIC, true);
        var file = Files.createTempFile(dir, "provider", ".jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(file))) {
            ClassWriter api = new ClassWriter(0);
            api.visit(V1_8, ACC_PUBLIC | ACC_INTERFACE | ACC_ABSTRACT, "taboolib/Api", null, "java/lang/Object",
                    new String[]{"taboolib/library/Parent"});
            api.visitEnd();
            jar.putNextEntry(new JarEntry("taboolib/Api.class"));
            jar.write(api.toByteArray());
        }
        var extra = Files.createTempFile(dir, "dependency", ".jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(extra))) {
            ClassWriter base = new ClassWriter(0);
            base.visit(V1_8, ACC_PUBLIC | ACC_INTERFACE | ACC_ABSTRACT, "taboolib/library/Parent", null, "java/lang/Object", null);
            var method = base.visitMethod(ACC_PUBLIC, "read", "()I", null, null);
            method.visitCode();
            method.visitInsn(ICONST_1);
            method.visitInsn(IRETURN);
            method.visitMaxs(1, 1);
            method.visitEnd();
            base.visitEnd();
            jar.putNextEntry(new JarEntry("taboolib/library/Parent.class"));
            jar.write(base.toByteArray());
        }
        var after = BinaryApiCheck.load(Map.of("provider", file, "external", extra));
        var changes = BinaryApiCheck.compare("provider", new BinaryApiCheck.Hierarchy(before, Map.of()), after.get("provider"));
        assertTrue(changes.contains("provider taboolib/Api 删除成员 read()I"));
    }
}
