package taboolib.platform

import org.bukkit.Bukkit

/**
 * Folia 全局 tick 线程判定。
 *
 * Bukkit 的“主线程”概念在 Folia 下不存在；框架内需要该抽象的位置实际关心的是
 * 全局调度线程（拥有玩家列表、计分板等全局状态）。RegionizedServer 不在 API 层暴露，
 * 这里只在确认 Folia 后做一次反射解析并缓存，非 Folia 完全保持 Bukkit 原语义。
 */
internal object FoliaThreading {

    private val globalTickThreadMethod by lazy {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer").getMethod("isGlobalTickThread")
        } catch (ex: NoSuchMethodException) {
            throw IllegalStateException("Folia RegionizedServer 存在但缺少 isGlobalTickThread 方法，服务端内部结构已变化", ex)
        } catch (ex: ClassNotFoundException) {
            throw IllegalStateException("当前环境被识别为 Folia，但缺少 RegionizedServer 类", ex)
        }
    }

    fun isPrimaryThread(): Boolean {
        if (!Folia.isFolia) {
            return Bukkit.isPrimaryThread()
        }
        return try {
            globalTickThreadMethod.invoke(null) as Boolean
        } catch (ex: ReflectiveOperationException) {
            throw IllegalStateException("无法调用 Folia 全局线程判定方法", ex)
        }
    }
}
