package taboolib.module.kether.action.game

import taboolib.common.Inject
import taboolib.common.platform.function.console
import taboolib.common.platform.function.isGlobalThread
import taboolib.common.platform.function.submit
import taboolib.library.kether.ParsedAction
import taboolib.module.kether.*
import java.util.concurrent.CompletableFuture

/**
 * @author IzzelAliz
 */
class ActionCommand(val command: ParsedAction<*>, val type: Type) : ScriptAction<Void>() {

    enum class Type {

        PLAYER, OPERATOR, CONSOLE
    }

    override fun run(frame: ScriptFrame): CompletableFuture<Void> {
        return frame.run(command).thenAcceptAsync({
            val command = it.toString().trimIndent()
            val viewer = frame.player()
            when (type) {
                // 玩家
                Type.PLAYER -> {
                    viewer.performCommand(command.replace("@sender", viewer.name))
                }
                // 管理员
                Type.OPERATOR -> {
                    val isOp = viewer.isOp
                    viewer.isOp = true
                    try {
                        viewer.performCommand(command.replace("@sender", viewer.name))
                    } catch (ex: Throwable) {
                        ex.printStackTrace()
                    }
                    viewer.isOp = isOp
                }
                // 控制台：Folia 的 CraftServer 要求 ConsoleCommandSender 的命令派发位于全局 tick 线程；
                // 区域线程直接派发会抛 IllegalStateException（且异常会被异步 future 吞掉），因此非全局线程时投递到全局调度
                Type.CONSOLE -> {
                    val finalCommand = command.replace("@sender", "console").replace("@p", viewer.name)
                    if (isGlobalThread) {
                        console().performCommand(finalCommand)
                    } else {
                        submit(async = false) {
                            console().performCommand(finalCommand)
                        }
                    }
                }
            }
        }, frame.context().executor)
    }

    @Inject
    internal companion object {

        @KetherParser(["command"])
        fun parser() = scriptParser {
            val command = it.nextParsedAction()
            it.mark()
            val by = try {
                it.expects("by", "with", "as")
                when (val type = it.nextToken()) {
                    "player" -> Type.PLAYER
                    "op", "operator" -> Type.OPERATOR
                    "console", "server" -> Type.CONSOLE
                    else -> throw KetherError.NOT_COMMAND_SENDER.create(type)
                }
            } catch (ignored: Exception) {
                it.reset()
                Type.PLAYER
            }
            ActionCommand(command, by)
        }
    }
}
