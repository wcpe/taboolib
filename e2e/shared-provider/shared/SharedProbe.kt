package suite.@suffix@

import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.server.ServerCommandEvent
import taboolib.common.*
import taboolib.common.event.InternalEventBus
import taboolib.common.inject.ClassVisitorHandler
import taboolib.common.io.runningResourcesInJar
import taboolib.common.platform.Awake
import taboolib.common.platform.Plugin
import taboolib.common.platform.ProxyCommandSender
import taboolib.common.platform.command.CommandCompleter
import taboolib.common.platform.command.CommandStructure
import taboolib.common.platform.command.PermissionDefault
import taboolib.common.platform.command.simpleCommand
import taboolib.common.platform.event.SubscribeEvent
import taboolib.common.platform.function.*
import taboolib.common.util.Location
import taboolib.expansion.DurationType
import taboolib.expansion.submitChain
import taboolib.module.configuration.Config
import taboolib.module.configuration.ConfigNode
import taboolib.module.configuration.Configuration
import taboolib.module.effect.math.Matrix
import taboolib.module.kether.*
import taboolib.module.kether.action.ActionProperty
import taboolib.module.lang.Language
import taboolib.module.lang.asLangText
import taboolib.module.lang.event.SystemSelectLocaleEvent
import taboolib.module.nms.PacketReceiveEvent
import taboolib.module.nms.PacketSendEvent
import taboolib.module.nms.ProtocolHandler
import taboolib.module.nms.inputSign
import taboolib.module.nms.test.*
import taboolib.module.ui.openMenu
import taboolib.module.ui.type.Chest
import taboolib.platform.BukkitPlugin
import taboolib.platform.util.bukkitPlugin
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger

private const val ID = "@id@"
private const val PEER = "@peer@"
private const val COMMAND = "verify@suffix@"
private const val ACTION = "verify-@suffix@"
private const val OVERRIDE = "verify-override"
private const val EXTENDED = @extended@

/** 仅在测试服使用。每个插件自行判定结果，外部驱动只读取完成记录。 */
@Awake
object SharedProbe : Plugin(), OpenListener {

    // 每轮使用独立回执目录，重载后的实例不得覆盖首次停用记录。
    private val reload = java.lang.Boolean.getBoolean("shared.test.reload")
    private val replacement = reload && ID == "SharedBeta" &&
        File(System.getProperty("shared.test.results"), "$ID-disable.properties").isFile
    private val report = ProbeReport(if (replacement) "${ID}Reloaded" else ID) { Bukkit.getVersion() }
    private val owner = report.owner
    private val outcomes = report.outcomes
    private val phases = report.phases
    private val repetitions = AtomicInteger()
    private val commands = AtomicInteger()
    private val joins = AtomicInteger()
    private val quits = AtomicInteger()
    private val busCalls = AtomicInteger()
    private val eventCalls = AtomicInteger()
    private val canceledCalls = AtomicInteger()
    private val inbound = AtomicInteger()
    private val outbound = AtomicInteger()
    private val handshake = AtomicInteger()
    private lateinit var pending: CompletableFuture<Unit>
    private lateinit var chain: CompletableFuture<String>
    private val playerMode = java.lang.Boolean.getBoolean("shared.test.player")
    private val mixed = java.lang.Boolean.getBoolean("shared.test.mixed")
    private val liveDisable = java.lang.Boolean.getBoolean("shared.test.live")
    private val folder = report.folder

    @Config(autoReload = true)
    lateinit var config: Configuration

    @ConfigNode("owner")
    lateinit var node: String

    private fun checkCase(key: String, block: () -> Unit) = report.checkCase(key, block)

    private fun save(stage: String) = report.save(stage)

    private fun verifyOwner() {
        check(TabooLibContext.current() === owner) { "回调上下文错误，预期 $ID，实际 $pluginId" }
        check(Plugin.getInstance() === this && BukkitPlugin.getInstance() === owner.owner)
        check(bukkitPlugin === owner.owner) { "共享属性返回了其他插件的实例，预期 $ID" }
        check(pluginId == ID && getDataFolder().name == ID)
    }

