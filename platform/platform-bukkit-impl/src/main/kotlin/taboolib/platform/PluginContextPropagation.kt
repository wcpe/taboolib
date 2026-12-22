package taboolib.platform

import taboolib.common.TabooLibContext

/**
 * 捕获提交时的插件上下文，返回执行时自动绑定/恢复该上下文的任务。
 *
 * 共享框架模式下，调度器线程（Bukkit 主线程、Folia 区域/全局线程、异步线程池）上没有任何
 * 线程绑定：若不把提交方的上下文随任务带过去，任务体内所有 TabooLib 静态门面都会落到
 * 首个插件的上下文（first 兜底），表现为配置、监听器、唤醒类「串插件」。
 */
internal fun Runnable.withPluginContext(): Runnable {
    val captured = TabooLibContext.current()
    return Runnable {
        val prev = TabooLibContext.bind(captured)
        try {
            run()
        } finally {
            TabooLibContext.unbind(prev)
        }
    }
}
