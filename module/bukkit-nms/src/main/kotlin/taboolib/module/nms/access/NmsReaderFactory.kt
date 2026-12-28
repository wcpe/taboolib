package taboolib.module.nms.access

import taboolib.common.TabooLibContext
import taboolib.module.nms.MinecraftVersion
import taboolib.module.nms.NmsFieldPresent
import taboolib.module.nms.NmsFloatMethod
import taboolib.module.nms.NmsIntField
import taboolib.module.nms.remap.RemapTranslationLegacy
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Predicate
import java.util.function.ToDoubleFunction
import java.util.function.ToIntFunction

/** 读取器仅由插件持有，避免常驻的服务端类反向引用插件加载器。 */
internal object NmsReaderFactory {

    private data class Key(val owner: Class<*>, val name: String, val kind: ReaderKind, val type: Class<*>)

    private class Readers : AutoCloseable {
        val entries = ConcurrentHashMap<Key, Any>()
        override fun close() = entries.clear()
    }

    private val legacy by lazy { RemapTranslationLegacy() }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> floatMethod(owner: Class<T>, name: String): NmsFloatMethod<T> =
        bind(Key(owner, name, ReaderKind.FLOAT_METHOD, java.lang.Float.TYPE)) {
            NmsFloatMethod(it as ToDoubleFunction<T>)
        } as NmsFloatMethod<T>

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> intField(owner: Class<T>, name: String): NmsIntField<T> =
        bind(Key(owner, name, ReaderKind.INT_FIELD, Integer.TYPE)) {
            NmsIntField(it as ToIntFunction<T>)
        } as NmsIntField<T>

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> fieldPresent(owner: Class<T>, name: String, type: Class<*>): NmsFieldPresent<T> {
        require(!type.isPrimitive) { "需要引用字段类型：${type.name}" }
        return bind(Key(owner, name, ReaderKind.FIELD_PRESENT, type)) {
            NmsFieldPresent(it as Predicate<T>)
        } as NmsFieldPresent<T>
    }

    private fun bind(key: Key, wrap: (Any) -> Any): Any {
        val owner = key.owner
        require(key.name.isNotBlank() && !owner.isInterface && !owner.isArray && !owner.isPrimitive) {
            "访问器需要实例成员的声明类和名称：${owner.name}#${key.name}"
        }
        check(System.getProperty("java.specification.version").toIntOrNull()?.let { it >= 17 } == true) {
            "NMS 预绑定访问器需要 Java 17 或更高版本"
        }
        val readers = TabooLibContext.current().resource(Readers::class.java, ::Readers)
        return readers.entries.computeIfAbsent(key) {
            // 只在装配阶段使用 Lookup 验证类型和权限。读值对象不持有 Lookup 或句柄。
            val name = mappedName(owner, key)
            try {
                val lookup = MethodHandles.privateLookupIn(owner, MethodHandles.lookup())
                val target = if (key.kind == ReaderKind.FLOAT_METHOD) {
                    lookup.findVirtual(owner, name, MethodType.methodType(key.type))
                } else {
                    lookup.findGetter(owner, name, key.type)
                }
                require(lookup.revealDirect(target).declaringClass === owner) {
                    "必须提供实际声明类：${owner.name}#${key.name}"
                }
                wrap(ReaderLinker.create(lookup, name, key.kind, key.type))
            } catch (cause: ReflectiveOperationException) {
                throw IllegalStateException("绑定 ${owner.name}#${key.name} → $name 失败，预期 ${key.kind} ${key.type.name}", cause)
            }
        }
    }

    private fun mappedName(owner: Class<*>, key: Key): String {
        if (!owner.name.startsWith("net.minecraft.") || MinecraftVersion.isMojangMapping) return key.name
        val path = owner.name.replace('.', '/')
        return if (key.kind == ReaderKind.FLOAT_METHOD) {
            legacy.mapMethodName(path, key.name, "()F")
        } else {
            legacy.mapFieldName(path, key.name, org.objectweb.asm.Type.getDescriptor(key.type))
        }
    }
}