    override fun onLoad() {
        report.watchShutdown()
        phases += TabooLib.getCurrentLifeCycle()
        checkCase("load") { verifyOwner() }
        checkCase("queue") {
            submit { checkCase("queuedTask") { verifyOwner() } }
            submit { canceledCalls.incrementAndGet() }.cancel()
        }
    }

    override fun onEnable() {
        phases += TabooLib.getCurrentLifeCycle()
        checkCase("enable") { verifyOwner() }
        checkCase("languageSetup") {
            Language.default = ID
            Language.languageCodeTransfer["shared-test"] = ID
            Kether.isAllowToleranceParser = ID == "SharedAlpha"
            KetherTransfer.namespace.add(ID)
        }
        checkCase("commandRegistration") {
            simpleCommand(COMMAND, aliases = listOf(COMMAND + "alias", "verifyshared"), permissionDefault = PermissionDefault.TRUE,
                permissionChildren = mapOf("verifyshared.common" to PermissionDefault.TRUE),
                completer = object : CommandCompleter {
                    override fun execute(sender: ProxyCommandSender, command: CommandStructure, name: String, args: Array<String>): List<String> {
                        verifyOwner()
                        return listOf(ID)
                    }
                }) { _, args ->
                checkCase("commandCallback") {
                    verifyOwner()
                    check(args.single() == "ok")
                    commands.incrementAndGet()
                }
            }
        }
        checkCase("registerInternal") {
            InternalEventBus.listen<SystemSelectLocaleEvent> { event ->
                if (event.locale.startsWith("test-")) {
                    checkCase("internalOwner") { verifyOwner() }
                    busCalls.incrementAndGet()
                    if (event.locale == "test-after" && ID == "SharedBeta") event.locale = "stale"
                }
            }
        }
    }

