package taboolib.platform

import net.kyori.adventure.text.Component
import net.md_5.bungee.api.ChatColor
import net.md_5.bungee.api.chat.BaseComponent
import net.md_5.bungee.api.chat.TextComponent
import net.md_5.bungee.api.chat.TranslatableComponent
import org.bukkit.Bukkit
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.command.PluginCommand
import org.bukkit.command.SimpleCommandMap
import org.bukkit.permissions.Permission
import org.bukkit.plugin.Plugin
import org.tabooproject.reflex.Reflex.Companion.getProperty
import org.tabooproject.reflex.Reflex.Companion.invokeMethod
import org.tabooproject.reflex.Reflex.Companion.setProperty
import taboolib.common.Inject
import taboolib.common.TabooLibContext
import taboolib.common.platform.Awake
import taboolib.common.platform.Platform
import taboolib.common.platform.PlatformSide
import taboolib.common.platform.ProxyCommandSender
import taboolib.common.platform.command.CommandCompleter
import taboolib.common.platform.command.CommandExecutor
import taboolib.common.platform.command.CommandStructure
import taboolib.common.platform.command.PermissionDefault
import taboolib.common.platform.command.component.CommandBase
import taboolib.common.platform.function.adaptCommandSender
import taboolib.common.platform.function.submit
import taboolib.common.platform.service.PlatformCommand
import taboolib.common.util.unsafeLazy
import java.lang.reflect.Constructor
import java.util.IdentityHashMap

/**
 * TabooLib
 * taboolib.platform.BukkitCommand
 *
 * @author sky
 * @since 2021/6/26 2:33 下午
 */
@Awake
@Inject
@PlatformSide(Platform.BUKKIT)
class BukkitCommand : PlatformCommand {

    val plugin: BukkitPlugin
        get() = BukkitPlugin.getInstance()

    val commandMap by unsafeLazy {
        Bukkit.getPluginManager().getProperty<SimpleCommandMap>("commandMap")!!
    }

    val knownCommands by unsafeLazy {
        commandMap.getProperty<MutableMap<String, Command>>("knownCommands")!!
    }

    val constructor: Constructor<PluginCommand> by unsafeLazy {
        PluginCommand::class.java.getDeclaredConstructor(String::class.java, Plugin::class.java).also {
            it.isAccessible = true
        }
    }

    val registeredCommands = ArrayList<CommandStructure>()

    private val sharedCommands: SharedCommands?
        get() {
            val context = TabooLibContext.current()
            if (!context.isSharedConsumer) return null
            return context.resource(SharedCommands::class.java) { SharedCommands(knownCommands) }
        }

    private var isSupportedUnknownCommand = false

    override fun registerCommand(
        command: CommandStructure,
        executor: CommandExecutor,
        completer: CommandCompleter,
        commandBuilder: CommandBase.() -> Unit,
    ) {
        submit(now = true) {
            val pluginCommand = constructor.newInstance(command.name, plugin)
            // 命令回调在服务端命令线程上触发，线程无上下文绑定；
            // 共享框架模式下必须随命令携带注册时的插件上下文（捕获在注册点发生）
            val captured = TabooLibContext.current()
            pluginCommand.setExecutor { sender, _, label, args ->
                val prev = taboolib.common.TabooLibContext.bind(captured)
                try {
                    executor.execute(adaptCommandSender(sender), command, label, args)
                } finally {
                    taboolib.common.TabooLibContext.unbind(prev)
                }
            }
            pluginCommand.setTabCompleter { sender, _, label, args ->
                val prev = taboolib.common.TabooLibContext.bind(captured)
                try {
                    completer.execute(adaptCommandSender(sender), command, label, args) ?: emptyList()
                } finally {
                    taboolib.common.TabooLibContext.unbind(prev)
                }
            }
            val permission = command.permission.ifEmpty { permissionProvider(command) }
            // 修改属性
            pluginCommand.setProperty("description", command.description.ifEmpty { command.name })
            pluginCommand.setProperty("usageMessage", command.usage)
            pluginCommand.setProperty("aliases", command.aliases)
            pluginCommand.setProperty("activeAliases", command.aliases)
            pluginCommand.setProperty("permission", permission)
            val permissionMessage = command.permissionMessage.ifEmpty { PlatformCommand.defaultPermissionMessage }
            try {
                // ClassCastException: Cannot cast java.lang.String to net.kyori.adventure.text.Component
                pluginCommand.setProperty("permissionMessage", permissionMessage)
            } catch (ex: ClassCastException) {
                pluginCommand.setProperty("permissionMessage", Component.text(permissionMessage))
            }
            // 注册权限
            val shared = sharedCommands
            fun registerPermission(permission: String, default: PermissionDefault) {
                val existing = Bukkit.getPluginManager().getPermission(permission)
                if (existing == null) {
                    try {
                        val p = Permission(permission, org.bukkit.permissions.PermissionDefault.values()[default.ordinal])
                        Bukkit.getPluginManager().addPermission(p)
                        shared?.track(p, created = true)
                        Bukkit.getPluginManager().recalculatePermissionDefaults(p)
                        p.recalculatePermissibles()
                    } catch (t: Throwable) {
                        t.printStackTrace()
                    }
                } else {
                    shared?.track(existing, created = false)
                }
            }
            registerPermission(permission, command.permissionDefault)
            command.permissionChildren.forEach {
                registerPermission(it.key, it.value)
            }
            // 注册命令
            val qualified = "${plugin.name.lowercase()}:${pluginCommand.name}"
            if (shared != null) {
                shared.put(qualified, pluginCommand)
                shared.put(pluginCommand.name, pluginCommand)
                pluginCommand.aliases.forEach { shared.put(it, pluginCommand) }
            } else {
                knownCommands.remove(command.name)
                knownCommands[qualified] = pluginCommand
                knownCommands[pluginCommand.name] = pluginCommand
                pluginCommand.aliases.forEach { knownCommands[it] = pluginCommand }
            }
            pluginCommand.register(commandMap)
            // 1.8 patch
            runCatching {
                if (pluginCommand.getProperty<Any>("timings") == null) {
                    val timingsManager = Class.forName("co.aikar.timings.TimingsManager")
                    pluginCommand.setProperty("timings", timingsManager.invokeMethod("getCommandTiming", plugin.name, pluginCommand, isStatic = true))
                }
            }
            sync()
            registeredCommands.add(command)
        }
    }

