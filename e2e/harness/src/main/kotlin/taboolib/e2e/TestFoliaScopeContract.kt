package taboolib.e2e

import taboolib.common.Test
import taboolib.common.platform.function.submit
import taboolib.platform.Folia
import taboolib.platform.callGlobal
import taboolib.platform.submitGlobal
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * FoliaScope 作用域契约回归探针。
 *
 * 覆盖两处修复：
 * 1. 全局 tick 上下文里的 callGlobal 必须内联直执（isGlobalTickThread 快路径）——
 *    旧实现只认本件 ThreadLocal 标记，会把任务投回全局调度器并阻塞当前全局线程；
 * 2. 同步等待超时/中断必须撤销尚未开始的归属任务——
 *    旧实现超时后任务留在队列里，调用方收到失败、操作却照常生效。
 *
 * 阻塞全局车道的编排与 TestFoliaOwnedExecution 相同：用闩锁任务占位制造确定性超时。
 */
class TestFoliaScopeContract : Test() {

    override fun check(): List<Result> {
        if (!Folia.isFolia) {
            return listOf(Unsupported("FoliaScope 契约探针仅在 Folia 服务器运行"))
        }
        val results = ArrayList<Result>()

        results += probe("全局任务内的 callGlobal 同步内联完成（无超时无排队）") {
            val outcome = CompletableFuture<Boolean>()
            submit {
                // 当前线程已在全局 tick 上下文；旧的缺失快路径会把 callGlobal
                // 投递到下一 tick 并阻塞全局线程，此处必然超时。
                outcome.complete(callGlobal { true })
            }
            check(outcome.get(10, TimeUnit.SECONDS)) {
                "全局 tick 上下文里的 callGlobal 未同步完成"
            }
        }

        results += probe("submitGlobal 嵌套调用内联完成") {
            // 经全局调度器投递后挂接同步延续：延续在全局 tick 任务里执行，
            // isGlobalTickThread 快路径必须让嵌套 submitGlobal 就地内联。
            val outer = submitGlobal { }
            val answer = CompletableFuture<Boolean>()
            outer.thenApply {
                val nested = submitGlobal { true }
                answer.complete(nested.isDone)
            }
            check(answer.get(10, TimeUnit.SECONDS)) { "submitGlobal 嵌套未内联完成" }
        }

        results += probe("同步作用域超时撤销未开始任务（操作保证不发生）") {
            val blockerEntered = CountDownLatch(1)
            val blockerRelease = CountDownLatch(1)
            submit {
                blockerEntered.countDown()
                blockerRelease.await(10, TimeUnit.SECONDS)
            }
            check(blockerEntered.await(10, TimeUnit.SECONDS)) { "全局车道阻塞任务未进入" }
            val executed = AtomicBoolean(false)
            val failure = runCatching {
                callGlobal { executed.set(true) }
            }.exceptionOrNull()
            // 释放全局车道后给队列一次执行窗口：撤销失败时任务必然在这里执行
            blockerRelease.countDown()
            Thread.sleep(500)
            check(failure is IllegalStateException && failure.message?.contains("超时") == true) {
                "全局车道被占时 callGlobal 未按超时语义失败: $failure"
            }
            check(!executed.get()) {
                "callGlobal 已超时失败，但任务仍然执行了（超时未撤销）"
            }
        }

        return results
    }

    private fun probe(reason: String, block: () -> Unit): Result {
        return try {
            block()
            Success.of(reason)
        } catch (ex: Throwable) {
            Failure.of(reason, ex)
        }
    }
}
