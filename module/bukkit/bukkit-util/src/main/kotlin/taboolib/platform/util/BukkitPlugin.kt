package taboolib.platform.util

import taboolib.platform.BukkitPlugin

// 共享模式中此文件由所有消费者共用，必须在访问时按当前上下文解析所属插件。
val bukkitPlugin: BukkitPlugin
    get() = BukkitPlugin.getInstance()
