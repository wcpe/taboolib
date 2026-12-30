package taboolib.module.ui

import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.InventoryAction
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryOpenEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerItemHeldEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import taboolib.common.Inject
import taboolib.common.LifeCycle
import taboolib.common.TabooLibContext
import taboolib.common.platform.Awake
import taboolib.common.platform.Ghost
import taboolib.common.platform.Platform
import taboolib.common.platform.PlatformSide
import taboolib.common.platform.event.SubscribeEvent
import taboolib.common.platform.function.schedulerService
import taboolib.common.platform.function.submit
import taboolib.common.platform.function.submitAsync
import taboolib.common.platform.function.submitEntityOwned
import taboolib.module.ui.type.impl.ChestImpl
import taboolib.module.ui.virtual.InventoryHandler
import taboolib.platform.util.isNotAir
import taboolib.platform.util.setMeta

@Inject
@PlatformSide(Platform.BUKKIT)
internal object ClickListener {

    @Awake(LifeCycle.DISABLE)
    fun onDisable() {
        val owner = TabooLibContext.current()
        if (owner.isSharedConsumer) {
            // 停用中的插件不能再提交任务。由仍在运行的提供者逐个检查菜单的实际归属。
            val previous = TabooLibContext.bind(TabooLibContext.framework())
            try {
                Bukkit.getOnlinePlayers().forEach { player ->
                    submitEntityOwned(player) {
                        val top = InventoryViewProxy.getTopInventory(player.openInventory)
                        if ((MenuHolder.fromInventory(top) as? ChestImpl)?.pluginContext === owner) {
                            player.closeInventory()
                        }
                        val remote = InventoryHandler.playerRemoteInventoryMap[player.name]
                        if (remote != null && (MenuHolder.fromInventory(remote.inventory) as? ChestImpl)?.pluginContext === owner) {
                            remote.close()
                        }
                    }
                }
            } finally {
                TabooLibContext.unbind(previous)
            }
            return
        }
        Bukkit.getOnlinePlayers().forEach {
            if (MenuHolder.fromInventory(InventoryViewProxy.getTopInventory(it.openInventory)) != null) {
                it.closeInventory()
            }
        }
    }

    @SubscribeEvent
    fun onOpen(e: InventoryOpenEvent) {
        val builder = MenuHolder.fromInventory(e.inventory) as? ChestImpl ?: return
        val player = e.player as Player
        // 构建回调
        val build = {
            builder.withPluginContext {
                builder.buildCallback(player, e.inventory)
                builder.finalBuildCallback(player, e.inventory)
            }
        }
        if (schedulerService?.isRegionized() == true) {
            submitEntityOwned(player, delay = 1) { build() }
        } else {
            submit { build() }
        }
        // 异步构建回调
        submitAsync {
            builder.withPluginContext {
                builder.asyncBuildCallback(player, e.inventory)
                builder.asyncFinalBuildCallback(player, e.inventory)
            }
        }
    }

    @Suppress("DuplicatedCode")
    @SubscribeEvent
    fun onClick(e: InventoryClickEvent) {
        val builder = MenuHolder.fromInventory(e.inventory) as? ChestImpl ?: return
        // 锁定主手
        if (builder.handLocked) {
            if (e.action == InventoryAction.COLLECT_TO_CURSOR) {
                if (e.cursor?.isSimilar(e.inventory.getItem(e.whoClicked.inventory.heldItemSlot)) == true) {
                    e.isCancelled = true
                }
            } else if (e.rawSlot - e.inventory.size - 27 == e.whoClicked.inventory.heldItemSlot || e.click == org.bukkit.event.inventory.ClickType.NUMBER_KEY && e.hotbarButton == e.whoClicked.inventory.heldItemSlot) {
                e.isCancelled = true
            }
        }
        // 处理事件
        try {
            builder.withPluginContext {
                val event = ClickEvent(e, ClickType.CLICK, builder.getSlot(e.rawSlot), builder)
                builder.clickCallback.forEach { it(event) }
                builder.selfClickCallback(event)
            }
        } catch (t: Throwable) {
            t.printStackTrace()
        }
        // 如果事件取消则不处理后续逻辑
        if (e.isCancelled) {
            return
        }
        // 丢弃逻辑
        if (e.currentItem.isNotAir() && e.click == org.bukkit.event.inventory.ClickType.DROP) {
            val item = VectorUtil.itemDrop(e.whoClicked as Player, e.currentItem)
            item.pickupDelay = 20
            item.setMeta("internal-drop", true)
            val event = PlayerDropItemEvent((e.whoClicked as Player), item)
            Bukkit.getPluginManager().callEvent(event)
            if (event.isCancelled) {
                event.itemDrop.remove()
            } else {
                e.currentItem?.type = Material.AIR
                e.currentItem = null
            }
        } else if (e.cursor.isNotAir() && e.rawSlot == -999) {
            val item = VectorUtil.itemDrop(e.whoClicked as Player, e.cursor)
            item.pickupDelay = 20
            item.setMeta("internal-drop", true)
            val event = PlayerDropItemEvent((e.whoClicked as Player), item)
            Bukkit.getPluginManager().callEvent(event)
            if (event.isCancelled) {
                event.itemDrop.remove()
            } else {
                InventoryViewProxy.getCursor(e.view)?.type = Material.AIR
                InventoryViewProxy.setCursor(e.view, null)
            }
        }
    }

    @SubscribeEvent
    fun onDrag(e: InventoryDragEvent) {
        val menu = MenuHolder.fromInventory(e.inventory) as? ChestImpl ?: return
        menu.withPluginContext {
            val clickEvent = ClickEvent(e, ClickType.DRAG, ' ', menu)
            menu.clickCallback.forEach { it.invoke(clickEvent) }
            menu.selfClickCallback(clickEvent)
        }
    }

    @SubscribeEvent
    fun onClose(e: InventoryCloseEvent) {
        val menu = MenuHolder.fromInventory(e.inventory) as? ChestImpl ?: return
        // 标题更新 && 跳过关闭回调
        if (menu.isUpdateTitle && menu.isSkipCloseCallbackOnUpdateTitle) {
            return
        }
        menu.withPluginContext {
            menu.closeCallback.invoke(e)
            // 只触发一次
            if (menu.onceCloseCallback) {
                menu.closeCallback = {}
            }
        }
    }

    @SubscribeEvent
    fun onDropItem(e: PlayerDropItemEvent) {
        val builder = MenuHolder.fromInventory(InventoryViewProxy.getTopInventory(e.player.openInventory)) ?: return
        if (builder.handLocked && !e.itemDrop.hasMetadata("internal-drop")) {
            e.isCancelled = true
        }
    }

    @SubscribeEvent
    fun onItemHeld(e: PlayerItemHeldEvent) {
        val builder = MenuHolder.fromInventory(InventoryViewProxy.getTopInventory(e.player.openInventory)) ?: return
        if (builder.handLocked) {
            e.isCancelled = true
        }
    }

    @Ghost
    @SubscribeEvent
    fun onSwap(e: PlayerSwapHandItemsEvent) {
        val builder = MenuHolder.fromInventory(InventoryViewProxy.getTopInventory(e.player.openInventory)) ?: return
        if (builder.handLocked) {
            e.isCancelled = true
        }
    }
}
