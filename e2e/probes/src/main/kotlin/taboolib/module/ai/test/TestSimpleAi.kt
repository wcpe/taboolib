package taboolib.module.ai.test

import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.entity.EntityType
import org.bukkit.entity.Villager
import org.tabooproject.reflex.Reflex.Companion.getProperty
import org.tabooproject.reflex.Reflex.Companion.invokeMethod
import org.tabooproject.reflex.Reflex.Companion.setProperty
import taboolib.common.Test
import taboolib.common.platform.function.schedulerService
import taboolib.common.platform.function.submitEntityOwned
import taboolib.common.platform.function.submitLocationOwned
import taboolib.common.platform.function.supplyLocationOwned
import taboolib.module.ai.*
import taboolib.module.nms.MinecraftVersion
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * TabooLib
 * taboolib.test.TestSimpleAi
 *
 * @author 坏黑
 * @since 2023/8/4 02:32
 */
object TestSimpleAi : Test() {

    override fun check(): List<Result> {
        val worlds = snapshotWorlds()
        if (worlds.isEmpty()) {
            return listOf(Failure.of("AI:NO_WORLD"))
        }
        val world = worlds[0]
        val spawn = world.spawnLocation
        // 玩家引用在全局车道快照；实体位置属实体状态，在实体归属线程取一次快照后传递，
        // 避免在 mob 所属区域线程内跨区直读玩家位置。
        val onlinePlayer = snapshotOnlinePlayer()
        val playerLocation = onlinePlayer?.let { player ->
            taboolib.common.platform.function.supplyEntityOwned(player) { player.location }.get(10, TimeUnit.SECONDS)
        }
        val ownedLocation = taboolib.common.util.Location(world.name, spawn.x, spawn.y, spawn.z)
        val pending = mutableListOf<CompletableFuture<Result>>()
        val arena = if (onlinePlayer == null && MinecraftVersion.isHigherOrEqual(MinecraftVersion.V1_14)
            && schedulerService?.isRegionized() == false
        ) {
            SpawnArea(world, spawn, ownedLocation)
        } else null
        try {
            val results = supplyLocationOwned(ownedLocation) {
                arena?.prepare()
                checkInOwnedRegion(world, onlinePlayer, playerLocation, pending, arena)
            }.get(30, TimeUnit.SECONDS)
            // 在测试线程等待，不阻塞实体或区域调度器。
            return results + pending.map { it.get(15, TimeUnit.SECONDS) }
        } finally {
            // 即使等待超时，清理仍通过同一调度器排在准备任务之后。
            if (arena != null) supplyLocationOwned(ownedLocation) { arena.release() }.get(10, TimeUnit.SECONDS)
        }
    }

    /** 无人服的出生区块可能卸载。将整块 9×5 的场地放在同一块中心，确保村民和目标一起更新。 */
    private class SpawnArea(val world: World, val spawn: Location, val owner: taboolib.common.util.Location) {
        private val x = spawn.blockX shr 4
        private val z = spawn.blockZ shr 4
        private var added = false
        private val villagers = mutableListOf<Villager>()

        fun prepare() {
            if (!world.isChunkForceLoaded(x, z)) {
                world.setChunkForceLoaded(x, z, true)
                added = true
            }
            // 旧 Paper 在中心区块周围两圈都就绪后才更新实体。仅中心保留强制加载票。
            val radius = if (MinecraftVersion.isLowerOrEqual(MinecraftVersion.V1_18)) 2 else 0
            for (dx in -radius..radius) {
                for (dz in -radius..radius) {
                    world.getChunkAt(x + dx, z + dz)
                }
            }
        }

        fun origin() = Location(world, x * 16 + 8.5, spawn.y, z * 16 + 8.5)

        fun spawnVillager(at: Location): Villager {
            val entity = world.spawnEntity(at.clone().add(0.0, 1.0, 0.0), EntityType.VILLAGER) as Villager
            villagers += entity
            return entity
        }

        fun release() {
            try {
                villagers.filterNot { it.isDead }.forEach { it.remove() }
            } finally {
                if (added) world.setChunkForceLoaded(x, z, false)
            }
        }
    }

