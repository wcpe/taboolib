package taboolib.common.platform.function

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import taboolib.common.platform.service.PlatformExecutor
import taboolib.common.platform.service.PlatformScheduler
import taboolib.common.util.Location
import java.util.concurrent.ExecutionException

/**
 * 归属执行内联快速路径的单元测试。
 *
 * 直接测试显式传参的 core 决策函数：fake 调度器记录提交、不自动执行任务，
 * 任务的实际执行由用例手动驱动，以此区分「内联直执」「排队投递」「降级」三条路径。
 * 公共入口薄壳（服务解析 + 降级通道接线）只有两三行，由代码审查保证。
 */
class OwnedExecutionTest {

    /** 一次调度提交的记录：时序参数、任务体与取消计数。 */
    private class RecordedSubmission(val delay: Long, val period: Long, val runnable: Runnable) {
        var cancellations = 0
    }

    /** 一次降级提交的记录。 */
    private class FallbackSubmission(
        val delay: Long,
        val period: Long,
        val executor: PlatformExecutor.PlatformTask.() -> Unit,
    )

    private class FakeScheduler : PlatformScheduler {

        /** 归属判断开关：实体/位置分别控制当前线程是否「拥有」。 */
        var ownsEntities = false
        var ownsLocations = false

        /** 归属判断抛错开关：模拟世界未加载等异常路径。 */
        var ownershipCheckThrows = false

        /** targetOf 抛错开关：模拟实体类型不被平台识别。 */
        var targetOfThrows = false

        /** region 抛错开关：模拟位置世界不可用。 */
        var regionThrows = false

        val entitySubmissions = mutableListOf<RecordedSubmission>()
        val regionSubmissions = mutableListOf<RecordedSubmission>()
        var retiredCallback: Runnable? = null

        private fun scopeOf(submissions: MutableList<RecordedSubmission>): PlatformScheduler.Scope {
            return PlatformScheduler.Scope { delay, period, task ->
                val record = RecordedSubmission(delay, period, task)
                submissions += record
                PlatformScheduler.Task { record.cancellations++ }
            }
        }

        override fun global(): PlatformScheduler.Scope = error("未使用")

        override fun async(): PlatformScheduler.Scope = error("未使用")

        override fun region(location: Location): PlatformScheduler.Scope {
            if (regionThrows) error("世界未加载")
            return scopeOf(regionSubmissions)
        }

        override fun entity(target: PlatformScheduler.EntityTarget, onRetired: Runnable?): PlatformScheduler.Scope {
            retiredCallback = onRetired
            return scopeOf(entitySubmissions)
        }

        override fun targetOf(entity: Any): PlatformScheduler.EntityTarget {
            if (targetOfThrows) throw IllegalArgumentException("实体类型不可识别")
            return object : PlatformScheduler.EntityTarget {}
        }

        override fun isOwnedByCurrentThread(target: PlatformScheduler.EntityTarget): Boolean {
            if (ownershipCheckThrows) error("归属判断失败")
            return ownsEntities
        }

        override fun isOwnedByCurrentThread(location: Location): Boolean {
            if (ownershipCheckThrows) error("归属判断失败")
            return ownsLocations
        }
    }

    /** submit 型降级的记录通道。 */
    private class FallbackChannel : OwnedFallbackSubmit {

        val submissions = mutableListOf<FallbackSubmission>()

        override fun invoke(
            delay: Long,
            period: Long,
            executor: PlatformExecutor.PlatformTask.() -> Unit,
        ): PlatformExecutor.PlatformTask {
            submissions += FallbackSubmission(delay, period, executor)
            return object : PlatformExecutor.PlatformTask {
                override fun cancel() {}
            }
        }

        /** 手动执行最近一条降级提交。 */
        fun runLast() {
            submissions.last().executor(object : PlatformExecutor.PlatformTask {
                override fun cancel() {}
            })
        }
    }

    /** supply 型降级的记录通道。 */
    private class FallbackRunChannel : OwnedFallbackRun {

        val bodies = mutableListOf<() -> Unit>()

        override fun invoke(body: () -> Unit) {
            bodies += body
        }

        /** 手动执行最近一条降级任务体。 */
        fun runLast() {
            bodies.last()()
        }
    }

    private val location = Location("world", 0.0, 64.0, 0.0)

    private fun submitEntity(
        scheduler: PlatformScheduler?,
        delay: Long = 0,
        period: Long = 0,
        onRetired: (() -> Unit)? = null,
        fallback: OwnedFallbackSubmit,
        executor: PlatformExecutor.PlatformTask.() -> Unit,
    ): PlatformExecutor.PlatformTask {
        return submitEntityOwnedCore(scheduler, Any(), delay, period, onRetired, executor, fallback)
    }

