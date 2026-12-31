package taboolib.module.nms.test

import org.bukkit.Bukkit
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.EntityType
import org.bukkit.entity.Villager
import org.bukkit.inventory.meta.BookMeta
import org.bukkit.potion.PotionEffectType
import org.bukkit.potion.PotionType
import taboolib.common.Test
import taboolib.common.platform.function.supplyLocationOwned
import taboolib.library.xseries.XMaterial
import taboolib.module.nms.MinecraftVersion
import taboolib.module.nms.getDisplayName
import taboolib.module.nms.getI18nName
import taboolib.module.nms.getKey
import taboolib.module.nms.getLanguageKey
import taboolib.module.nms.getName
import taboolib.platform.util.buildItem
import taboolib.platform.util.modifyMeta
import java.util.concurrent.TimeUnit

/**
 * TabooLib
 * taboolib.test.nms_util.TestNMSI18n
 *
 * @author 坏黑
 * @since 2023/8/5 00:56
 */
// 特意验证旧版 Bukkit 的字符串接口，兼容未提供组件接口的服务端。
@Suppress("DEPRECATION")
object TestNMSTranslate : Test() {

    private fun fireResistancePotion(material: XMaterial) = buildItem(material) {
        // ItemBuilder 在旧版使用 PotionData，更早的版本用损伤值指定药水。
        @Suppress("DEPRECATION")
        runCatching { potionData = org.bukkit.potion.PotionData(PotionType.FIRE_RESISTANCE, false, false) }.getOrElse { damage = 1 }
    }

    override fun check(): List<Result> {
        val worlds = snapshotWorlds()
        if (worlds.isEmpty()) {
            return listOf(Failure.of("NMSTranslate:NO_WORLD"))
        }
        val items = listOf(
            XMaterial.AIR.parseItem()!!, // 空气
            XMaterial.STONE.parseItem()!!, // 石头
            XMaterial.GRANITE.parseItem()!!, // 花岗岩
            XMaterial.WHITE_WOOL.parseItem()!!, // 普通羊毛
            XMaterial.RED_WOOL.parseItem()!!, // 染色羊毛
            XMaterial.ZOMBIE_SPAWN_EGG.parseItem()!!, // 生物蛋
            XMaterial.ZOMBIE_HEAD.parseItem()!!, // 头颅
            XMaterial.PLAYER_HEAD.parseItem()!!, // 玩家头颅
            buildItem(XMaterial.PLAYER_HEAD) { // 玩家头颅
                skullOwner = "bukkitObj"
            },
            fireResistancePotion(XMaterial.POTION),
            fireResistancePotion(XMaterial.SPLASH_POTION),
            XMaterial.WRITTEN_BOOK.parseItem()!!.modifyMeta<BookMeta> { // 成书
                title = "测试书"
                author = "bukkitObj"
            }
        )
        val world = worlds[0]
        return listOf(
            sandbox("NMSTranslate:itemKeys") {
                val stone = XMaterial.STONE.parseItem()!!
                val key = stone.getKey()
                check(key == "stone") { "Unexpected stone key: $key" }
                // 1.12 使用旧版语言文件节点，1.13 起才统一为带命名空间的节点。
                val stoneLanguageKey = if (MinecraftVersion.isLower(MinecraftVersion.V1_13)) {
                    "tile.stone.stone.name"
                } else {
                    "block.minecraft.stone"
                }
                val languageKey = stone.getLanguageKey().path
                check(languageKey == stoneLanguageKey) { "Unexpected stone language key: $languageKey" }
                val named = buildItem(XMaterial.STONE) { name = "E2E_NAME" }
                check(named.getName() == "E2E_NAME")
            },
            sandbox("NMSTranslate:getI18nName(ItemStack)") {
                assert(items.count { it.getI18nName() == "NO_LOCALE" })
            },
            sandbox("NMSTranslate:getI18nName(Enchantment)") {
                // 旧版没有附魔注册表，仍要遍历全部附魔。
                @Suppress("DEPRECATION")
                assert(Enchantment.values().count { it.getI18nName() == "NO_LOCALE" })
            },
            sandbox("NMSTranslate:getI18nName(PotionEffectType)") {
                // 旧版没有药水效果注册表，按编号排列的数组允许空槽。
                @Suppress("DEPRECATION")
                assert(PotionEffectType.values().filterNotNull().count { it.getI18nName() == "NO_LOCALE" })
            },
            sandbox("NMSTranslate:getI18nName(Entity)") {
                val spawn = world.spawnLocation
                val ownedLocation = taboolib.common.util.Location(world.name, spawn.x, spawn.y, spawn.z)
                supplyLocationOwned(ownedLocation) {
                    // 和平难度禁止生成敌对生物，使用被动生物仍能覆盖实体语言键解析。
                    val entity1 = world.spawnEntity(spawn, EntityType.COW)
                    val entity2 = world.spawnEntity(spawn, EntityType.VILLAGER) as Villager
                    val entity3 = world.spawnEntity(spawn, EntityType.VILLAGER) as Villager
                    entity3.profession = Villager.Profession.FARMER
                    val entities = listOf(entity1, entity2, entity3)
                    try {
                        assert(entities.count { it.getI18nName() == "NO_LOCALE" })
                        entity1.customName = "E2E_ENTITY"
                        check(entity1.getDisplayName() == "E2E_ENTITY")
                    } finally {
                        entities.forEach { it.remove() }
                    }
                }.get(10, TimeUnit.SECONDS)
            },
        )
    }

    private fun assert(value: Int) {
        if (value > 0) error(value)
    }
}