    private fun checkInOwnedRegion(
        world: World,
        onlinePlayer: org.bukkit.entity.Player?,
        playerLocation: Location?,
        pending: MutableList<CompletableFuture<Result>>,
        arena: SpawnArea?,
    ): List<Result> {
        fun spawnVillager(at: Location): Villager {
            return arena?.spawnVillager(at) ?: world.spawnEntity(at, EntityType.VILLAGER) as Villager
        }

        fun state(entity: Villager): String {
            val position = entity.location
            val ground = position.clone().subtract(0.0, 1.0, 0.0).block.type
            return "有效=${entity.isValid}，存活刻数=${entity.ticksLived}，落地=${entity.isOnGround}，高度=${position.y}，脚下=$ground"
        }

        fun observe(entity: Villager, name: String, delay: Long, waitForGround: Boolean = false, action: () -> Unit) {
            val future = CompletableFuture<Result>()
            pending += future
            fun verify(after: Long) {
                submitEntityOwned(entity, delay = after, onRetired = {
                    future.complete(Failure.of(name, "测试实体提前退役"))
                }) {
                    future.complete(sandbox(name) { action() })
                }
            }
            if (arena == null) {
                verify(delay)
                return
            }
            // 仅限非分区的无人服。刚加载的区块内，村民可能尚未有效，直接提交会错误触发退役回调。
            // 通过场地所属线程等待实体真正开始更新，再把断言交给实体调度器执行一次。
            var remaining = 200
            submitLocationOwned(arena.owner, delay = delay, period = 1L) {
                val ready = entity.isValid && entity.ticksLived >= delay && (!waitForGround || entity.isOnGround)
                if (!ready && remaining-- > 0) return@submitLocationOwned
                cancel()
                if (ready) {
                    verify(0)
                } else {
                    future.complete(Failure.of(name, "等待实体更新超时，${state(entity)}"))
                }
            }
        }

        val results = arrayListOf<Result>()
        // 生成实体
        val mob = spawnVillager(world.spawnLocation)
        try {
            mob.isInvulnerable = true
        } catch (_: Throwable) {
        }
        val resetSelectors = {
            mob.clearGoalAi()
            mob.clearTargetAi()
        }
        val testAi = object : SimpleAi() {

            override fun shouldExecute(): Boolean {
                return false
            }
        }
        // 1.17+ 的 Reflex 才会执行字段重映射，旧版需直接读取 ControllerLook 的实际字段。
        val controllerLookRemap = MinecraftVersion.isUniversal
        val controllerWantedX = if (controllerLookRemap) "wantedX" else "e"
        val controllerWantedY = if (controllerLookRemap) "wantedY" else "f"
        val controllerWantedZ = if (controllerLookRemap) "wantedZ" else "g"
        // 测试功能
        results += sandbox("AI:clearAi()") {
            try {
                resetSelectors()
                check(mob.getGoalAi().none())
                check(mob.getTargetAi().none())
            } finally {
                resetSelectors()
            }
        }
        results += sandbox("AI:goalSelectorRoundTrip") {
            try {
                resetSelectors()
                mob.addGoalAi(testAi, 7)
                val goals = mob.getGoalAi().toList()
                check(goals.size == 1)
                mob.setGoalAi(goals)
                check(mob.getGoalAi().count() == 1)
                mob.removeGoalAi(7)
                check(mob.getGoalAi().none())
            } finally {
                resetSelectors()
            }
        }
        results += sandbox("AI:targetSelectorRoundTrip") {
            try {
                resetSelectors()
                mob.addTargetAi(testAi, 9)
                val goals = mob.getTargetAi().toList()
                check(goals.size == 1)
                mob.setTargetAi(goals)
                check(mob.getTargetAi().count() == 1)
                mob.removeTargetAi(9)
                check(mob.getTargetAi().none())
            } finally {
                resetSelectors()
            }
        }
        results += sandbox("AI:replaceGoalAi(priority)") {
            try {
                resetSelectors()
                mob.addGoalAi(testAi, 7)
                val original = mob.getGoalAi().single()
                mob.replaceGoalAi(object : SimpleAi() {

                    override fun shouldExecute(): Boolean {
                        return false
                    }
                }, 7)
                val goals = mob.getGoalAi().toList()
                check(goals.size == 1)
                check(goals.single() !== original)
                mob.removeGoalAi(7)
                check(mob.getGoalAi().none())
            } finally {
                resetSelectors()
            }
        }
        results += sandbox("AI:replaceTargetAi(priority)") {
            try {
                resetSelectors()
                mob.addTargetAi(testAi, 9)
                val original = mob.getTargetAi().single()
                mob.replaceTargetAi(object : SimpleAi() {

                    override fun shouldExecute(): Boolean {
                        return false
                    }
                }, 9)
                val goals = mob.getTargetAi().toList()
                check(goals.size == 1)
                check(goals.single() !== original)
                mob.removeTargetAi(9)
                check(mob.getTargetAi().none())
            } finally {
                resetSelectors()
            }
        }
        results += sandbox("AI:replaceGoalAi(name)") {
            try {
                resetSelectors()
                mob.addGoalAi(testAi, 7)
                val original = mob.getGoalAi().single()
                mob.replaceGoalAi(object : SimpleAi() {

                    override fun shouldExecute(): Boolean {
                        return false
                    }
                }, 11, testAi.javaClass.name)
                val goals = mob.getGoalAi().toList()
                check(goals.size == 1)
                check(goals.single() !== original)
                mob.removeGoalAi(11)
                check(mob.getGoalAi().none())
            } finally {
                resetSelectors()
            }
        }
        results += sandbox("AI:replaceTargetAi(name)") {
            try {
                resetSelectors()
                mob.addTargetAi(testAi, 9)
                val original = mob.getTargetAi().single()
                mob.replaceTargetAi(object : SimpleAi() {

                    override fun shouldExecute(): Boolean {
                        return false
                    }
                }, 13, testAi.javaClass.name)
                val goals = mob.getTargetAi().toList()
                check(goals.size == 1)
                check(goals.single() !== original)
                mob.removeTargetAi(13)
                check(mob.getTargetAi().none())
            } finally {
                resetSelectors()
            }
        }
        results += sandbox("AI:removeGoalAi(name)") {
            try {
                resetSelectors()
                mob.addGoalAi(testAi, 7)
                mob.removeGoalAi(testAi.javaClass.name)
                check(mob.getGoalAi().none())
            } finally {
                resetSelectors()
            }
        }
        results += sandbox("AI:removeTargetAi(name)") {
            try {
                resetSelectors()
                mob.addTargetAi(testAi, 9)
                mob.removeTargetAi(testAi.javaClass.name)
                check(mob.getTargetAi().none())
            } finally {
                resetSelectors()
            }
        }
        results += sandbox("AI:navigationMove(Location)") {
            val origin = prepareNavigationLocation(world, playerLocation, arena)
            if (arena != null) origin.subtract(0.0, 0.0, 1.0)
            val navigationEntity = spawnVillager(origin)
            // Paper/Folia 都可能拒绝为同 tick 内尚未完成落地的新实体创建路径，等待实体稳定后验证真实导航行为。
            observe(navigationEntity, "AI:位置导航", 10, waitForGround = true) {
                try {
                    if (MinecraftVersion.isLower(MinecraftVersion.V1_14)) {
                        pathfinderExecutor.getEntityInsentient(navigationEntity).setProperty("onGround", true, remap = false)
                    }
                    val target = origin.clone().add(2.0, 0.0, 0.0)
                    val moved = navigationEntity.navigationMove(target)
                    val reached = moved && navigationEntity.navigationReach()
                    check(moved && reached) { "位置导航失败，移动=$moved，可达=$reached，${state(navigationEntity)}" }
                } finally {
                    navigationEntity.remove()
                }
            }
        }
        results += sandbox("AI:navigationMove(LivingEntity)") {
            val origin = prepareNavigationLocation(world, playerLocation, arena)
            val navigationEntity = spawnVillager(origin)
            val target = spawnVillager(origin.clone().add(3.0, 0.0, 0.0))
            // 等待导航实体与目标实体进入可寻路状态，避免把服务端实体初始化差异当作 API 失败。
            observe(navigationEntity, "AI:实体导航", 10, waitForGround = true) {
                try {
                    if (MinecraftVersion.isLower(MinecraftVersion.V1_14)) {
                        pathfinderExecutor.getEntityInsentient(navigationEntity).setProperty("onGround", true, remap = false)
                    }
                    val moved = navigationEntity.navigationMove(target)
                    check(moved) { "实体导航失败，${state(navigationEntity)}，目标有效=${target.isValid}" }
                } finally {
                    navigationEntity.remove()
                    target.remove()
                }
            }
        }
        // results += sandbox("AI:navigationReach()") { villager.navigationReach() }
        results += sandbox("AI:controllerLookAt(Location)") {
            try {
                resetSelectors()
                val target = mob.location.clone().add(1.0, 2.0, 3.0)
                mob.controllerLookAt(target)
                val controller = pathfinderExecutor.getControllerLook(mob)
                check(controller.getProperty<Double>(controllerWantedX, remap = controllerLookRemap) == target.x)
                check(controller.getProperty<Double>(controllerWantedY, remap = controllerLookRemap) == target.y)
                check(controller.getProperty<Double>(controllerWantedZ, remap = controllerLookRemap) == target.z)
            } finally {
                resetSelectors()
            }
        }
        results += if (onlinePlayer == null) {
            Unsupported("AI 的玩家目标检查需要在线玩家")
        } else sandbox("AI:controllerLookAt(Entity)") {
            try {
                resetSelectors()
                val target = onlinePlayer
                val targetLocation = playerLocation ?: error("AI player target location is unavailable")
                mob.controllerLookAt(target)
                val controller = pathfinderExecutor.getControllerLook(mob)
                check(controller.getProperty<Double>(controllerWantedX, remap = controllerLookRemap) == targetLocation.x)
                check(controller.getProperty<Double>(controllerWantedZ, remap = controllerLookRemap) == targetLocation.z)
            } finally {
                resetSelectors()
            }
        }
        results += sandbox("AI:controllerJumpReady()") {
            try {
                resetSelectors()
                mob.controllerJumpReady()
                check(mob.controllerJumpCurrent())
            } finally {
                resetSelectors()
            }
        }
        results += sandbox("AI:controllerJumpCurrent()") {
            try {
                resetSelectors()
                mob.controllerJumpReady()
                check(mob.controllerJumpCurrent())
            } finally {
                resetSelectors()
            }
        }
        results += sandbox("AI:lifecycle") {
            val lifecycleEntity = spawnVillager(prepareNavigationLocation(world, playerLocation, arena).add(0.0, 0.0, 1.0))
            lifecycleEntity.clearGoalAi()
            var didShouldExecute = false
            var didContinueExecute = false
            var didStartTask = false
            var didUpdateTask = false
            var didResetTask = false
            val lifecycleAi = object : SimpleAi() {

                override fun shouldExecute(): Boolean {
                    didShouldExecute = true
                    return true
                }

                override fun continueExecute(): Boolean {
                    didContinueExecute = true
                    return !didUpdateTask
                }

                override fun startTask() {
                    didStartTask = true
                }

                override fun updateTask() {
                    didUpdateTask = true
                }

                override fun resetTask() {
                    didResetTask = true
                }
            }
            lifecycleEntity.addGoalAi(lifecycleAi, 0)
            if (MinecraftVersion.isLower(MinecraftVersion.V1_14)) {
                // 旧 Paper 的实体激活优化不会稳定驱动测试实体，直接 tick 真实 GoalSelector 验证生命周期。
                val selector = pathfinderExecutor.getGoalSelector(lifecycleEntity)
                val tickMethod = if (MinecraftVersion.isEqual(MinecraftVersion.V1_12)) "a" else "doTick"
                repeat(10) { selector.invokeMethod<Void>(tickMethod, remap = false) }
            }
            // continueExecute 返回 false 后，由 NMS GoalSelector 真实触发 resetTask。
            observe(lifecycleEntity, "AI:目标生命周期", 40) {
                try {
                    check(didShouldExecute && didContinueExecute && didStartTask && didUpdateTask && didResetTask) { "目标生命周期未达到预期" }
                } finally {
                    lifecycleEntity.clearGoalAi()
                    lifecycleEntity.remove()
                }
            }
        }
        return try {
            results
        } finally {
            resetSelectors()
            mob.remove()
        }
    }

    private fun prepareNavigationLocation(world: World, playerLocation: Location?, arena: SpawnArea?): Location {
        val anchor = playerLocation ?: world.spawnLocation
        val minHeight = if (MinecraftVersion.isUniversal) world.minHeight else 0
        val y = anchor.blockY.coerceIn(minHeight + 2, world.maxHeight - 3)
        val origin = arena?.origin()?.apply { this.y = y.toDouble() } ?: Location(world, anchor.blockX + 4.5, y.toDouble(), anchor.blockZ + 0.5)
        for (x in origin.blockX - 4..origin.blockX + 4) {
            for (z in origin.blockZ - 2..origin.blockZ + 2) {
                world.getBlockAt(x, y - 1, z).type = Material.STONE
                world.getBlockAt(x, y, z).type = Material.AIR
                world.getBlockAt(x, y + 1, z).type = Material.AIR
                if (arena != null) world.getBlockAt(x, y + 2, z).type = Material.AIR
            }
        }
        return origin
    }
}