    // ----------------------------------------
    // submitEntityOwnedCore
    // ----------------------------------------

    @Test
    @DisplayName("实体归属：已拥有时同步直执且不投递")
    fun entityInlineWhenOwned() {
        val scheduler = FakeScheduler().apply { ownsEntities = true }
        val fallback = FallbackChannel()
        var ran = false
        var receivedTask: PlatformExecutor.PlatformTask? = null

        val handle = submitEntity(scheduler, fallback = fallback) {
            ran = true
            receivedTask = this
        }

        assertTrue(ran)
        assertTrue(scheduler.entitySubmissions.isEmpty())
        assertTrue(fallback.submissions.isEmpty())
        // 内联路径的任务已执行完毕，取消句柄是空操作
        handle.cancel()
        receivedTask?.cancel()
    }

    @Test
    @DisplayName("实体归属：内联直执的异常传播给调用方")
    fun entityInlinePropagatesException() {
        val scheduler = FakeScheduler().apply { ownsEntities = true }
        val fallback = FallbackChannel()
        val boom = IllegalStateException("业务异常")

        val thrown = assertThrows(IllegalStateException::class.java) {
            submitEntity(scheduler, fallback = fallback) { throw boom }
        }

        assertSame(boom, thrown)
        assertTrue(scheduler.entitySubmissions.isEmpty())
    }

    @Test
    @DisplayName("实体归属：未拥有时投递而不就地执行")
    fun entityDispatchesWhenNotOwned() {
        val scheduler = FakeScheduler().apply { ownsEntities = false }
        val fallback = FallbackChannel()
        var ran = false

        submitEntity(scheduler, fallback = fallback) { ran = true }

        assertFalse(ran)
        assertEquals(1, scheduler.entitySubmissions.size)
        assertEquals(0L, scheduler.entitySubmissions[0].delay)
        assertEquals(0L, scheduler.entitySubmissions[0].period)
        assertTrue(fallback.submissions.isEmpty())
        scheduler.entitySubmissions[0].runnable.run()
        assertTrue(ran)
    }

    @Test
    @DisplayName("实体归属：带延时或周期时即使已拥有也必须调度")
    fun entityNeverInlineWithDelayOrPeriod() {
        val scheduler = FakeScheduler().apply { ownsEntities = true }
        val fallback = FallbackChannel()
        var ran = false

        submitEntity(scheduler, delay = 5, fallback = fallback) { ran = true }
        submitEntity(scheduler, period = 5, fallback = fallback) { ran = true }

        assertFalse(ran)
        assertEquals(2, scheduler.entitySubmissions.size)
        assertEquals(5L, scheduler.entitySubmissions[0].delay)
        assertEquals(5L, scheduler.entitySubmissions[1].period)
    }

    @Test
    @DisplayName("实体归属：退休回调接入投递路径，触发时执行用户回调")
    fun entityRetiredCallbackWiredOnDispatchPath() {
        val scheduler = FakeScheduler().apply { ownsEntities = false }
        val fallback = FallbackChannel()
        var retired = 0

        submitEntity(scheduler, onRetired = { retired++ }, fallback = fallback) { }

        val callback = scheduler.retiredCallback
        assertTrue(callback != null)
        callback!!.run()
        assertEquals(1, retired)
    }

    @Test
    @DisplayName("实体归属：内联路径不创建实体作用域，退休回调无从触发")
    fun entityInlineNeverFiresRetired() {
        val scheduler = FakeScheduler().apply { ownsEntities = true }
        val fallback = FallbackChannel()
        var retired = 0

        submitEntity(scheduler, onRetired = { retired++ }, fallback = fallback) { }

        assertNull(scheduler.retiredCallback)
        assertEquals(0, retired)
    }

    @Test
    @DisplayName("实体归属：实体不可包装时降级并透传时序参数")
    fun entityFallsBackWhenNotWrappable() {
        val scheduler = FakeScheduler().apply { targetOfThrows = true }
        val fallback = FallbackChannel()
        var ran = false

        submitEntity(scheduler, delay = 2, period = 3, fallback = fallback) { ran = true }

        assertFalse(ran)
        assertTrue(scheduler.entitySubmissions.isEmpty())
        assertEquals(1, fallback.submissions.size)
        assertEquals(2L, fallback.submissions[0].delay)
        assertEquals(3L, fallback.submissions[0].period)
        fallback.runLast()
        assertTrue(ran)
    }

    @Test
    @DisplayName("实体归属：无调度服务时直接降级")
    fun entityFallsBackWhenSchedulerMissing() {
        val fallback = FallbackChannel()
        var ran = false

        submitEntity(null, fallback = fallback) { ran = true }

        assertFalse(ran)
        assertEquals(1, fallback.submissions.size)
        fallback.runLast()
        assertTrue(ran)
    }

