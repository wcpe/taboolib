package taboolib.common.shares

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

class AbiFingerprintTest {

    data class MethodSpec(val access: Int, val name: String, val descriptor: String)

    /**
     * 用 ASM 动态构造一个只含单个公开类的 jar，便于精确控制 ABI 差异。
     */
    private fun buildJar(
        file: File,
        internalName: String,
        methods: List<MethodSpec>,
        extraClasses: Map<String, List<MethodSpec>> = emptyMap()
    ) {
        JarOutputStream(file.outputStream()).use { jar ->
            writeClass(jar, internalName, methods)
            for ((name, ms) in extraClasses) {
                writeClass(jar, name, ms)
            }
        }
    }

    private fun writeClass(jar: JarOutputStream, internalName: String, methods: List<MethodSpec>) {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null)
        for (spec in methods) {
            val mv = writer.visitMethod(spec.access, spec.name, spec.descriptor, null, null)
            // 非抽象方法需要一个合法方法体
            if (spec.access and Opcodes.ACC_ABSTRACT == 0) {
                mv.visitCode()
                when {
                    spec.descriptor.endsWith("V") -> mv.visitInsn(Opcodes.RETURN)
                    spec.descriptor.endsWith("Ljava/lang/Object;") || spec.descriptor.contains(")L") -> {
                        mv.visitInsn(Opcodes.ACONST_NULL)
                        mv.visitInsn(Opcodes.ARETURN)
                    }
                    else -> {
                        mv.visitInsn(Opcodes.ICONST_0)
                        mv.visitInsn(Opcodes.IRETURN)
                    }
                }
                mv.visitMaxs(1, 1)
                mv.visitEnd()
            }
        }
        writer.visitEnd()
        jar.putNextEntry(JarEntry("$internalName.class"))
        jar.write(writer.toByteArray())
        jar.closeEntry()
    }

    private fun tmpJar(name: String): File {
        val file = File.createTempFile(name, ".jar")
        file.deleteOnExit()
        return file
    }

    @Test
    fun `相同内容的 jar 指纹一致`() {
        val methods = listOf(MethodSpec(Opcodes.ACC_PUBLIC, "getFields", "()Ljava/util/LinkedList;"))
        val a = tmpJar("fp-a").also { buildJar(it, "org/tabooproject/reflex/ClassStructure", methods) }
        val b = tmpJar("fp-b").also { buildJar(it, "org/tabooproject/reflex/ClassStructure", methods) }
        assertEquals(AbiFingerprint.of(a, "org/tabooproject/reflex"), AbiFingerprint.of(b, "org/tabooproject/reflex"))
    }

    @Test
    fun `生产反例 getFields 返回 LinkedList 与 List 必须不同指纹`() {
        // reflex 1.2.4：ClassStructure.getFields()Ljava/util/LinkedList;
        val legacy = tmpJar("fp-legacy").also {
            buildJar(it, "org/tabooproject/reflex/ClassStructure",
                listOf(MethodSpec(Opcodes.ACC_PUBLIC, "getFields", "()Ljava/util/LinkedList;")))
        }
        // reflex 1.2.5-wcpe.1：ClassStructure.getFields()Ljava/util/List;
        val wcpe = tmpJar("fp-wcpe").also {
            buildJar(it, "org/tabooproject/reflex/ClassStructure",
                listOf(MethodSpec(Opcodes.ACC_PUBLIC, "getFields", "()Ljava/util/List;")))
        }
        assertNotEquals(AbiFingerprint.of(legacy, "org/tabooproject/reflex"), AbiFingerprint.of(wcpe, "org/tabooproject/reflex"))
    }

    @Test
    fun `生产反例 clearCaches 有无必须不同指纹`() {
        // 1.2.5-wcpe.1 独有 Reflex.clearCaches()
        val base = listOf(MethodSpec(Opcodes.ACC_PUBLIC, "of", "(Ljava/lang/Class;)Ljava/lang/Object;"))
        val withClear = base + MethodSpec(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "clearCaches", "()V")
        val legacy = tmpJar("fp-legacy2").also { buildJar(it, "org/tabooproject/reflex/Reflex", base) }
        val wcpe = tmpJar("fp-wcpe2").also { buildJar(it, "org/tabooproject/reflex/Reflex", withClear) }
        assertNotEquals(AbiFingerprint.of(legacy, "org/tabooproject/reflex"), AbiFingerprint.of(wcpe, "org/tabooproject/reflex"))
    }

    @Test
    fun `私有成员差异不影响指纹`() {
        val pub = listOf(MethodSpec(Opcodes.ACC_PUBLIC, "getFields", "()Ljava/util/List;"))
        val withPrivate = pub + MethodSpec(Opcodes.ACC_PRIVATE, "internalHelper", "()V")
        val a = tmpJar("fp-pub").also { buildJar(it, "org/tabooproject/reflex/ClassStructure", pub) }
        val b = tmpJar("fp-priv").also { buildJar(it, "org/tabooproject/reflex/ClassStructure", withPrivate) }
        assertEquals(AbiFingerprint.of(a, "org/tabooproject/reflex"), AbiFingerprint.of(b, "org/tabooproject/reflex"))
    }

    @Test
    fun `新增公开方法影响指纹`() {
        val base = listOf(MethodSpec(Opcodes.ACC_PUBLIC, "getFields", "()Ljava/util/List;"))
        val added = base + MethodSpec(Opcodes.ACC_PUBLIC, "getMethods", "()Ljava/util/List;")
        val a = tmpJar("fp-base").also { buildJar(it, "org/tabooproject/reflex/ClassStructure", base) }
        val b = tmpJar("fp-added").also { buildJar(it, "org/tabooproject/reflex/ClassStructure", added) }
        assertNotEquals(AbiFingerprint.of(a, "org/tabooproject/reflex"), AbiFingerprint.of(b, "org/tabooproject/reflex"))
    }

    @Test
    fun `合成与桥接方法差异不影响指纹`() {
        val base = listOf(MethodSpec(Opcodes.ACC_PUBLIC, "getFields", "()Ljava/util/List;"))
        val withSynthetic = base + MethodSpec(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_SYNTHETIC or Opcodes.ACC_BRIDGE,
            "getFields", "()Ljava/util/Collection;"
        )
        val a = tmpJar("fp-syn-a").also { buildJar(it, "org/tabooproject/reflex/ClassStructure", base) }
        val b = tmpJar("fp-syn-b").also { buildJar(it, "org/tabooproject/reflex/ClassStructure", withSynthetic) }
        assertEquals(AbiFingerprint.of(a, "org/tabooproject/reflex"), AbiFingerprint.of(b, "org/tabooproject/reflex"))
    }

    @Test
    fun `包前缀之外的类不统计`() {
        val methods = listOf(MethodSpec(Opcodes.ACC_PUBLIC, "getFields", "()Ljava/util/List;"))
        val a = tmpJar("fp-pkg-a").also { buildJar(it, "org/tabooproject/reflex/ClassStructure", methods) }
        val b = tmpJar("fp-pkg-b").also {
            buildJar(it, "org/tabooproject/reflex/ClassStructure", methods,
                extraClasses = mapOf("org/kotlin/Metadata" to emptyList()))
        }
        assertEquals(AbiFingerprint.of(a, "org/tabooproject/reflex"), AbiFingerprint.of(b, "org/tabooproject/reflex"))
        // 不限前缀时则应不同
        assertNotEquals(AbiFingerprint.of(a, null), AbiFingerprint.of(b, null))
    }
}
