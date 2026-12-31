package taboolib.module.nms.test

import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import taboolib.common.Test
import taboolib.module.chat.Components
import taboolib.module.nms.setDisplayNameComponent
import taboolib.module.nms.setLoreComponents

/**
 * TabooLib
 * taboolib.test.nms_util.TestNMSItemRaw
 *
 * @author 坏黑
 * @since 2024/9/8 00:56
 */
// 特意验证旧版 Bukkit 的字符串接口，兼容未提供组件接口的服务端。
@Suppress("DEPRECATION")
object TestNMSItemRaw : Test() {

    override fun check(): List<Result> {
        return listOf(
            sandbox("NMSItemRaw:setDisplayName()") {
                val meta = ItemStack(Material.STONE).itemMeta!!.setDisplayNameComponent(Components.text("测试文本"))
                check(meta.displayName == "测试文本")
            },
            sandbox("NMSItemRaw:setLore()") {
                val meta = ItemStack(Material.STONE).itemMeta!!.setLoreComponents(listOf(Components.text("测试文本")))
                check(meta.lore == listOf("测试文本"))
            }
        )
    }
}
