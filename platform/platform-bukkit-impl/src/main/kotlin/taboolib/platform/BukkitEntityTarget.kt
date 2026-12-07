package taboolib.platform

import org.bukkit.entity.Entity
import taboolib.common.platform.service.PlatformScheduler.EntityTarget

/**
 * 实体调度目标的创建、校验与解包。
 *
 * 与调度后端的选择（[schedulerBackend]，依赖 `Folia.isFolia` 探测）无关：
 * 实体如何被包装成可解包的 [EntityTarget]，不涉及具体用哪个后端调度。
 * 独立成文件是为了让这层纯逻辑可脱离后端初始化单独加载与测试——
 * Kotlin 文件外观类一旦初始化会连带执行同文件全部顶层声明，
 * 若与 `schedulerBackend` 同文件，纯校验逻辑也会被后端初始化（含服务端探测）牵连。
 */

/** 把现有实体绑定到调度作用域，不读取实体的位置，也不查找实体。 */
fun Entity.asSchedulerTarget(): EntityTarget = BukkitEntityTarget(this)

private class BukkitEntityTarget(val entity: Entity) : EntityTarget

internal fun EntityTarget.requireBukkitEntity(): Entity {
    return requireNotNull((this as? BukkitEntityTarget)?.entity) { "需要由 Bukkit 实体创建的调度目标" }
}

/**
 * [taboolib.common.platform.service.PlatformScheduler.targetOf] 在 Bukkit 平台的统一实现：
 * 把原生实体校验并包装为调度目标。两个后端（Folia / 普通 Bukkit）共用——包装行为与调度后端无关。
 */
internal fun bukkitTargetOf(entity: Any): EntityTarget {
    require(entity is Entity) { "实体调度目标必须是 org.bukkit.entity.Entity，实际为 ${entity.javaClass.name}" }
    return entity.asSchedulerTarget()
}