    override fun onActive() {
        phases += TabooLib.getCurrentLifeCycle()
        checkCase("active") {
            verifyOwner()
            check(phases == listOf(LifeCycle.LOAD, LifeCycle.ENABLE, LifeCycle.ACTIVE))
            check(isGlobalThread)
            val expectedPlatform = System.getProperty("shared.test.platform")
            check(expectedPlatform == "PAPER" || expectedPlatform == "FOLIA")
            check(schedulerService!!.isRegionized() == (expectedPlatform == "FOLIA")) { "调度方式与指定的测试平台不符" }
        }
        if (replacement) {
            checkCase("reloadScan") {
                verifyScanOrder()
                verifyDuplicate()
                check(KetherShell.eval(ACTION, ScriptOptions(useCache = false)).getNow(null) == ID)
            }
            save("active")
            return
        }
        checkCase("framework") {
            check(SharedFrameworkCheck.isForeignFramework(BukkitPlugin::class.java, owner.owner!!.javaClass))
            check(owner.pluginClassLoader === javaClass.classLoader)
            report.verifyRuntime()
            check(ClassVisitorHandler.getFailedCandidateCount() == 0)
            check(owner.serviceMap.size >= 7 && getJarFile().name.startsWith(ID))
        }
        checkCase("resource") {
            check(runningResourcesInJar.getValue("owner.txt").decodeToString().trim() == ID)
            val copy = releaseResourceFile("owner.txt", true, "test/owner.txt")
            check(copy.readText().trim() == ID)
            copy.writeText("local-$ID")
            check(releaseResourceFile("owner.txt", false, "test/owner.txt").readText() == "local-$ID")
            check(releaseResourceFile("datasource.yml", true, "test/default.txt").length() > 0)
            check(runCatching { releaseResourceFile("missing-probe.txt") }.isFailure)
            check(!File(getDataFolder(), "missing-probe.txt").exists())
        }
        checkCase("config") {
            check(config.getString("owner") == ID && node == ID)
            check(config.file?.parentFile?.canonicalFile == getDataFolder().canonicalFile)
        }
        checkCase("registerReload") {
            config.onReload {
                if (config.getString("owner") == "$ID-reload") checkCase("configReload") {
                    verifyOwner()
                    check(node == "$ID-reload")
                }
            }
        }
        checkCase("language") { check(console().asLangText("value", 7) == "$ID 7") }
        checkCase("languageSettings") {
            check(Language.default == ID && Language.languageCodeTransfer["shared-test"] == ID)
        }
        checkCase("languageCodes") {
            check(ID.removePrefix("Shared") in Language.languageCode && PEER.removePrefix("Shared") !in Language.languageCode)
        }
        checkCase("transfers") { check(Language.textTransfer.count { it === KetherTransfer } == 1) }
        checkCase("ketherSettings") {
            check(Kether.isAllowToleranceParser == (ID == "SharedAlpha"))
            check(ID in KetherTransfer.namespace && PEER !in KetherTransfer.namespace)
        }
        checkCase("scanOrder") { verifyScanOrder() }
        checkCase("sameName") { verifyDuplicate() }
        checkCase("classLookup") {
            check(TabooLib.getClass(javaClass.name, false) === javaClass)
            check(TabooLib.getClass(javaClass.name) === javaClass)
            check(TabooLib.getClass(javaClass.name, false, owner.pluginClassLoader) === javaClass)
        }
        checkCase("lateModule") {
            check(Matrix::class.java.classLoader === Plugin::class.java.classLoader)
            check(Matrix(arrayOf(doubleArrayOf(2.0))).multiply(3.0).get(1, 1) == 6.0)
        }
        if (EXTENDED) checkCase("incision") {
            runOptionalSuite("taboolib.module.incision.test.TestIncision")
        }
        checkCase("schedule") {
            submit(now = true) { checkCase("inline") { verifyOwner() } }
            submitAsync { checkCase("async") { verifyOwner() } }
            submit(delay = 1, period = 2) {
                checkCase("periodicOwner") { verifyOwner() }
                if (repetitions.incrementAndGet() >= 2) cancel()
            }
            // Folia 的无人区不会自动推进。玩家进入后再验证其所在区块。
            if (!schedulerService!!.isRegionized()) verifyRegion(Location("world", 0.0, 65.0, 0.0))
        }
        checkCase("coroutine") {
            chain = submitChain {
                checkCase("chainStart") { verifyOwner() }
                wait(75, DurationType.MILLIS)
                checkCase("chainResumed") { verifyOwner() }
                sync { checkCase("chainGlobal") { verifyOwner(); check(isGlobalThread) } }
                async { checkCase("chainAsync") { verifyOwner() } }
                pluginId
            }
            pending = submitChain { wait(600_000, DurationType.MILLIS) }
        }
        submit(delay = 4) { exercise() }
        submit(delay = 24) { finishStartup() }
    }

    private fun verifyRegion(target: Location, key: String = "region") {
        submitLocationOwned(target, delay = 1) {
            checkCase(key) {
                verifyOwner()
                check(schedulerService!!.isOwnedByCurrentThread(target))
            }
        }
    }

