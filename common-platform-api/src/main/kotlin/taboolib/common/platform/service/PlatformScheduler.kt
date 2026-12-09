package taboolib.common.platform.service

import taboolib.common.Inject
import taboolib.common.platform.PlatformService
import taboolib.common.util.Location

/**
 * 由调用方指定任务的所有者，平台实现负责把任务送到对应线程。
 *
 * 目前只有 Bukkit（含 Folia）提供服务实例，通过
 * [taboolib.common.platform.function.schedulerService] 获取时在其它平台上为 null，
 * 跨平台代码需要判空并降级到 [taboolib.common.platform.function.executorService]。
 */
@Inject
@PlatformService
interface PlatformScheduler {

    /** 服务器范围的任务，不用于访问 Folia 的区域或实体状态。 */
    fun global(): Scope

    /** 不访问游戏世界或实体状态的任务。 */
    fun async(): Scope

    /**
     * 平台是否采用区域化线程模型（目前仅 Folia 为 true）。
     *
     * 跨平台模块可用它区分「为了区域归属必须切线程」与「普通 Bukkit 上的既有调度习惯」，
     * 避免为了兼容 Folia 而改变旧 Bukkit 的调用线程语义。默认 false。
     */
    fun isRegionized(): Boolean = false

    /** 位置所属区域的任务；普通 Bukkit 上使用主线程。目标位置在此处快照。 */
    fun region(location: Location): Scope

    /**
     * 在实体所属线程执行，跨区时跟随实体。
     *
     * 后端拒绝接收任务时（参数非法、插件已禁用等）抛出异常；实体在提交时即已失效，
     * 或任务已入队后才失效，都只通过 [onRetired] 通知，不抛出异常。
     *
     * [onRetired] 可能在任意线程被同步或异步调用，只做轻量清理：不访问世界或实体，
     * 不阻塞，也不要假定当时处于主线程。未提供 [onRetired] 时调用方无法感知实体失效。
     */
    fun entity(target: EntityTarget, onRetired: Runnable?): Scope

    /** 不关心实体失效通知的写法，等价于 [entity] 传入 `null`。 */
    fun entity(target: EntityTarget): Scope = entity(target, null)

    /**
     * 把平台原生实体对象包装为调度目标 [EntityTarget]，供 [entity] 使用。
     *
     * 跨平台调用方通常传入 [taboolib.common.platform.ProxyCommandSender.origin]；
     * 参数必须是当前平台认识的实体类型（Bukkit 上是 `org.bukkit.entity.Entity`），
     * 否则抛出 [IllegalArgumentException]。本方法只包装引用，不进行实体查找或读取实体状态。
     */
    fun targetOf(entity: Any): EntityTarget

    /**
     * 当前线程是否已经拥有 [target] 实体：拥有时在该线程上直接读写实体状态是合法的，
     * 调度方可以把「立即执行」的任务就地内联而无需投递。
     *
     * Folia 下等价于 `Bukkit.isOwnedByCurrentRegion(entity)`——实体不在任何区域
     * （已退役/已移除）时返回 false；普通 Bukkit 下等价于主线程判断。
     *
     * 默认实现返回 false（保守语义：永不内联、总是投递）。投递永远安全，只是失去
     * 「已在归属线程」时同步直执的快速路径，因此未覆盖本方法的下游实现不会出错。
     * 本方法只做线程归属判断，不读取实体的其他状态。
     */
    fun isOwnedByCurrentThread(target: EntityTarget): Boolean = false

    /**
     * 当前线程是否已经拥有 [location] 位置所属区域，语义同 [isOwnedByCurrentThread] 的实体变体。
     *
     * 位置归属判断可能需要位置的世界已加载（Folia 下需要确定区域）；世界不可用时
     * 实现可以抛出异常，调用方应当保守地按「不拥有」处理并落入投递路径。
     */
    fun isOwnedByCurrentThread(location: Location): Boolean = false

    /** 由平台适配器包装的实体引用，不进行实体查找。 */
    interface EntityTarget

    fun interface Task {
        fun cancel()
    }

    class Scope(private val submit: (Long, Long, Runnable) -> Task) {

        /**
         * 提交任务，不在提交线程内联执行。参数单位为 tick；周期为 0 表示执行一次。
         * Folia 的异步调度按每 tick 50 毫秒换算，不随服务器 TPS 变化；
         * tick 过大导致换算溢出时抛出 [ArithmeticException]。
         * 周期任务在 Folia 上要求初始延时不小于 1 tick，delay 为 0 时按 1 tick（50 毫秒）起跳。
         */
        fun schedule(delayTicks: Long = 0, periodTicks: Long = 0, task: Runnable): Task {
            require(delayTicks >= 0) { "调度延时不能为负数" }
            require(periodTicks >= 0) { "调度周期不能为负数" }
            return submit(delayTicks, periodTicks, task)
        }
    }
}
