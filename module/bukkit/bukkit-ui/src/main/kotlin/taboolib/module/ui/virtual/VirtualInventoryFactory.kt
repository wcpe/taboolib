package taboolib.module.ui.virtual

import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.HumanEntity
import org.bukkit.entity.Player
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.inventory.InventoryOpenEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryView
import org.bukkit.inventory.ItemStack
import taboolib.common.platform.function.supplyEntityOwned
import taboolib.module.nms.MinecraftVersion
import taboolib.module.ui.ClickEvent
import taboolib.module.ui.ClickType
import taboolib.module.ui.type.Chest
import taboolib.module.ui.type.impl.ChestImpl

/**
 * 将背包转换为 VirtualInventory 实例
 */
fun Inventory.virtualize(storageContents: List<ItemStack>? = null): VirtualInventory {
    return VirtualInventory(this, storageContents)
}

/**
 * 使玩家打开虚拟页面
 */
fun HumanEntity.openVirtualInventory(inventory: VirtualInventory, updateId: Boolean = true): RemoteInventory {
    val player = this as Player
    return supplyEntityOwned(player) {
        val remoteInventory = InventoryHandler.instance.openInventory(player, inventory, ItemStack(Material.AIR), updateId)
        inventory.remoteInventory = remoteInventory
        InventoryHandler.playerRemoteInventoryMap[player.name] = remoteInventory
        Bukkit.getPluginManager().callEvent(InventoryOpenEvent(remoteInventory.createInventoryView()))
        remoteInventory
    }.joinPreservingCause()
}

// 旧插件的字节码仍会按 Basic 参数签名查找此重载。
@Suppress("DEPRECATION")
fun RemoteInventory.inject(menu: taboolib.module.ui.type.Basic) = inject(menu as ChestImpl)

fun RemoteInventory.inject(menu: Chest) = inject(menu as ChestImpl)

/**
 * 注入事件到 Basic 页面
 */
fun <T : ChestImpl> RemoteInventory.inject(menu: T) {
    onClick {
        // 处理事件
        try {
            menu.withPluginContext {
                val e = VirtualInventoryInteractEvent(this, createInventoryView())
                val event = ClickEvent(e, ClickType.VIRTUAL, menu.getSlot(clickSlot), menu)
                menu.clickCallback.forEach { it(event) }
                menu.selfClickCallback(event)
            }
        } catch (t: Throwable) {
            t.printStackTrace()
        }
    }
    onClose {
        try {
            // 标题更新 && 跳过关闭回调
            if (menu.isUpdateTitle && menu.isSkipCloseCallbackOnUpdateTitle) {
                return@onClose
            }
            menu.withPluginContext {
                menu.closeCallback.invoke(InventoryCloseEvent(createInventoryView()))
                // 只触发一次
                if (menu.onceCloseCallback) {
                    menu.closeCallback = {}
                }
            }
        } catch (t: Throwable) {
            t.printStackTrace()
        }
    }
}

/**
 * 生成 InventoryView
 */
fun RemoteInventory.createInventoryView(): InventoryView {
    return if (MinecraftVersion.isHigherOrEqual(MinecraftVersion.V1_21)) {
        VirtualInventoryViewModern.newInstance(object : RemoteInventoryModern {

            val bottomInventory = VirtualStorageInventory(inventory)

            override fun inventory(): Inventory {
                return inventory
            }

            override fun bottomInventory(): Inventory {
                return bottomInventory
            }

            override fun viewer(): Player {
                return viewer
            }

            override fun title(): String {
                return this@createInventoryView.title
            }
        })
    } else try {
        VirtualInventoryView(this)
    } catch (_: LinkageError) {
        VirtualInventoryViewLegacy(object : RemoteInventoryLegacy {

            val bottomInventory = VirtualStorageInventory(inventory)

            override fun inventory(): Inventory {
                return inventory
            }

            override fun bottomInventory(): Inventory {
                return bottomInventory
            }

            override fun viewer(): Player {
                return viewer
            }
        })
    }
}

/**
 * 获取重新排列后的背包物品（将 0..8 放到最后）
 */
internal fun Player.getStorageItems(): Array<ItemStack?> {
    val storageContents = inventory.storageContents
    return storageContents.sliceArray(9..35) + storageContents.sliceArray(0..8)
}
