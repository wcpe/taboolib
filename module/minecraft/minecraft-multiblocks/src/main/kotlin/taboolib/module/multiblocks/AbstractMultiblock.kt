package taboolib.module.multiblocks

import org.bukkit.Bukkit
import org.bukkit.World
import taboolib.common.platform.function.supplyLocationOwned
import taboolib.common.util.Location
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException

/**
 * 多方块结构的抽象基类
 *
 * 实现通用的验证逻辑和旋转检测。
 * 子类只需实现 [simulate] 和 [size] 即可。
 *
 * @author FxRayHughes
 * @since 2026/3/30
 */
abstract class AbstractMultiblock : IMultiblock {

    override var id: String = ""
    override var symmetrical: Boolean = false

    /** '0' 锚点在图案中的坐标 */
    protected var offX: Int = 0
    protected var offY: Int = 0
    protected var offZ: Int = 0

    override fun offset(x: Int, y: Int, z: Int): IMultiblock {
        offX = x
        offY = y
        offZ = z
        return this
    }

    override fun validate(world: World, anchor: BlockPos): MultiblockRotation? {
        val rotations = if (symmetrical) listOf(MultiblockRotation.NONE) else MultiblockRotation.ALL
        for (rotation in rotations) {
            if (validate(world, anchor, rotation)) {
                return rotation
            }
        }
        return null
    }

    override fun validate(world: World, anchor: BlockPos, rotation: MultiblockRotation): Boolean {
        // 多方块可能横跨多个 Folia 区域，不能只按锚点归属读取全部方块。
        // 同步 API 逐个检查：第一个不匹配就停止，避免继续触碰其余区块；
        // 若需要在 tick 线程上等待其他区域，则必须失败而不是造成区域线程互相等待。
        val results = simulate(anchor, rotation)
        if (results.isEmpty()) {
            return true
        }
        // 先检查首个方块：若不匹配直接返回，不触碰其余区块。
        if (!checkBlock(world, results.first()).joinForSyncValidation()) {
            return false
        }
        // 首个方块匹配后并行投递其余检查。非 tick 线程可以安全等待；同一区域内的任务仍会内联完成，
        // 跨区域检查在 tick 线程上会由 joinForSyncValidation 明确拒绝。
        return results.drop(1).map { checkBlock(world, it) }.all { it.joinForSyncValidation() }
    }

    /**
     * 异步验证指定旋转方向是否存在该结构。
     *
     * 跨 Folia 区域的结构无法用同步 API 安全等待出结果；调用方在 tick 线程上
     * 需要检查这类结构时应使用本方法。并行检查不提供跨区原子快照。
     */
    override fun validateAsync(world: World, anchor: BlockPos, rotation: MultiblockRotation): CompletableFuture<Boolean> {
        val checks = simulate(anchor, rotation).map { checkBlock(world, it) }
        if (checks.isEmpty()) {
            return CompletableFuture.completedFuture(true)
        }
        return CompletableFuture.allOf(*checks.toTypedArray()).thenApply {
            checks.all { it.joinPreservingCause() }
        }
    }

    override fun test(world: World, anchor: BlockPos, x: Int, y: Int, z: Int, rotation: MultiblockRotation): Boolean {
        val relativePos = BlockPos(x - offX, y - offY, z - offZ)
        val rotatedPos = relativePos.rotate(rotation)
        val worldPos = anchor + rotatedPos
        val result = simulate(anchor, rotation).find { it.worldPosition == worldPos } ?: return true
        return supplyLocationOwned(worldPos.toLocation(world)) {
            val block = world.getBlockAt(worldPos.x, worldPos.y, worldPos.z)
            result.stateMatcher.test(block)
        }.joinForSyncValidation()
    }


    private fun checkBlock(world: World, result: SimulateResult): CompletableFuture<Boolean> {
        val pos = result.worldPosition
        return supplyLocationOwned(pos.toLocation(world)) {
            result.stateMatcher.test(world.getBlockAt(pos.x, pos.y, pos.z))
        }
    }

    private fun BlockPos.toLocation(world: World): Location {
        return Location(world.name, x.toDouble(), y.toDouble(), z.toDouble())
    }


    private fun <T> CompletableFuture<T>.joinForSyncValidation(): T {
        if (Bukkit.isPrimaryThread() && !isDone) {
            error("同步结构验证不能跨 Folia 区域等待；请在非 tick 线程调用或使用 validateAsync")
        }
        return joinPreservingCause()
    }

    private fun <T> CompletableFuture<T>.joinPreservingCause(): T {
        return try {
            join()
        } catch (exception: CompletionException) {
            when (val cause = exception.cause) {
                is RuntimeException -> throw cause
                is Error -> throw cause
                else -> throw exception
            }
        }
    }
}
