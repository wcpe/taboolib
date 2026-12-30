package taboolib.common

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

class LegacyAsmBootstrapTest {

    @Test
    @DisplayName("只有宿主自带的 ASM 版本过旧时才启用引导隔离")
    fun detectsLegacyHostOnly() {
        val empty = object : ClassLoader(null) {}
        assertFalse(LegacyAsmBootstrap.required(empty))
        assertFalse(LegacyAsmBootstrap.required(Opcodes::class.java.classLoader))

        // 独立的类加载器只提供旧接口，不能从测试进程补到 ASM9 字段。
        val legacy = object : ClassLoader(null) {
            override fun findClass(name: String): Class<*> {
                if (name != "org.objectweb.asm.Opcodes") throw ClassNotFoundException(name)
                val writer = ClassWriter(0)
                writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, name.replace('.', '/'), null, "java/lang/Object", null)
                writer.visitField(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "ASM7", "I", null, null).visitEnd()
                writer.visitEnd()
                val bytes = writer.toByteArray()
                return defineClass(name, bytes, 0, bytes.size)
            }
        }
        assertTrue(LegacyAsmBootstrap.required(legacy))
    }
}
