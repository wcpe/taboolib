package suite.@suffix@

import taboolib.common.*
import taboolib.common.event.InternalEventBus
import taboolib.common.inject.ClassVisitorHandler
import taboolib.common.platform.Awake
import taboolib.common.platform.Platform
import taboolib.common.platform.Plugin
import taboolib.common.platform.function.*
import taboolib.expansion.DurationType
import taboolib.expansion.submitChain
import taboolib.module.configuration.Config
import taboolib.module.configuration.ConfigNode
import taboolib.module.configuration.Configuration
import taboolib.module.effect.math.Matrix
import taboolib.module.kether.Kether
import taboolib.module.kether.KetherShell
import taboolib.module.kether.ScriptOptions
import taboolib.module.kether.ScriptService
import taboolib.module.lang.Language
import taboolib.module.lang.asLangText
import taboolib.module.lang.event.SystemSelectLocaleEvent

private const val ID = "@id@"
private const val PEER = "@peer@"
private const val WITH_KETHER = @proxyKether@

/** 三个代理平台共用同一对消费插件，只通过平台服务执行操作。 */
@Awake
object ProxyProbe : Plugin(), OpenListener {

    private val report = ProbeReport(ID) { Platform.CURRENT.name }
    private val owner = report.owner

    @Config
    lateinit var config: Configuration

    @ConfigNode("owner")
    lateinit var node: String

    private fun id(name: String) = if (Platform.CURRENT == Platform.VELOCITY) name.lowercase() else name

    private fun verifyOwner() {
        check(TabooLibContext.current() === owner && Plugin.getInstance() === this)
        check(pluginId == id(ID) && getDataFolder().name.equals(ID, true))
        check(getJarFile().name.startsWith(ID))
    }

    override fun onLoad() {
        report.watchShutdown()
        report.phases += TabooLib.getCurrentLifeCycle()
        report.checkCase("load") { verifyOwner() }
    }

    override fun onEnable() {
        report.phases += TabooLib.getCurrentLifeCycle()
        report.checkCase("enable") {
            verifyOwner()
            Language.languageCodeTransfer["test"] = ID
            InternalEventBus.listen<SystemSelectLocaleEvent> {
                if (it.locale.startsWith("probe/")) {
                    verifyOwner()
                    it.locale += "/$ID"
                }
            }
        }
    }

    override fun onActive() {
        report.phases += TabooLib.getCurrentLifeCycle()
        report.checkCase("active") {
            verifyOwner()
            check(Platform.CURRENT.name == System.getProperty("shared.test.platform"))
            check(report.phases == listOf(LifeCycle.LOAD, LifeCycle.ENABLE, LifeCycle.ACTIVE))
        }
        report.checkCase("framework") {
            val entry = owner.owner!!.javaClass
            check(owner.pluginClassLoader === javaClass.classLoader && entry.classLoader === javaClass.classLoader)
            check(SharedFrameworkCheck.isForeignFramework(Plugin::class.java, entry))
            check(entry.superclass.classLoader === Plugin::class.java.classLoader)
            check(TabooLib.isKotlinEnvironment() && TabooLib.isKotlinCoroutinesEnvironment())
            check(ClassVisitorHandler.getFailedCandidateCount() == 0)
            for (service in listOf("Adapter", "IO", "Executor", "Command", "Listener", "OpenContainer")) {
                val implementation = owner.serviceMap.getValue("taboolib.common.platform.service.Platform$service")
                check(implementation.javaClass.simpleName == Platform.CURRENT.key() + service)
            }
        }
        report.checkCase("resource") {
            val file = releaseResourceFile("owner.txt", true, "check/owner.txt")
            check(file.readText().trim() == ID && file.parentFile.parentFile.canonicalFile == getDataFolder().canonicalFile)
            file.writeText("local-$ID")
            check(releaseResourceFile("owner.txt", false, "check/owner.txt").readText() == "local-$ID")
            check(releaseResourceFile("datasource.yml", true, "check/fallback.txt").length() > 0)
            check(runCatching { releaseResourceFile("absent.txt") }.isFailure)
            check(!getDataFolder().resolve("absent.txt").exists())
        }
        report.checkCase("config") {
            check(config.file?.parentFile?.canonicalFile == getDataFolder().canonicalFile)
            check(node == ID && config.getString("owner") == ID)
        }
        report.checkCase("modules") {
            val loader = Plugin::class.java.classLoader
            check(Matrix::class.java.classLoader === loader)
            check(Matrix(arrayOf(doubleArrayOf(3.0))).multiply(2.0).get(1, 1) == 6.0)
            check(loader.loadClass("taboolib.expansion.CommandHelper").classLoader === loader)
            check(loader.getResource("taboolib/module/nms/MeteorReflection.class") == null)
            check((loader.getResource("taboolib/module/kether/Kether.class") != null) == WITH_KETHER)
            check((loader.getResource("taboolib/module/incision/IncisionBootstrap.class") != null) == (Platform.CURRENT == Platform.VELOCITY))
        }
        submit(delay = 8) {
            if (WITH_KETHER) {
                report.checkCase("ketherBuiltin") {
                    check(Kether.scriptRegistry.getParser("seq").isPresent) { "没有登记 seq" }
                    check(KetherShell.eval("seq [ literal one literal two ]", ScriptOptions()).getNow(null) == "two")
                }
                report.checkCase("ketherLocale") {
                    check(ScriptService.locale.file?.parentFile?.canonicalFile == getDataFolder().canonicalFile)
                }
            }
            report.checkCase("task") { verifyOwner() }
            report.checkCase("language") {
                check(Language.languageCodeTransfer["test"] == ID)
                check(console().asLangText("value", 7) == "$ID 7")
            }
            report.checkCase("peer") {
                check(getOpenContainer(id("TabooLib"))?.isValid == true)
                val peer = checkNotNull(getOpenContainer(id(PEER)))
                check(peer.isValid && getOpenContainers().any { it.name == id(PEER) })
                check(getOpenContainers().none { it.name == pluginId })
                check(peer.call("probe.identity", arrayOf(ID)).value == "$PEER/$ID")
                check(runCatching { peer.call("probe.failure", emptyArray()) }.isFailure)
                verifyOwner()
            }
            report.checkCase("event") {
                val event = SystemSelectLocaleEvent("probe/")
                event.call()
                check(event.locale.split('/').drop(2).sorted() == listOf(ID, PEER).sorted())
                verifyOwner()
            }
            submitChain {
                wait(75, DurationType.MILLIS)
                verifyOwner()
                pluginId
            }.whenComplete { value, error ->
                report.checkCase("chain") {
                    if (error != null) throw error
                    check(value == id(ID))
                }
                report.save("ready")
            }
        }
    }

    override fun call(name: String, data: Array<out Any>?): OpenResult = when (name) {
        "probe.identity" -> {
            verifyOwner()
            OpenResult.successful("$ID/${data!![0]}")
        }
        "probe.failure" -> error("模拟目标插件失败")
        else -> OpenResult.unhandled()
    }

    override fun onDisable() {
        report.checkCase("disable") {
            verifyOwner()
            check(report.phases.size == 3)
        }
    }
}