    @Test
    @DisplayName("实体归属：归属判断异常时保守落入投递路径")
    fun entityConservativeWhenOwnershipCheckFails() {
        val scheduler = FakeScheduler().apply {
            ownsEntities = true
            ownershipCheckThrows = true
        }
        val fallback = FallbackChannel()
        var ran = false

        submitEntity(scheduler, fallback = fallback) { ran = true }

        assertFalse(ran)
        assertEquals(1, scheduler.entitySubmissions.size)
        assertTrue(fallback.submissions.isEmpty())
    }

    @Test
    @DisplayName("实体归属：负延时视为零，已拥有时仍可内联直执")
    fun entityNegativeDelayTreatedAsZero() {
        val scheduler = FakeScheduler().apply { ownsEntities = true }
        val fallback = FallbackChannel()
        var ran = false

        submitEntity(scheduler, delay = -1, fallback = fallback) { ran = true }

        assertTrue(ran)
        assertTrue(scheduler.entitySubmissions.isEmpty())
    }

    // ----------------------------------------
    // supplyEntityOwnedCore
    // ----------------------------------------

    private fun <T> supplyEntity(
        scheduler: PlatformScheduler?,
        fallback: OwnedFallbackRun,
        action: () -> T,
    ): java.util.concurrent.CompletableFuture<T> {
        return supplyEntityOwnedCore(scheduler, Any(), action, fallback)
    }

    @Test
    @DisplayName("实体 supply：已拥有时同步执行并就地完成 future")
    fun supplyEntityInlineCompletesSynchronously() {
        val scheduler = FakeScheduler().apply { ownsEntities = true }
        val fallback = FallbackRunChannel()

        val future = supplyEntity(scheduler, fallback) { 42 }

        assertTrue(future.isDone)
        assertFalse(future.isCompletedExceptionally)
        assertEquals(42, future.get())
        assertTrue(scheduler.entitySubmissions.isEmpty())
        assertTrue(fallback.bodies.isEmpty())
    }

    @Test
    @DisplayName("实体 supply：内联路径的异常回填 future 而不传播")
    fun supplyEntityInlineCapturesExceptionIntoFuture() {
        val scheduler = FakeScheduler().apply { ownsEntities = true }
        val fallback = FallbackRunChannel()

        val future = supplyEntity<Any>(scheduler, fallback) { throw IllegalStateException("业务异常") }

        assertTrue(future.isCompletedExceptionally)
        val thrown = assertThrows(ExecutionException::class.java) { future.get() }
        assertEquals("业务异常", thrown.cause?.message)
    }

    @Test
    @DisplayName("实体 supply：未拥有时投递，future 在归属线程执行后才完成")
    fun supplyEntityDispatchesWhenNotOwned() {
        val scheduler = FakeScheduler().apply { ownsEntities = false }
        val fallback = FallbackRunChannel()

        val future = supplyEntity(scheduler, fallback) { 42 }

        assertFalse(future.isDone)
        assertEquals(1, scheduler.entitySubmissions.size)
        assertTrue(fallback.bodies.isEmpty())
        scheduler.entitySubmissions[0].runnable.run()
        assertEquals(42, future.get())
    }

    @Test
    @DisplayName("实体 supply：实体退役时 future 以异常完成而非悬挂")
    fun supplyEntityRetiredCompletesExceptionally() {
        val scheduler = FakeScheduler().apply { ownsEntities = false }
        val fallback = FallbackRunChannel()

        val future = supplyEntity(scheduler, fallback) { 42 }

        assertFalse(future.isDone)
        // 模拟调度器触发退休回调
        scheduler.retiredCallback!!.run()
        assertTrue(future.isCompletedExceptionally)
        val thrown = assertThrows(ExecutionException::class.java) { future.get() }
        assertTrue(thrown.cause is IllegalStateException)
    }

    @Test
    @DisplayName("实体 supply：实体不可包装时降级执行并回填 future")
    fun supplyEntityFallsBackWhenNotWrappable() {
        val scheduler = FakeScheduler().apply { targetOfThrows = true }
        val fallback = FallbackRunChannel()

        val future = supplyEntity(scheduler, fallback) { 42 }

        assertFalse(future.isDone)
        assertTrue(scheduler.entitySubmissions.isEmpty())
        assertEquals(1, fallback.bodies.size)
        fallback.runLast()
        assertEquals(42, future.get())
    }

    @Test
    @DisplayName("实体 supply：无调度服务时降级执行并回填 future")
    fun supplyEntityFallsBackWhenSchedulerMissing() {
        val fallback = FallbackRunChannel()

        val future = supplyEntity(null, fallback) { 42 }

        assertFalse(future.isDone)
        assertEquals(1, fallback.bodies.size)
        fallback.runLast()
        assertEquals(42, future.get())
    }