    private fun exercise() {
        checkCase("provider") {
            check(openContainerService.localContainerName == "TabooLib")
            check(getOpenContainer("TabooLib")?.isValid == true)
        }
        checkCase("peer") {
            val remote = checkNotNull(getOpenContainer(PEER)) { "找不到同服消费者" }
            check(remote.isValid && getOpenContainers().any { it.name == PEER })
            check(remote.call("shared.identity", arrayOf(ID)).value == "$PEER/$ID")
            check(runCatching { remote.call("shared.throw", emptyArray()) }.isFailure)
            verifyOwner()
        }
        if (mixed) checkCase("standalone") {
            val remote = checkNotNull(getOpenContainer("SharedStandalone"))
            check(remote.call("shared.identity", arrayOf(ID)).value == "SharedStandalone/$ID")
            verifyOwner()
            check(Kether.scriptRegistry.getParser("legacy-probe").get() is RemoteActionParser)
            check(KetherShell.eval("legacy-probe", ScriptOptions()).getNow(null) == "SharedStandalone")
            check(ActionProperty.getScriptProperty("target", "legacy-probe") == "SharedStandalone")
            verifyOwner()
        }
        checkCase("command") {
            val peerCommand = "verify" + PEER.removePrefix("Shared").lowercase()
            val command = checkNotNull(Bukkit.getPluginCommand(peerCommand))
            check(command.plugin.name == PEER)
            check(command.execute(Bukkit.getConsoleSender(), peerCommand, arrayOf("ok")))
            check(command.tabComplete(Bukkit.getConsoleSender(), peerCommand, arrayOf("")) == listOf(PEER))
            check(Bukkit.getPluginCommand(peerCommand + "alias") === command)
            verifyOwner()
        }
        checkCase("event") {
            Bukkit.getPluginManager().callEvent(ServerCommandEvent(Bukkit.getConsoleSender(), "probe-$ID"))
            verifyOwner()
        }
        checkCase("internal") {
            SystemSelectLocaleEvent("test-$ID").call()
            verifyOwner()
        }
        checkCase("ketherBuiltin") {
            check(Kether.scriptRegistry.getParser("seq").get() !is RemoteActionParser)
            check(KetherShell.eval("seq [ literal one literal two ]", ScriptOptions()).getNow(null) == "two")
        }
        checkCase("ketherAction") {
            check(Kether.scriptRegistry.getParser(ACTION).get() !is RemoteActionParser)
            check(KetherShell.eval(ACTION, ScriptOptions()).getNow(null) == ID)
        }
        checkCase("ketherPeerAction") {
            val peerAction = "verify-" + PEER.removePrefix("Shared").lowercase()
            check(KetherShell.eval(peerAction, ScriptOptions()).getNow(null) == PEER)
            verifyOwner()
        }
        checkCase("ketherProperty") {
            val property = Kether.registeredScriptProperty[String::class.java]?.get(ACTION)
            check(property === ownProperty)
            val peerKey = "verify-" + PEER.removePrefix("Shared").lowercase()
            check(ActionProperty.getScriptProperty("target", peerKey) == PEER)
            verifyOwner()
        }
        if (ID == "SharedAlpha") checkCase("ketherOverride") {
            installOverride()
            check(KetherShell.eval(OVERRIDE, ScriptOptions()).getNow(null) == ID)
            val remote = checkNotNull(getOpenContainer(PEER))
            check(remote.call("shared.override", emptyArray()).isSuccessful)
            check(KetherShell.eval(OVERRIDE, ScriptOptions()).getNow(null) == PEER)
            check(ActionProperty.getScriptProperty("target", OVERRIDE) == PEER)
        }
        checkCase("ketherWorkspace") { check(ScriptService.mainspace.file.parentFile.canonicalFile == getDataFolder().canonicalFile) }
        checkCase("ketherLocale") { check(ScriptService.locale.file?.parentFile?.canonicalFile == getDataFolder().canonicalFile) }
        checkCase("ketherRegistrations") {
            check(KetherLoader.sharedParser.none { "seq" in it.first })
        }
        checkCase("nms") {
            val checks = taboolib.module.nms.test.TestNMS.check()
            checks.forEachIndexed { index, r ->
                checkCase("nms.${index}.${r.reason}") {
                    if (r is Test.Failure) throw r.error
                    check(r is Test.Success)
                }
            }
            check(checks.size >= 17)
        }
        checkCase("classFinder") {
            val provider = checkNotNull(Bukkit.getPluginManager().getPlugin("TabooLib"))
            val finder = checkNotNull(TabooLibContext.findByOwner(provider)).classFinder
            if (Bukkit.getBukkitVersion().startsWith("1.21.1-")) {
                val expected = finder.getClass("net.minecraft.SystemUtils", false, javaClass.classLoader)
                val actual = owner.classFinder.getClass("net.minecraft.SystemUtils", false, javaClass.classLoader)
                check(actual === expected)
            }
        }
        checkCase("packetRegistration") {
            check(ProtocolHandler.isInjected())
            check(ProtocolHandler.containers.none { it.name in setOf(ID, PEER, "TabooLib") })
        }
    }

