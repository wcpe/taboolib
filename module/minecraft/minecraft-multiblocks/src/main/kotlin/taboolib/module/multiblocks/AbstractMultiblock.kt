package taboolib.module.multiblocks

import org.bukkit.Bukkit
import org.bukkit.World
import taboolib.common.platform.function.schedulerService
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
        // 同步 API 逐区域推进：每个区域只投递一次任务，并在首个不匹配处停止，
        // 既不逐方块等待 tick，也不会在不匹配后继续触碰其余区块。
        var pending = simulate(anchor, rotation)
        while (pending.isNotEmpty()) {
            val first = pending.first()
            val regionCheck = supplyLocationOwned(first.worldPosition.toLocation(world)) {
                checkOwnedRegion(world, pending)
            }
            val result = regionCheck.joinForSyncValidation()
            if (!result.matched) {
                return false
            }
            if (result.remaining.size == pending.size) {
                error("无法确定结构方块所属区域，同步结构验证中止")
            }
            pending = result.remaining
        }
        return true
    }

    /**
     * 异步验证指定旋转方向是否存在该结构。
     *
     * 跨 Folia 区域的结构无法用同步 API 安全等待出结果；调用方在 tick 线程上
     * 需要检查这类结构时应使用本方法。逐区域检查不提供跨区原子快照。
     */
    override fun validateAsync(world: World, anchor: BlockPos, rotation: MultiblockRotation): CompletableFuture<Boolean> {
        return validateRegionsAsync(world, simulate(anchor, rotation))
    }

    private fun validateRegionsAsync(world: World, pending: List<SimulateResult>): CompletableFuture<Boolean> {
        if (pending.isEmpty()) {
            return CompletableFuture.completedFuture(true)
        }
        val first = pending.first()
        return supplyLocationOwned(first.worldPosition.toLocation(world)) {
            checkOwnedRegion(world, pending)
        }.thenCompose { result ->
            when {
                !result.matched -> CompletableFuture.completedFuture(false)
                result.remaining.size == pending.size -> throw IllegalStateException("无法确定结构方块所属区域，异步结构验证中止")
                else -> validateRegionsAsync(world, result.remaining)
            }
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



    private fun checkOwnedRegion(world: World, results: List<SimulateResult>): RegionCheckResult {
        val scheduler = schedulerService
        val remaining = ArrayList<SimulateResult>()
        for (result in results) {
            val pos = result.worldPosition
            val location = pos.toLocation(world)
            val owned = scheduler == null || runCatching { scheduler.isOwnedByCurrentThread(location) }.getOrDefault(false)
            if (!owned) {
                remaining += result
                continue
            }
            if (!result.stateMatcher.test(world.getBlockAt(pos.x, pos.y, pos.z))) {
                return RegionCheckResult(false, emptyList())
            }
        }
        return RegionCheckResult(true, remaining)
    }

    private data class RegionCheckResult(val matched: Boolean, val remaining: List<SimulateResult>)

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
