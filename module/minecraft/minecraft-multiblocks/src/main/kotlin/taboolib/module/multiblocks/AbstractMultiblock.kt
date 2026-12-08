package taboolib.module.multiblocks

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
        // 对每个方块分别归属执行并并发等待；这不提供跨区原子快照，但不会越权访问区域状态。
        val checks = simulate(anchor, rotation).map { result ->
            val pos = result.worldPosition
            supplyLocationOwned(pos.toLocation(world)) {
                result.stateMatcher.test(world.getBlockAt(pos.x, pos.y, pos.z))
            }
        }
        return checks.all { it.joinPreservingCause() }
    }

    override fun test(world: World, anchor: BlockPos, x: Int, y: Int, z: Int, rotation: MultiblockRotation): Boolean {
        val relativePos = BlockPos(x - offX, y - offY, z - offZ)
        val rotatedPos = relativePos.rotate(rotation)
        val worldPos = anchor + rotatedPos
        val result = simulate(anchor, rotation).find { it.worldPosition == worldPos } ?: return true
        return supplyLocationOwned(worldPos.toLocation(world)) {
            val block = world.getBlockAt(worldPos.x, worldPos.y, worldPos.z)
            result.stateMatcher.test(block)
        }.joinPreservingCause()
    }

    private fun BlockPos.toLocation(world: World): Location {
        return Location(world.name, x.toDouble(), y.toDouble(), z.toDouble())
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