    private fun finishStartup() {
        checkCase("scheduledCallbacks") {
            check(canceledCalls.get() == 0 && repetitions.get() == 2)
            check(listOf("queuedTask", "inline", "async", "periodicOwner").all { outcomes.containsKey(it) })
            if (!schedulerService!!.isRegionized()) check(outcomes.containsKey("region"))
        }
        checkCase("chainResult") { check(chain.getNow(null) == ID && !pending.isDone) }
        checkCase("callbackCounts") {
            check(commands.get() == 1 && eventCalls.get() == 2 && busCalls.get() == 2) {
                "命令 ${commands.get()}，平台事件 ${eventCalls.get()}，内部事件 ${busCalls.get()}"
            }
        }
        checkCase("configWrite") {
            val saved = Configuration.loadFromFile(config.file!!)
            saved["owner"] = "$ID-reload"
            saved.saveToFile()
        }
        val deadline = System.nanoTime() + 12_000_000_000L
        submit(delay = 5, period = 4) {
            if (!outcomes.containsKey("configReload") && System.nanoTime() < deadline) return@submit
            cancel()
            checkCase("reloadCompleted") {
                check(outcomes.containsKey("configReload") && node == "$ID-reload")
            }
            checkCase("restoreConfig") {
                config["owner"] = ID
                config.saveToFile()
                config.reload()
                check(node == ID)
            }
            save("ready")
            if (ID == "SharedAlpha" && !playerMode) waitForPeer()
        }
    }

    private fun waitForPeer() {
        submit(delay = 4, period = 2) {
            if (folder.resolve("$PEER-ready.properties").exists()) {
                cancel()
                unloadPeer()
            }
        }
    }

    private fun unloadPeer() {
        val target = checkNotNull(Bukkit.getPluginManager().getPlugin(PEER))
        val previousContext = checkNotNull(TabooLibContext.findByOwner(target))
        val handle = getOpenContainer(PEER)
        val pendingPeer = runCatching { handle?.call("shared.pending", emptyArray())?.value as? CompletableFuture<*> }.getOrNull()
        checkCase("disablePeer") {
            Bukkit.getPluginManager().disablePlugin(target)
            check(!target.isEnabled && TabooLibContext.findByOwner(target) == null)
            verifyOwner()
        }
        checkCase("staleContainer") { check(handle?.isValid == false && getOpenContainer(PEER) == null) }
        checkCase("unregisterListener") {
            val event = SystemSelectLocaleEvent("test-after")
            event.call()
            check(event.locale != "stale" && busCalls.get() == 3)
        }
        checkCase("unregisterCommand") {
            check(Bukkit.getPluginCommand("verifybeta") == null)
            check(Bukkit.getPluginCommand("sharedbeta:verifybeta") == null)
            check(Bukkit.getPluginCommand(COMMAND)?.plugin === owner.owner)
            check(Bukkit.getPluginCommand("verifyshared")?.plugin === owner.owner)
        }
        checkCase("unregisterPermission") {
            check(Bukkit.getPluginManager().getPermission("sharedbeta.command.verifybeta.use") == null)
            check(Bukkit.getPluginManager().getPermission("sharedalpha.command.verifyalpha.use") != null)
            check(Bukkit.getPluginManager().getPermission("verifyshared.common") != null)
        }
        checkCase("unregisterKether") {
            check(!Kether.scriptRegistry.getParser("verify-beta").isPresent)
            check(Kether.registeredScriptProperty[String::class.java]?.get("verify-beta") == null)
            check(Kether.scriptRegistry.getParser(ACTION).isPresent)
            check(Kether.scriptRegistry.getParser("seq").get() !is RemoteActionParser)
            check(KetherShell.eval("seq [ literal one literal two ]", ScriptOptions()).getNow(null) == "two")
        }
        checkCase("ketherRestored") {
            check(KetherShell.eval(OVERRIDE, ScriptOptions()).getNow(null) == ID)
            check(ActionProperty.getScriptProperty("target", OVERRIDE) == ID)
            check(KetherShell.eval("verify-beta", ScriptOptions()).getNow(null) != PEER)
        }
        if (mixed) checkCase("independentCleanup") {
            val plugin = checkNotNull(Bukkit.getPluginManager().getPlugin("SharedStandalone"))
            val previous = checkNotNull(getOpenContainer(plugin.name))
            Bukkit.getPluginManager().disablePlugin(plugin)
            check(!plugin.isEnabled)
            check(!previous.isValid && getOpenContainer(plugin.name) == null)
            check(runCatching { previous.call("shared.identity", arrayOf(ID)) }.isFailure)
            check(!Kether.scriptRegistry.getParser("legacy-probe").isPresent)
            check(Kether.registeredScriptProperty[String::class.java]?.get("legacy-probe") == null)
            check(Kether.scriptRegistry.getParser("seq").get() !is RemoteActionParser)
            check(KetherShell.eval("seq [ literal one literal two ]", ScriptOptions()).getNow(null) == "two")
            check(KetherShell.eval(ACTION, ScriptOptions()).getNow(null) == ID)
            verifyOwner()
        }
        checkCase("afterDisable") {
            verifyOwner()
            check(node == ID && console().asLangText("value", 7) == "$ID 7")
            check(ProtocolHandler.isInjected())
        }
        checkCase("reloadAfterDisable") {
            val copy = Configuration.loadFromFile(config.file!!)
            copy["owner"] = "$ID-after"
            copy.saveToFile()
        }
        val deadline = System.nanoTime() + 10_000_000_000L
        submit(delay = 4, period = 3) {
            if (node != "$ID-after" && System.nanoTime() < deadline) return@submit
            cancel()
            checkCase("watcherSurvived") {
                check(node == "$ID-after")
                verifyOwner()
            }
            checkCase("chainCleanup") { check(pendingPeer?.isCancelled == true && !pending.isDone) }
            checkCase("resetConfig") {
                config["owner"] = ID
                config.saveToFile()
                config.reload()
                check(node == ID)
            }
            when {
                reload -> reloadPeer(previousContext)
                liveDisable -> save("peerDisabled")
                playerMode -> prepareReconnect()
                else -> save("done")
            }
        }
    }

