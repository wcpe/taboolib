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
}
