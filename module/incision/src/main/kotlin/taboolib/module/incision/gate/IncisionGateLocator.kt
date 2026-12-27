package taboolib.module.incision.gate

import taboolib.module.incision.diagnostic.Forensics

/**
 * Gate 定位器 — 负责"接入现有网关 + 版本协商"。
 *
 * gate 实例存放于跨 ClassLoader 共享槽位 [SharedGateSlot]；旧版本插件发布在系统 ClassLoader
 * holder 类 `taboolib.incision.gate.IncisionGate$V<N>` 中的 gate 仍可被发现（[SharedGateSlot] 已兼容）。
 *
 * 流程（由 [IncisionBootstrap] 在 ENABLE 阶段调用）：
 * 1. 查共享槽位是否已有 gate
 * 2. 不存在 → 通过 [GateBootstrapper] 创建并原子发布
 * 3. 存在 → 通过 Proxy 桥接跨 CL 调用
 */
object IncisionGateLocator {

    /** 查找并接入网关；若 JVM 上不存在则自建 */
    fun locateOrCreate(apiVersion: Int): IncisionGateApi {
        val existing = findExistingGate(apiVersion)
        if (existing != null) {
            Forensics.info("Gate located: apiVersion=$apiVersion reused=${existing.javaClass.name}")
            return GateBootstrapper.join(existing)
        }
        val created = GateBootstrapper.bootstrap(apiVersion)
        Forensics.info("Gate created: apiVersion=${created.apiVersion()}")
        return created
    }

    /** 扫描共享槽位寻找已有网关实例（任何 API 版本） */
    fun listGates(): List<IncisionGateApi> {
        val out = mutableListOf<IncisionGateApi>()
        for (v in 1..MAX_SUPPORTED_VERSION) {
            val delegate = SharedGateSlot.get(v) ?: continue
            out += try {
                wrap(delegate) ?: continue
            } catch (t: Throwable) {
                Forensics.error("wrap gate v$v 失败", t)
                continue
            }
        }
        return out
    }

    private fun findExistingGate(apiVersion: Int): Any? {
        val delegate = SharedGateSlot.get(apiVersion)
        if (delegate != null) return delegate

        // 再查更高版本（向前兼容）
        for (v in (apiVersion + 1)..MAX_SUPPORTED_VERSION) {
            val higher = SharedGateSlot.get(v)
            if (higher != null) {
                Forensics.warn("Gate apiVersion=$v 已存在；本插件 api=$apiVersion 接入兼容子集")
                return higher
            }
        }
        return null
    }

    private fun wrap(instance: Any): IncisionGateApi? {
        if (instance is IncisionGateApi) return instance
        return try {
            java.lang.reflect.Proxy.newProxyInstance(
                IncisionGateApi::class.java.classLoader,
                arrayOf(IncisionGateApi::class.java),
            ) { _, method, args ->
                val target = instance.javaClass.methods.firstOrNull { it.name == method.name && it.parameterCount == (args?.size ?: 0) }
                    ?: throw RuntimeException("gate 缺少方法 ${method.name}")
                try {
                    target.invoke(instance, *(args ?: emptyArray()))
                } catch (e: java.lang.reflect.InvocationTargetException) {
                    throw e.cause ?: e
                }
            } as IncisionGateApi
        } catch (t: Throwable) {
            Forensics.error("wrap gate 失败", t); null
        }
    }

    private const val MAX_SUPPORTED_VERSION = 9
}
