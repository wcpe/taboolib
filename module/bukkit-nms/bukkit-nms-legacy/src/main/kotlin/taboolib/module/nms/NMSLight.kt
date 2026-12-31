package taboolib.module.nms

import org.bukkit.Bukkit
import org.bukkit.Chunk
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.entity.Player
import taboolib.common.UnsupportedVersionException
import taboolib.common.platform.function.schedulerService
import taboolib.common.platform.function.submitLocationOwned
import taboolib.common.platform.function.supplyLocationOwned
import taboolib.common.util.Location
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import taboolib.module.nms.type.LightType

/**
 * 创建光源
 *
 * @param lightLevel 光照等级
 * @param lightType 光源类型
 * @param update 是否更新区块光照
 * @param viewers 可见玩家
 */
@Deprecated("停止维护")
fun Block.createLight(
    lightLevel: Int,
    lightType: LightType = LightType.ALL,
    update: Boolean = true,
    viewers: Collection<Player> = Bukkit.getOnlinePlayers(),
): Boolean {
    if (MinecraftVersion.isLower(MinecraftVersion.V1_12)) {
        throw UnsupportedVersionException()
    }
    return supplyLocationOwned(ownedLocation()) {
        if (nmsProxy<NMSLight>().getRawLightLevel(this, lightType) > lightLevel) {
            nmsProxy<NMSLight>().deleteLight(this, lightType)
        }
        val result = nmsProxy<NMSLight>().createLight(this, lightType, lightLevel)
        if (update) {
            updateLightForViewers(lightType, viewers)
        }
        result
    }.joinPreservingCause()
}

/**
 * 删除光源
 *
 * @param lightType 光源类型
 * @param update 是否更新区块光照
 * @param viewers 可见玩家
 */
@Deprecated("停止维护")
fun Block.deleteLight(
    lightType: LightType = LightType.ALL,
    update: Boolean = true,
    viewers: Collection<Player> = Bukkit.getOnlinePlayers(),
): Boolean {
    if (MinecraftVersion.isLower(MinecraftVersion.V1_12)) {
        throw UnsupportedVersionException()
    }
    return supplyLocationOwned(ownedLocation()) {
        val result = nmsProxy<NMSLight>().deleteLight(this, lightType)
        if (update) {
            updateLightForViewers(lightType, viewers)
        }
        result
    }.joinPreservingCause()
}

/**
 * 更新光照
 */
@Deprecated("停止维护")
fun Block.updateLight(lightType: LightType, viewers: Collection<Player>) {
    updateLightForViewers(lightType, viewers)
}

private fun Block.updateLightForViewers(lightType: LightType, viewers: Collection<Player>) {
    supplyLocationOwned(ownedLocation()) {
        if (MinecraftVersion.isUniversal) {
            nmsProxy<NMSLight>().updateLightUniversal(this, lightType, viewers)
        } else {
            // 更新邻边区块 (为了防止光只在一个区块的尴尬局面)
            (-1..1).forEach { x ->
                (-1..1).forEach { z ->
                    updateLightChunkOwned(world, chunk.x + x, chunk.z + z, y, viewers)
                }
            }
        }
    }.joinPreservingCause()
}

private fun updateLightChunkOwned(world: World, chunkX: Int, chunkZ: Int, y: Int, viewers: Collection<Player>) {
    val location = Location(world.name, chunkX * 16 + 8.0, y.toDouble(), chunkZ * 16 + 8.0)
    val update = {
        nmsProxy<NMSLight>().updateLight(world.getChunkAt(chunkX, chunkZ), viewers)
    }
    val owned = schedulerService?.let { scheduler ->
        runCatching { scheduler.isOwnedByCurrentThread(location) }.getOrDefault(false)
    } ?: true
    if (owned) {
        update()
    } else {
        // 邻接区块可能属于其他 Folia 区域。同步 API 不能跨区等待，
        // 投递到邻接区块所属区域执行；普通 Bukkit 主线程拥有全部位置，仍同步执行。
        submitLocationOwned(location) {
            update()
        }
    }
}

private fun Block.ownedLocation(): Location {
    return Location(world.name, x.toDouble(), y.toDouble(), z.toDouble())
}

private fun <T> CompletableFuture<T>.joinPreservingCause(): T {
    if (Bukkit.isPrimaryThread() && !isDone) {
        error("同步光照操作不能跨 Folia 区域等待；请在非 tick 线程调用，或先切换到目标位置所属区域")
    }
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

abstract class NMSLight {

    abstract fun createLight(block: Block, lightType: LightType, lightLevel: Int): Boolean

    abstract fun deleteLight(block: Block, lightType: LightType): Boolean

    abstract fun getRawLightLevel(block: Block, lightType: LightType): Int

    abstract fun setRawLightLevel(block: Block, lightType: LightType, lightLevel: Int)

    abstract fun recalculateLight(block: Block, lightType: LightType)

    abstract fun recalculateLightAround(block: Block, lightType: LightType, lightLevel: Int)

    abstract fun updateLight(chunk: Chunk, viewers: Collection<Player>)

    abstract fun updateLightUniversal(block: Block, lightType: LightType, viewers: Collection<Player>)
}