    /** 仅供无人测试服。由宿主重新创建插件与加载器，保留提供者和另一个消费者。 */
    private fun reloadPeer(previous: TabooLibContext) {
        val manager = Bukkit.getPluginManager()
        var loaded: org.bukkit.plugin.Plugin? = null
        checkCase("reloadPeer") {
            detachDisabledBeta(previous)
            val plugin = checkNotNull(manager.loadPlugin(checkNotNull(previous.sourceFile)))
            loaded = plugin
            val context = checkNotNull(TabooLibContext.findByOwner(plugin))
            check(plugin.name == PEER && plugin !== previous.owner && context !== previous)
            check(context.pluginClassLoader !== previous.pluginClassLoader)
            if (context.currentLifeCycle == LifeCycle.INIT) plugin.onLoad()
            check(context.currentLifeCycle == LifeCycle.LOAD)
            manager.enablePlugin(plugin)
            check(plugin.isEnabled)
        }
        if (loaded == null) {
            save("done")
            return
        }
        submit(delay = 10) {
            checkCase("reloadAction") {
                val plugin = checkNotNull(loaded)
                check(TabooLibContext.findByOwner(plugin)?.currentLifeCycle == LifeCycle.ACTIVE)
                check(KetherShell.eval("verify-beta", ScriptOptions(useCache = false)).getNow(null) == PEER)
                verifyOwner()
            }
            checkCase("reloadCleanup") {
                val plugin = checkNotNull(loaded)
                manager.disablePlugin(plugin)
                check(!plugin.isEnabled && TabooLibContext.findByOwner(plugin) == null)
                check(!Kether.scriptRegistry.getParser("verify-beta").isPresent)
                check(KetherShell.eval(ACTION, ScriptOptions(useCache = false)).getNow(null) == ID)
                verifyOwner()
            }
            save("done")
        }
    }

    private fun prepareReconnect() {
        inbound.set(0)
        outbound.set(0)
        handshake.set(0)
        save("reconnect")
    }

    override fun onDisable() {
        checkCase("disable") {
            verifyOwner()
            check(phases.last() == LifeCycle.ACTIVE && phases.size == 3)
        }
        if (liveDisable && ID == "SharedBeta") checkCase("disabledOnline") {
            check(joins.get() == 1 && quits.get() == 0)
        }
    }

    @SubscribeEvent
    fun serverCommand(event: ServerCommandEvent) {
        if (!event.command.startsWith("probe-")) return
        checkCase("serverEventOwner") { verifyOwner() }
        eventCalls.incrementAndGet()
    }