    // ----------------------------------------
    // submitLocationOwnedCore / supplyLocationOwnedCore
    // ----------------------------------------

    @Test
    @DisplayName("位置归属：已拥有时同步直执且不投递")
    fun locationInlineWhenOwned() {
        val scheduler = FakeScheduler().apply { ownsLocations = true }
        val fallback = FallbackChannel()
        var ran = false

        submitLocationOwnedCore(scheduler, location, 0, 0, { ran = true }, fallback)

        assertTrue(ran)
        assertTrue(scheduler.regionSubmissions.isEmpty())
        assertTrue(fallback.submissions.isEmpty())
    }

    @Test
    @DisplayName("位置归属：未拥有时投递到区域作用域")
    fun locationDispatchesWhenNotOwned() {
        val scheduler = FakeScheduler().apply { ownsLocations = false }
        val fallback = FallbackChannel()
        var ran = false

        submitLocationOwnedCore(scheduler, location, 0, 0, { ran = true }, fallback)

        assertFalse(ran)
        assertEquals(1, scheduler.regionSubmissions.size)
        scheduler.regionSubmissions[0].runnable.run()
        assertTrue(ran)
    }

    @Test
    @DisplayName("位置归属：带延时时即使已拥有也必须调度")
    fun locationNeverInlineWithDelay() {
        val scheduler = FakeScheduler().apply { ownsLocations = true }
        val fallback = FallbackChannel()
        var ran = false

        submitLocationOwnedCore(scheduler, location, 3, 0, { ran = true }, fallback)

        assertFalse(ran)
        assertEquals(1, scheduler.regionSubmissions.size)
    }

    @Test
    @DisplayName("位置归属：区域作用域创建失败时降级")
    fun locationFallsBackWhenRegionFails() {
        val scheduler = FakeScheduler().apply {
            ownsLocations = false
            regionThrows = true
        }
        val fallback = FallbackChannel()
        var ran = false

        submitLocationOwnedCore(scheduler, location, 0, 0, { ran = true }, fallback)

        assertFalse(ran)
        assertTrue(scheduler.regionSubmissions.isEmpty())
        assertEquals(1, fallback.submissions.size)
        fallback.runLast()
        assertTrue(ran)
    }

    @Test
    @DisplayName("位置归属：无调度服务时直接降级")
    fun locationFallsBackWhenSchedulerMissing() {
        val fallback = FallbackChannel()
        var ran = false

        submitLocationOwnedCore(null, location, 0, 0, { ran = true }, fallback)

        assertFalse(ran)
        assertEquals(1, fallback.submissions.size)
        fallback.runLast()
        assertTrue(ran)
    }

    @Test
    @DisplayName("位置 supply：已拥有时同步执行并就地完成 future")
    fun supplyLocationInlineCompletesSynchronously() {
        val scheduler = FakeScheduler().apply { ownsLocations = true }
        val fallback = FallbackRunChannel()

        val future = supplyLocationOwnedCore(scheduler, location, { "结果" }, fallback)

        assertTrue(future.isDone)
        assertEquals("结果", future.get())
        assertTrue(scheduler.regionSubmissions.isEmpty())
    }

    @Test
    @DisplayName("位置 supply：未拥有时投递，区域执行后才完成")
    fun supplyLocationDispatchesWhenNotOwned() {
        val scheduler = FakeScheduler().apply { ownsLocations = false }
        val fallback = FallbackRunChannel()

        val future = supplyLocationOwnedCore(scheduler, location, { "结果" }, fallback)

        assertFalse(future.isDone)
        assertEquals(1, scheduler.regionSubmissions.size)
        scheduler.regionSubmissions[0].runnable.run()
        assertEquals("结果", future.get())
    }

    @Test
    @DisplayName("位置 supply：归属判断异常时保守落入投递路径")
    fun supplyLocationConservativeWhenOwnershipCheckFails() {
        val scheduler = FakeScheduler().apply {
            ownsLocations = true
            ownershipCheckThrows = true
        }
        val fallback = FallbackRunChannel()

        val future = supplyLocationOwnedCore(scheduler, location, { "结果" }, fallback)

        assertFalse(future.isDone)
        assertEquals(1, scheduler.regionSubmissions.size)
        assertTrue(fallback.bodies.isEmpty())
    }

    @Test
    @DisplayName("位置 supply：无调度服务时降级执行并回填 future")
    fun supplyLocationFallsBackWhenSchedulerMissing() {
        val fallback = FallbackRunChannel()

        val future = supplyLocationOwnedCore(null, location, { "结果" }, fallback)

        assertFalse(future.isDone)
        assertEquals(1, fallback.bodies.size)
        fallback.runLast()
        assertEquals("结果", future.get())
    }
}
