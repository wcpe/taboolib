package taboolib.module.nms

import taboolib.module.nms.access.NmsReaderFactory
import java.util.function.Predicate
import java.util.function.ToDoubleFunction
import java.util.function.ToIntFunction

/** 读取实时值，保留子类覆写。跨加载器只传递 JDK 接口，float 到 double 的扩展不损失精度。 */
class NmsFloatMethod<T : Any> internal constructor(private val reader: ToDoubleFunction<T>) {
    operator fun invoke(receiver: T): Float = reader.applyAsDouble(receiver).toFloat()
}

class NmsIntField<T : Any> internal constructor(private val reader: ToIntFunction<T>) {
    operator fun invoke(receiver: T): Int = reader.applyAsInt(receiver)
}

class NmsFieldPresent<T : Any> internal constructor(private val reader: Predicate<T>) {
    operator fun invoke(receiver: T): Boolean = reader.test(receiver)
}

/**
 * 在 nmsProxy 实现的装配阶段绑定声明类上的无参 float 实例方法。使用 Mojang 名。
 * 要求 Java 17 及以上，失败立即抛出异常，不会延迟到第一次读或回退到反射。
 */
inline fun <reified T : Any> nmsFloatMethod(name: String): NmsFloatMethod<T> =
    nmsFloatMethod(T::class.java, name)

fun <T : Any> nmsFloatMethod(owner: Class<T>, name: String): NmsFloatMethod<T> =
    NmsReaderFactory.floatMethod(owner, name)

/** 在装配阶段绑定声明类上的 int 实例字段。要求 Java 17 及以上。 */
inline fun <reified T : Any> nmsIntField(name: String): NmsIntField<T> =
    nmsIntField(T::class.java, name)

fun <T : Any> nmsIntField(owner: Class<T>, name: String): NmsIntField<T> =
    NmsReaderFactory.intField(owner, name)

/** 只判断引用字段是否非空，不把字段值传给调用方。类型必须为实际声明类型。要求 Java 17 及以上。 */
inline fun <reified T : Any, reified V : Any> nmsFieldPresent(name: String): NmsFieldPresent<T> =
    nmsFieldPresent(T::class.java, name, V::class.java)

fun <T : Any> nmsFieldPresent(owner: Class<T>, name: String, fieldType: Class<*>): NmsFieldPresent<T> =
    NmsReaderFactory.fieldPresent(owner, name, fieldType)
