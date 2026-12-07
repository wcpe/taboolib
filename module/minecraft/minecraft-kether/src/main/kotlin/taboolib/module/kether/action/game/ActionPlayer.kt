package taboolib.module.kether.action.game

import taboolib.common.Inject
import taboolib.common.platform.function.supplyEntityOwned
import taboolib.library.kether.ArgTypes
import taboolib.library.kether.ParsedAction
import taboolib.module.kether.*
import java.util.*
import java.util.concurrent.CompletableFuture

/**
 * @author IzzelAliz
 */
class ActionPlayer(val name: String, val operator: PlayerOperator, val method: PlayerOperator.Method, val value: ParsedAction<*>?) : ScriptAction<Any?>() {

    override fun run(frame: ScriptFrame): CompletableFuture<Any?> {
        val viewer = frame.player()
        return if (value != null) {
            frame.run(value).thenCompose {
                // writer 做实体操作（teleport、改属性等），必须在拥有该玩家的区域线程执行。
                // runSync 在 Folia 下会切到不拥有实体的全局线程，故改用实体归属执行；
                // 归属执行是异步回填 future，用 thenCompose 链入以保证执行完成才续体。
                supplyEntityOwned(viewer) {
                    try {
                        operator.writer?.func?.invoke(viewer, method, it) ?: error("Player \"$name\" is not writable.")
                    } catch (ex: NoSuchMethodError) {
                        viewer.sendMessage("§cPlayer \"$name\" is not supported for this minecraft version (or platform).")
                    } catch (ex: NoSuchFieldError) {
                        viewer.sendMessage("§cPlayer \"$name\" is not supported for this minecraft version (or platform).")
                    }
                }
            }
        } else {
            CompletableFuture.completedFuture(operator.reader?.func?.invoke(viewer) ?: error("Player \"$name\" is not readable."))
        }
    }

    @Inject
    internal companion object {

        init {
            PlayerOperators.values().forEach { Kether.addPlayerOperator(it.name, it.build()) }
        }

        @KetherParser(["player"])
        fun parser() = scriptParser {
            it.mark()
            val tokens = arrayListOf(it.nextToken())
            val structure = Kether.registeredPlayerOperator.entries.firstOrNull { e ->
                val args = e.key.lowercase(Locale.getDefault()).split("_")
                var i = 0
                args.all { a ->
                    if (tokens.size < ++i) {
                        tokens.add(it.nextToken())
                    }
                    tokens[i - 1] == a
                }
            } ?: throw KetherError.NOT_PLAYER_OPERATOR.create(tokens.joinToString(" "))
            it.reset()
            // 恢复指针位置
            structure.key.split("_").forEach { _ -> it.nextToken() }
            it.mark()
            val method = if (it.hasNext()) {
                when (it.nextToken()) {
                    "to", "=" -> PlayerOperator.Method.MODIFY
                    "add", "increase", "+" -> PlayerOperator.Method.INCREASE
                    "sub", "decrease", "-" -> PlayerOperator.Method.DECREASE
                    else -> {
                        it.reset()
                        PlayerOperator.Method.NONE
                    }
                }
            } else {
                PlayerOperator.Method.NONE
            }
            if (method != PlayerOperator.Method.NONE) {
                if (method in structure.value.usable) {
                    ActionPlayer(structure.key, structure.value, method, it.next(ArgTypes.ACTION))
                } else {
                    error("Player \"${structure.key}\" is not supported for ${method.name.lowercase(Locale.getDefault())} method.")
                }
            } else {
                ActionPlayer(structure.key, structure.value, method, null)
            }
        }
    }
}