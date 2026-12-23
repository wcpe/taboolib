package taboolib.common.platform.function

import taboolib.common.TabooLibContext
import taboolib.common.platform.ProxyCommandSender
import taboolib.common.platform.PlatformFactory
import taboolib.common.platform.command.CommandCompleter
import taboolib.common.platform.command.CommandExecutor
import taboolib.common.platform.command.CommandStructure
import taboolib.common.platform.command.component.CommandBase
import taboolib.common.platform.service.PlatformCommand

/**
 * 当前插件的命令服务。
 *
 * 不做进程级记忆化：共享框架模式下服务实例按插件上下文隔离，必须每次解析。
 */
val commandService: PlatformCommand
    get() = PlatformFactory.getService()

/**
 *  注册一个命令
 *
 *  执行器与补全器在注册时捕获当前插件上下文：命令由服务端在任意线程触发时，
 *  经绑定恢复到注册方插件的上下文，共享框架模式下框架 API 不会解析错插件。
 *  该包装是透明转发，不改变参数、返回值与异常行为。
 *
 *  @param command 命令结构
 *  @param executor 执行器
 *  @param completer 补全器
 *  @param commandBuilder 命令构建器
 */
fun registerCommand(command: CommandStructure, executor: CommandExecutor, completer: CommandCompleter, commandBuilder: CommandBase.() -> Unit) {
    commandService.registerCommand(command, executor.withContext(), completer.withContext(), commandBuilder)
}

/**
 * 命令执行器的上下文包装：捕获注册时的插件上下文，触发时经绑定恢复。
 */
private fun CommandExecutor.withContext(): CommandExecutor {
    val captured = TabooLibContext.current()
    val delegate = this
    return object : CommandExecutor {
        override fun execute(sender: ProxyCommandSender, command: CommandStructure, name: String, args: Array<String>): Boolean {
            val prev = TabooLibContext.bind(captured)
            try {
                return delegate.execute(sender, command, name, args)
            } finally {
                TabooLibContext.unbind(prev)
            }
        }
    }
}

/**
 * 命令补全器的上下文包装，语义同执行器变体。
 */
private fun CommandCompleter.withContext(): CommandCompleter {
    val captured = TabooLibContext.current()
    val delegate = this
    return object : CommandCompleter {
        override fun execute(sender: ProxyCommandSender, command: CommandStructure, name: String, args: Array<String>): List<String>? {
            val prev = TabooLibContext.bind(captured)
            try {
                return delegate.execute(sender, command, name, args)
            } finally {
                TabooLibContext.unbind(prev)
            }
        }
    }
}

/**
 * 注销一个命令
 *
 * @param command 命令结构
 */
fun unregisterCommand(command: CommandStructure) {
    unregisterCommand(command.name)
    command.aliases.forEach { unregisterCommand(it) }
}

/**
 * 注销一个命令
 *
 * @param command 命令名称
 */
fun unregisterCommand(command: String) {
    commandService.unregisterCommand(command)
}

/**
 * 注销所有命令
 */
fun unregisterCommands() {
    commandService.unregisterCommands()
}