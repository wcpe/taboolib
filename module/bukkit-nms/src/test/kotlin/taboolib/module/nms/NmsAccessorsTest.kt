package taboolib.module.nms

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import taboolib.module.nms.access.ReaderKind
import taboolib.module.nms.access.readerBytes
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.util.concurrent.Executors

open class ReaderEntity {
    protected open fun factor(): Float = 0.625f
    protected fun factor(unused: Int): Float = unused.toFloat()
    private var packets = 7
    private var position: String? = null

    fun advance() {
        packets++
        position = "pending"
    }
}

class NmsAccessorsTest {

    private object Constants {
        const val STATIC_VALUE = 3
    }

    @Test
    fun `装配后保留虚分派和每个实体的实时值`() {
        val factor = nmsFloatMethod<ReaderEntity>("factor")
        val count = nmsIntField<ReaderEntity>("packets")
        val pending = nmsFieldPresent<ReaderEntity, String>("position")
        val first = ReaderEntity()
        val second = object : ReaderEntity() {
            override fun factor() = 0.375f
        }
        assertEquals(0.625f, factor(first))
        assertEquals(0.375f, factor(second))
        assertFalse(pending(first))
        first.advance()
        assertTrue(pending(first))
        assertEquals(8, count(first))
        assertEquals(7, count(second))
        assertFalse(pending(second))
    }

    @Test
    fun `错误名称和类型必须在没有实体时就报错`() {
        assertThrows(IllegalStateException::class.java) { nmsFloatMethod<ReaderEntity>("missing") }
        assertThrows(IllegalStateException::class.java) { nmsFloatMethod<ReaderEntity>("advance") }
        assertThrows(IllegalStateException::class.java) { nmsIntField<ReaderEntity>("position") }
        assertThrows(IllegalStateException::class.java) { nmsIntField<Constants>("STATIC_VALUE") }
        assertThrows(IllegalStateException::class.java) { nmsFieldPresent<ReaderEntity, Any>("position") }
        assertThrows(IllegalArgumentException::class.java) { nmsFieldPresent(ReaderEntity::class.java, "packets", Integer.TYPE) }
    }

    @Test
    fun `同名服务端类按加载器隔离且不要求宿主可见插件接口`() {
        val entity = ReaderEntity::class.java
        val bytes = entity.getResourceAsStream("ReaderEntity.class")!!.use { it.readBytes() }
        val copies = List(2) {
            object : ClassLoader(null) {
                fun copy() = defineClass(entity.name, bytes, 0, bytes.size)
            }.copy()
        }
        assertNotSame(copies.first(), copies.last())
        copies.forEach { checkForeignClass(it) }
    }

    private fun <T : Any> checkForeignClass(type: Class<T>) {
        val factor = nmsFloatMethod(type, "factor")
        val count = nmsIntField(type, "packets")
        val pending = nmsFieldPresent(type, "position", String::class.java)
        val instance = type.cast(MethodHandles.lookup().findConstructor(type, MethodType.methodType(Void.TYPE)).invoke())
        assertEquals(0.625f, factor(instance))
        assertEquals(7, count(instance))
        assertFalse(pending(instance))
        assertSame(count, nmsIntField(type, "packets"))
    }

    @Test
    fun `并发装配只返回同一个读取器`() {
        val pool = Executors.newFixedThreadPool(8)
        try {
            val futures = List(32) { pool.submit<NmsFloatMethod<ReaderEntity>> { nmsFloatMethod("factor") } }
            futures.forEach { assertSame(futures.first().get(), it.get()) }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `生成的读取路径只含直接成员指令和空值判断`() {
        fun instructions(kind: ReaderKind, name: String, type: Class<*>): List<String> {
            val result = mutableListOf<String>()
            val code = readerBytes(ReaderEntity::class.java, name, kind, type)
            ClassReader(code).accept(object : ClassVisitor(Opcodes.ASM9) {
                override fun visitMethod(access: Int, method: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
                    if (method != kind.method) return null
                    return object : MethodVisitor(Opcodes.ASM9) {
                        override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                            result += "$opcode $owner.$name$descriptor"
                        }
                        override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) {
                            result += "$opcode $owner.$name $descriptor"
                        }
                    }
                }
            }, 0)
            return result
        }
        val owner = ReaderEntity::class.java.name.replace('.', '/')
        assertEquals(listOf("${Opcodes.INVOKEVIRTUAL} $owner.factor()F"), instructions(ReaderKind.FLOAT_METHOD, "factor", java.lang.Float.TYPE))
        assertEquals(listOf("${Opcodes.GETFIELD} $owner.packets I"), instructions(ReaderKind.INT_FIELD, "packets", Integer.TYPE))
        assertEquals(listOf("${Opcodes.GETFIELD} $owner.position Ljava/lang/String;",
            "${Opcodes.INVOKESTATIC} java/util/Objects.nonNull(Ljava/lang/Object;)Z"),
            instructions(ReaderKind.FIELD_PRESENT, "position", String::class.java))
    }
}