    override fun unregisterCommand(command: String) {
        val shared = sharedCommands
        if (shared != null) {
            shared.remove(command)
            shared.remove("${plugin.name.lowercase()}:$command")
        } else {
            knownCommands.remove(command)
        }
        sync()
    }

    override fun unregisterCommands() {
        registeredCommands.forEach { taboolib.common.platform.function.unregisterCommand(it) }
        sync()
    }

    override fun unknownCommand(sender: ProxyCommandSender, command: String, state: Int) {
        when (state) {
            1 -> sender.cast<CommandSender>().spigot().sendMessage(TranslatableComponent("command.unknown.command").also {
                it.color = ChatColor.RED
            })
            2 -> sender.cast<CommandSender>().spigot().sendMessage(TranslatableComponent("command.unknown.argument").also {
                it.color = ChatColor.RED
            })
            else -> return
        }
        val components = ArrayList<BaseComponent>()
        components += TextComponent(command).also {
            it.color = ChatColor.GRAY
        }
        components += TranslatableComponent("command.context.here").also {
            it.color = ChatColor.RED
            it.isItalic = true
        }
        sender.cast<CommandSender>().spigot().sendMessage(*components.toTypedArray())
    }

    override fun isSupportedUnknownCommand(): Boolean {
        return isSupportedUnknownCommand
    }

    fun sync() {
        // 1.13 sync commands
        runCatching {
            Bukkit.getServer().invokeMethod<Void>("syncCommands")
            Bukkit.getOnlinePlayers().forEach { it.invokeMethod<Void>("updateCommands") }
            isSupportedUnknownCommand = true
        }
    }

    companion object {

        var permissionProvider: (command: CommandStructure) -> String = { command ->
            "${BukkitPlugin.getInstance().name.lowercase()}.command.${command.name}.use"
        }
    }
}

/** 共享消费者按注册顺序管理同名命令。平台已有的权限始终由原注册方管理。 */
private class SharedCommands(private val known: MutableMap<String, Command>) : AutoCloseable {

    companion object {
        private val commands = mutableMapOf<String, LinkedHashMap<SharedCommands, PluginCommand>>()
        private val references = IdentityHashMap<Permission, Int>()
    }

    private val names = mutableSetOf<String>()
    private val permissions = mutableSetOf<Permission>()

    fun put(name: String, command: PluginCommand) {
        val entries = commands.getOrPut(name) { linkedMapOf() }
        entries.remove(this)
        entries[this] = command
        names += name
        known[name] = command
    }

    fun remove(name: String) {
        val entries = commands[name] ?: return
        val removed = entries.remove(this) ?: return
        names.remove(name)
        if (entries.isEmpty()) commands.remove(name)
        // 只回退自己仍占用的键，避免覆盖后来接管该名称的其他插件。
        if (known[name] === removed) {
            val previous = entries.values.lastOrNull()
            if (previous == null) known.remove(name) else known[name] = previous
        }
    }

    fun track(permission: Permission, created: Boolean) {
        if (!created && permission !in references) return
        if (permissions.add(permission)) references[permission] = (references[permission] ?: 0) + 1
    }

    override fun close() {
        names.toList().forEach(::remove)
        val manager = Bukkit.getPluginManager()
        for (permission in permissions) {
            val remaining = (references[permission] ?: continue) - 1
            if (remaining > 0) {
                references[permission] = remaining
            } else {
                references.remove(permission)
                if (manager.getPermission(permission.name) === permission) manager.removePermission(permission)
            }
        }
        permissions.clear()
    }
}
