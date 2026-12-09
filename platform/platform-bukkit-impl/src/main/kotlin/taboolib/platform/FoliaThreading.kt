package taboolib.platform

import org.bukkit.Bukkit

/**
 * Folia 全局 tick 线程判定。
 *
 * Bukkit 的“主线程”概念在 Folia 下不存在；框架内需要该抽象的位置实际关心的是
 * 全局调度线程（拥有玩家列表、计分板等全局状态）。Folia 下经 [FoliaExecutor] 持有的
 * 直调适配器调用公开 API `Bukkit.isGlobalTickThread()`——主源集因 org.bukkit.Bukkit
 * 被 ptms core 旧版遮蔽而无法直调，适配器实现编译于独立 folia 源码集，热路径无反射。
 * 非 Folia 完全保持 Bukkit 原语义。
 */
internal object FoliaThreading {

    fun isGlobalThread(): Boolean {
        if (!Folia.isFolia) {
            return Bukkit.isPrimaryThread()
        }
        val adapter = FoliaExecutor.adapter()
            ?: throw IllegalStateException("Folia 适配器未就绪：无法判定全局线程，可能是打包缺失或类加载失败", FoliaExecutor.adapterError())
        return adapter.isGlobalTickThread()
    }
}
