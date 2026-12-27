package taboolib.module.incision.gate

import taboolib.module.incision.diagnostic.Forensics
import taboolib.module.incision.runtime.CanonicalBridge

/**
 * IncisionGate 引导器 — 决定 gate 实例的承载方式。
 *
 * gate 实例发布到跨 ClassLoader 共享槽位（见 [SharedGateSlot]）：以 JDK 系统属性表作为
 * 进程级共享根，不依赖任何平台 API（不再使用 Bukkit 的 `Exchanges`），也不再需要
 * Instrumentation 往系统 ClassLoader 注入 holder 类（旧版本插件发布的 holder 类仍可被
 * [SharedGateSlot] 只读发现）。
 *
 * 由于跨 ClassLoader 类型不能直接传递，所有调用都通过 `IncisionGateApi` 的
 * **基础类型签名** 进行（proxy 时通过反射方法名匹配，不需要类型一致）。
 */
object GateBootstrapper {

    @Volatile
    private var bound: IncisionGateApi? = null

    /** 本插件接入的共享槽位原始实例（未经 Proxy 包装），用于按身份清除。 */
    @Volatile
    private var joinedGate: Any? = null

    fun current(): IncisionGateApi? = bound

    /**
     * 释放当前插件对 Gate 的 lease；必须先清 advice 再断开 delegate，避免共享槽位持有旧插件 ClassLoader。
     */
    @Synchronized
    fun release(classLoader: ClassLoader) {
        val gate = bound ?: return
        runCatching { gate.healByClassLoader(classLoader) }
        bound = null
        // 槽位是 JVM 共享对象。任一插件单独 disable 都不能清掉其他 lease 正在使用的 gate；
        // canonical Bridge 在最后一个 dispatcher 注销时同步断开 systemHost，二者必须一起归零。
        if (CanonicalBridge.localLeaseCount() == 0) {
            joinedGate?.let { SharedGateSlot.clear(gate.apiVersion(), it) }
        }
        joinedGate = null
    }

    /**
     * 接入或创建 Gate。通过跨 ClassLoader 共享槽位 [SharedGateSlot] 发布；
     * 并发启动的多个插件以 putIfAbsent 仲裁，只有一个实例生效。
     */
    fun bootstrap(apiVersion: Int): IncisionGateApi {
        bound?.let { return it }
        synchronized(this) {
            bound?.let { return it }
            val created = DefaultIncisionGate(apiVersion)
            val winner = try {
                SharedGateSlot.publishIfAbsent(apiVersion, created)
            } catch (t: Throwable) {
                Forensics.warn("Gate 共享槽位不可用，退回进程内单例：${t.javaClass.name}: ${t.message}")
                created
            }
            return join(winner)
        }
    }

    /** 发现已有实例也必须记录绑定，否则 release 无法清理当前插件。 */
    @Synchronized
    internal fun join(instance: Any): IncisionGateApi {
        bound?.let { return it }
        val gate = wrapAsApi(instance)
        joinedGate = instance
        bound = gate
        return gate
    }

    /** 把跨 ClassLoader 的对象包成 IncisionGateApi（通过 java.lang.reflect.Proxy） */
    private fun wrapAsApi(instance: Any): IncisionGateApi {
        if (instance is IncisionGateApi) return instance
        val proxy = java.lang.reflect.Proxy.newProxyInstance(
            IncisionGateApi::class.java.classLoader,
            arrayOf(IncisionGateApi::class.java),
        ) { _, method, args ->
            val target = instance.javaClass.methods.firstOrNull { it.name == method.name && it.parameterCount == (args?.size ?: 0) }
                ?: throw RuntimeException("跨 ClassLoader gate 无方法 ${method.name}")
            try {
                target.invoke(instance, *(args ?: emptyArray()))
            } catch (e: java.lang.reflect.InvocationTargetException) {
                throw e.cause ?: e
            }
        }
        return proxy as IncisionGateApi
    }
}