    @SubscribeEvent
    fun receive(event: PacketReceiveEvent) {
        if (inbound.incrementAndGet() == 1) checkCase("packetInbound.${quits.get()}") { verifyOwner() }
    }

    @SubscribeEvent
    fun send(event: PacketSendEvent) {
        if (outbound.incrementAndGet() == 1) checkCase("packetOutbound.${quits.get()}") { verifyOwner() }
    }

    @SubscribeEvent
    fun connect(event: PacketSendEvent.Handshake) {
        if (handshake.incrementAndGet() == 1) checkCase("packetHandshake.${quits.get()}") { verifyOwner() }
    }

    @SubscribeEvent
    fun join(event: PlayerJoinEvent) {
        if (!playerMode) return
        val player = event.player
        val visit = joins.incrementAndGet()
        submitEntityOwned(player, delay = 2) {
            checkCase("playerJoin.$visit") {
                verifyOwner()
                check(schedulerService!!.isOwnedByCurrentThread(schedulerService!!.targetOf(player)))
                check(adaptPlayer(player).uniqueId == player.uniqueId)
                check(visit == 1 || ID == "SharedAlpha" && visit == 2)
                val pos = player.location
                verifyRegion(Location(player.world.name, pos.x, pos.y, pos.z), "region.$visit")
                val options = ScriptOptions(sender = adaptPlayer(player))
                KetherShell.eval("wait 0.05s", options).whenComplete { _, error ->
                    checkCase("ketherWait.$visit") {
                        if (error != null) throw error
                        verifyOwner()
                        check(schedulerService!!.isOwnedByCurrentThread(schedulerService!!.targetOf(player)))
                    }
                }
            }
            submitEntityOwned(player, delay = 8) {
                checkCase("regionCallback.$visit") {
                    check(outcomes.containsKey("region.$visit") && outcomes.containsKey("ketherWait.$visit"))
                }
                if (visit == 1 && ID == "SharedAlpha") {
                    checkCase("playerPackets") { runSuite(TestNMSPacket) }
                    submitAsync {
                        checkCase("playerModules") {
                            verifyOwner()
                            listOf(TestNMSSign, TestNMSBundle, TestNMSEntity, TestNMSItemRaw, TestNMSMessage,
                                TestNMSParticle, TestNMSScoreboard, TestNMSTag, TestNMSTranslate,
                                TestTellrawJson, TestMinecraftLanguage).forEach { runSuite(it) }
                            if (EXTENDED) {
                                runOptionalSuite("taboolib.module.nms.test.TestDataSerializer")
                                runOptionalSuite("taboolib.module.ai.test.TestSimpleAi")
                            }
                        }
                        // 生物目标和寻路用例在实体归属线程延迟清理，保持客户端在线。
                        submitEntityOwned(player, delay = if (EXTENDED) 65 else 8) { testMenu(player, visit) }
                    }
                } else if (visit == 1) {
                    save("join")
                } else {
                    checkCase("signEditor") {
                        player.inputSign(arrayOf(ID)) { lines ->
                            checkCase("signReply") {
                                verifyOwner()
                                check(schedulerService!!.isOwnedByCurrentThread(schedulerService!!.targetOf(player)))
                                check(lines.firstOrNull() == "E2E")
                            }
                        }
                    }
                    val deadline = System.nanoTime() + 8_000_000_000L
                    submit(delay = 4, period = 3) {
                        if (!outcomes.containsKey("signReply") && System.nanoTime() < deadline) return@submit
                        cancel()
                        checkCase("signCompleted") { check(outcomes.containsKey("signReply")) }
                        submitEntityOwned(player) { testMenu(player, visit) }
                    }
                }
            }
        }
    }

