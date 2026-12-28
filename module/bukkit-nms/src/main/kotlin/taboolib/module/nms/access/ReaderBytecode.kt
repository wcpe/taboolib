package taboolib.module.nms.access

import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type

/** 服务端加载器看不到插件内的接口。生成类只依赖 JDK 和实际声明类。 */
internal enum class ReaderKind(val api: String, val method: String, val result: String) {
    FLOAT_METHOD("java/util/function/ToDoubleFunction", "applyAsDouble", "D"),
    INT_FIELD("java/util/function/ToIntFunction", "applyAsInt", "I"),
    FIELD_PRESENT("java/util/function/Predicate", "test", "Z")
}

internal fun readerBytes(owner: Class<*>, name: String, kind: ReaderKind, type: Class<*>): ByteArray {
    val path = Type.getInternalName(owner)
    val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
    writer.visit(Opcodes.V17, Opcodes.ACC_FINAL or Opcodes.ACC_SYNTHETIC,
        path + "\$TabooLibReader", null, "java/lang/Object", arrayOf(kind.api))
    writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null).apply {
        visitCode()
        visitVarInsn(Opcodes.ALOAD, 0)
        visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
        visitInsn(Opcodes.RETURN)
        visitMaxs(0, 0)
        visitEnd()
    }
    writer.visitMethod(Opcodes.ACC_PUBLIC, kind.method, "(Ljava/lang/Object;)${kind.result}", null, null).apply {
        visitCode()
        visitVarInsn(Opcodes.ALOAD, 1)
        visitTypeInsn(Opcodes.CHECKCAST, path)
        when (kind) {
            ReaderKind.FLOAT_METHOD -> {
                visitMethodInsn(Opcodes.INVOKEVIRTUAL, path, name, "()F", false)
                visitInsn(Opcodes.F2D)
                visitInsn(Opcodes.DRETURN)
            }
            ReaderKind.INT_FIELD -> {
                visitFieldInsn(Opcodes.GETFIELD, path, name, "I")
                visitInsn(Opcodes.IRETURN)
            }
            ReaderKind.FIELD_PRESENT -> {
                visitFieldInsn(Opcodes.GETFIELD, path, name, Type.getDescriptor(type))
                visitMethodInsn(Opcodes.INVOKESTATIC, "java/util/Objects", "nonNull", "(Ljava/lang/Object;)Z", false)
                visitInsn(Opcodes.IRETURN)
            }
        }
        visitMaxs(0, 0)
        visitEnd()
    }
    writer.visitEnd()
    return writer.toByteArray()
}
