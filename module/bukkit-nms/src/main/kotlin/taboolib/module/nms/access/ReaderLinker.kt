package taboolib.module.nms.access

import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodHandles.Lookup
import java.lang.invoke.MethodType

/**
 * Java 17 的隐藏类必须由同模块的完整 Lookup 定义。服务端和插件处于不同的未命名模块，
 * 跨模块的 privateLookupIn 可验证成员、定义普通类，但不能直接创建隐藏类。
 * 在已经授权的目标包内复用一个无状态入口。它无公共成员，也不保存插件、玩家或访问器。
 * 真正执行读取的类为隐藏的巢成员，随访问器回收，不改写已加载的宿主类。
 */
internal object ReaderLinker {

    fun create(access: Lookup, name: String, kind: ReaderKind, type: Class<*>): Any {
        val owner = access.lookupClass()
        require(access.lookupModes() and Lookup.PRIVATE != 0) { "缺少声明类的私有访问权限" }
        val bytes = readerBytes(owner, name, kind, type)
        val local = if (access.hasFullPrivilegeAccess()) access else localLookup(owner, access)
        val reader = local.defineHiddenClass(bytes, true, Lookup.ClassOption.NESTMATE)
        return reader.findConstructor(reader.lookupClass(), MethodType.methodType(Void.TYPE)).invoke()
    }

    private fun localLookup(owner: Class<*>, access: Lookup): Lookup {
        val name = owner.name.substringBeforeLast('.', "").let { if (it.isEmpty()) "" else "$it." } + "TabooLibNmsReaderHostV1"
        // 不持有服务端类加载器锁。多个插件同时装配时，只复用已经成功定义的同包入口。
        val host = try {
            access.findClass(name)
        } catch (_: ClassNotFoundException) {
            try {
                access.defineClass(hostBytes(name.replace('.', '/')))
            } catch (race: LinkageError) {
                try {
                    access.findClass(name)
                } catch (_: ClassNotFoundException) {
                    throw race
                }
            }
        }
        check(host.module === owner.module && host.classLoader === owner.classLoader && host.isSynthetic) {
            "预绑定入口与声明类不在同一个加载环境：$name"
        }
        val link = MethodHandles.privateLookupIn(host, MethodHandles.lookup())
            .findStatic(host, "local", MethodType.methodType(Lookup::class.java))
        return MethodHandles.privateLookupIn(owner, link.invoke() as Lookup)
    }

    private fun hostBytes(path: String): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_FINAL or Opcodes.ACC_SYNTHETIC, path, null, "java/lang/Object", null)
        val descriptor = "()Ljava/lang/invoke/MethodHandles\$Lookup;"
        writer.visitMethod(Opcodes.ACC_STATIC or Opcodes.ACC_PRIVATE, "local", descriptor, null, null).apply {
            visitCode()
            visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/invoke/MethodHandles", "lookup", descriptor, false)
            visitInsn(Opcodes.ARETURN)
            visitMaxs(1, 0)
            visitEnd()
        }
        writer.visitEnd()
        return writer.toByteArray()
    }
}