    private fun testMenu(player: Player, visit: Int) {
        val clicks = AtomicInteger()
        val closes = AtomicInteger()
        checkCase("menuOpen.$visit") {
            verifyOwner()
            player.openMenu<Chest>("Shared-$visit") {
                rows(1)
                if (visit == 2) virtualize()
                set(4, ItemStack(Material.EMERALD))
                onBuild { who, inventory ->
                    checkCase("menuBuild.$visit") {
                        verifyOwner()
                        check(who === player && inventory.size == 9)
                        if (schedulerService!!.isRegionized()) {
                            check(schedulerService!!.isOwnedByCurrentThread(schedulerService!!.targetOf(who)))
                        }
                    }
                }
                onClick(4) { click ->
                    click.isCancelled = true
                    checkCase("menuClick.$visit") {
                        verifyOwner()
                        check(click.clicker === player && click.rawSlot == 4)
                        check(click.currentItem?.type == Material.EMERALD)
                        check(clicks.incrementAndGet() == 1)
                        if (liveDisable && visit == 1) checkCase("menuSurvived") {
                            check(Bukkit.getPluginManager().getPlugin(PEER)?.isEnabled == false)
                        }
                    }
                }
                onClose {
                    checkCase("menuClose.$visit") {
                        verifyOwner()
                        check(closes.incrementAndGet() == 1)
                    }
                }
            }
        }
        if (liveDisable && visit == 1) submit(delay = 4) { unloadPeer() }
        val deadline = System.nanoTime() + 18_000_000_000L
        submit(delay = 4, period = 3) {
            if (closes.get() == 0 && System.nanoTime() < deadline) return@submit
            cancel()
            checkCase("menuCompleted.$visit") {
                check(outcomes.containsKey("menuBuild.$visit") && clicks.get() == 1 && closes.get() == 1)
            }
            save(if (visit == 1) "join" else "rejoin")
        }
    }

    private fun runSuite(test: Test) {
        val name = test.javaClass.simpleName
        checkCase(name) {
            val checks = test.check()
            check(checks.isNotEmpty()) { "测试集未返回任何结果" }
            checks.forEachIndexed { index, result ->
                checkCase("$name.$index.${result.reason}") {
                    if (result is Test.Failure) throw result.error
                    check(result is Test.Success) { "此版本不支持该检查" }
                }
            }
        }
    }

    private fun runOptionalSuite(name: String) {
        checkCase("module.${name.substringAfterLast('.')}") {
            val type = Class.forName(name, true, javaClass.classLoader)
            runSuite(type.getField("INSTANCE").get(null) as Test)
        }
    }

    @SubscribeEvent
    fun leave(event: PlayerQuitEvent) {
        if (!playerMode) return
        val visit = quits.incrementAndGet()
        checkCase("playerQuit.$visit") {
            verifyOwner()
            check(visit == joins.get())
            check(inbound.get() > 0 && outbound.get() > 0 && handshake.get() > 0) {
                "入站 ${inbound.get()}，出站 ${outbound.get()}，握手 ${handshake.get()}"
            }
        }
        if (visit == 1) {
            save("quit")
            if (ID == "SharedAlpha") submit(delay = 5) {
                if (liveDisable) prepareReconnect() else unloadPeer()
            }
        } else {
            save("done")
        }
    }

    @KetherParser([ACTION], shared = true)
    fun parser() = scriptParser { actionNow { pluginId } }

    private fun createProperty(name: String) = object : ScriptProperty<String>(name) {
        override fun read(instance: String, key: String) = if (key == name) OpenResult.successful(pluginId) else OpenResult.failed()
        override fun write(instance: String, key: String, value: Any?) = OpenResult.failed()
    }

    private val ownProperty = createProperty(ACTION)

    private fun installOverride() {
        verifyOwner()
        KetherLoader.registerParser(scriptParser { actionNow { ID } }, arrayOf(OVERRIDE), shared = true)
        KetherLoader.registerProperty(createProperty(OVERRIDE), String::class.java, shared = true)
    }

    @KetherProperty(String::class, shared = true)
    fun property(): ScriptProperty<String> = ownProperty

    override fun call(name: String, data: Array<out Any>?): OpenResult {
        return when (name) {
            "shared.identity" -> {
                verifyOwner()
                OpenResult.successful("$pluginId/${data!![0]}")
            }
            "shared.throw" -> error("模拟目标插件异常")
            "shared.override" -> OpenResult.successful(installOverride())
            "shared.pending" -> OpenResult.successful(pending)
            else -> OpenResult.unhandled()
        }
    }
}
