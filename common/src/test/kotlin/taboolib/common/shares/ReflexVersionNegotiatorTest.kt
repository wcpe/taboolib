package taboolib.common.shares

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

class ReflexVersionNegotiatorTest {

    private fun buildReflexLikeJar(file: File, getFieldsDescriptor: String) {
        JarOutputStream(file.outputStream()).use { jar ->
            val writer = ClassWriter(0)
            writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "org/tabooproject/reflex/ClassStructure", null, "java/lang/Object", null)
            val mv = writer.visitMethod(Opcodes.ACC_PUBLIC, "getFields", getFieldsDescriptor, null, null)
            mv.visitCode()
            mv.visitInsn(Opcodes.ACONST_NULL)
            mv.visitInsn(Opcodes.ARETURN)
            mv.visitMaxs(1, 1)
            mv.visitEnd()
            writer.visitEnd()
            jar.putNextEntry(JarEntry("org/tabooproject/reflex/ClassStructure.class"))
            jar.write(writer.toByteArray())
            jar.closeEntry()
        }
    }

    private fun tmpJar(name: String, descriptor: String): File {
        val file = File.createTempFile(name, ".jar")
        file.deleteOnExit()
        buildReflexLikeJar(file, descriptor)
        return file
    }

    private val prefix = "org/tabooproject/reflex"

    @Test
    fun `sanitize 版本键`() {
        assertEquals("v1_2_5_wcpe_1", ReflexVersionNegotiator.sanitizeVersionKey("1.2.5-wcpe.1"))
        assertEquals("v1_2_6_c62cfeb", ReflexVersionNegotiator.sanitizeVersionKey("1.2.6-c62cfeb"))
        assertEquals("v1_2_4", ReflexVersionNegotiator.sanitizeVersionKey("1.2.4"))
    }

    @Test
    fun `ABI 不兼容版本不合并`() {
        // 1.2.4 用 LinkedList，1.2.5-wcpe.1 用 List —— 必须不同组
        val legacy124 = tmpJar("neg-124", "()Ljava/util/LinkedList;")
        val wcpe125 = tmpJar("neg-125", "()Ljava/util/List;")
        val result = ReflexVersionNegotiator.negotiate(
            "1.2.4", legacy124,
            listOf(
                ReflexVersionNegotiator.Candidate("1.2.4", legacy124),
                ReflexVersionNegotiator.Candidate("1.2.5-wcpe.1", wcpe125)
            ),
            ReflexVersionNegotiator.Mode.MERGE_BY_ABI,
            prefix
        )!!
        // 即使 1.2.5-wcpe.1 版本更高，也不得并入
        assertEquals("1.2.4", result.targetVersion)
        assertFalse(result.isMerged)
        assertEquals("v1_2_4", result.namespaceKey)
    }

    @Test
    fun `ABI 相同的不同版本收敛到组内最高`() {
        val a = tmpJar("neg-a", "()Ljava/util/List;")
        val b = tmpJar("neg-b", "()Ljava/util/List;")
        val result = ReflexVersionNegotiator.negotiate(
            "1.2.5-wcpe.1", a,
            listOf(
                ReflexVersionNegotiator.Candidate("1.2.5-wcpe.1", a),
                ReflexVersionNegotiator.Candidate("1.2.6-c62cfeb", b)
            ),
            ReflexVersionNegotiator.Mode.MERGE_BY_ABI,
            prefix
        )!!
        // 两者 ABI 相同（本测试构造同一形态），收敛到较高的 1.2.6-c62cfeb
        assertEquals("1.2.6-c62cfeb", result.targetVersion)
        assertTrue(result.isMerged)
        assertEquals("v1_2_6_c62cfeb", result.namespaceKey)
    }

    @Test
    fun `请求版本已是组内最高则原样使用`() {
        val a = tmpJar("neg-c", "()Ljava/util/List;")
        val b = tmpJar("neg-d", "()Ljava/util/List;")
        val result = ReflexVersionNegotiator.negotiate(
            "1.2.6-c62cfeb", b,
            listOf(
                ReflexVersionNegotiator.Candidate("1.2.5-wcpe.1", a),
                ReflexVersionNegotiator.Candidate("1.2.6-c62cfeb", b)
            ),
            ReflexVersionNegotiator.Mode.MERGE_BY_ABI,
            prefix
        )!!
        assertEquals("1.2.6-c62cfeb", result.targetVersion)
        assertFalse(result.isMerged)
    }

    @Test
    fun `same-version-only 模式永不合并`() {
        val a = tmpJar("neg-e", "()Ljava/util/List;")
        val b = tmpJar("neg-f", "()Ljava/util/List;")
        val result = ReflexVersionNegotiator.negotiate(
            "1.2.5-wcpe.1", a,
            listOf(
                ReflexVersionNegotiator.Candidate("1.2.5-wcpe.1", a),
                ReflexVersionNegotiator.Candidate("1.2.6-c62cfeb", b)
            ),
            ReflexVersionNegotiator.Mode.SAME_VERSION_ONLY,
            prefix
        )!!
        assertEquals("1.2.5-wcpe.1", result.targetVersion)
        assertFalse(result.isMerged)
    }

    @Test
    fun `off 模式返回 null`() {
        val a = tmpJar("neg-g", "()Ljava/util/List;")
        val result = ReflexVersionNegotiator.negotiate(
            "1.2.5-wcpe.1", a,
            listOf(ReflexVersionNegotiator.Candidate("1.2.5-wcpe.1", a)),
            ReflexVersionNegotiator.Mode.OFF,
            prefix
        )
        assertNull(result)
    }

    @Test
    fun `候选 jar 损坏不阻断协商`() {
        val good = tmpJar("neg-good", "()Ljava/util/List;")
        val broken = File.createTempFile("neg-broken", ".jar").apply {
            writeText("not a jar")
            deleteOnExit()
        }
        val result = ReflexVersionNegotiator.negotiate(
            "1.2.5-wcpe.1", good,
            listOf(
                ReflexVersionNegotiator.Candidate("1.2.5-wcpe.1", good),
                ReflexVersionNegotiator.Candidate("1.2.6-c62cfeb", broken)
            ),
            ReflexVersionNegotiator.Mode.MERGE_BY_ABI,
            prefix
        )!!
        // 损坏的候选指纹为 null 不参与合并，结果仍是自身版本
        assertEquals("1.2.5-wcpe.1", result.targetVersion)
    }
}
