package taboolib.module.kether

import com.google.common.collect.ImmutableMap
import com.google.common.collect.Multimap
import taboolib.common.Inject
import taboolib.common.TabooLibContext
import taboolib.common.platform.PlatformFactory
import taboolib.common.platform.function.getDataFolder
import taboolib.common.util.replaceWithOrder
import taboolib.library.kether.DefaultRegistry
import taboolib.library.kether.QuestRegistry
import taboolib.library.kether.QuestService
import taboolib.library.kether.ServiceHolder
import taboolib.module.configuration.Configuration
import java.io.File
import java.util.*
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService

/**
 * @author IzzelAliz
 */
@Inject
object ScriptService : QuestService<ScriptContext> {

    init {
        ServiceHolder.setQuestServiceInstance(this)
    }

    private val registry = DefaultRegistry()
    private val syncExecutor = ScriptSchedulerExecutor

    /** 注册表供同一框架的脚本互用，工作目录和执行资源属于调用插件。 */
    val locale: Configuration
        get() = PlatformFactory.getAPI<KetherLoader>().locale ?: error("尚未加载 Kether 语言文件")

    val mainspace: Workspace
        get() = ScriptRuntime.current().workspace.value

    override fun getRegistry(): QuestRegistry {
        return registry
    }

    override fun getQuest(id: String): Optional<Script> {
        return Optional.ofNullable(mainspace.scripts[id])
    }

    override fun getQuestSettings(id: String): Map<String, Any?> {
        return Collections.unmodifiableMap(mainspace.scriptsSetting.getOrDefault(id, ImmutableMap.of()))
    }

    override fun getQuests(): Map<String, Script> {
        return Collections.unmodifiableMap(mainspace.scripts)
    }

    override fun getRunningQuests(): Multimap<String, ScriptContext> {
        return mainspace.runningScripts
    }

    override fun getRunningQuests(playerIdentifier: String): List<ScriptContext> {
        return Collections.unmodifiableList(mainspace.runningScripts[playerIdentifier])
    }

    override fun getExecutor(): Executor {
        return syncExecutor
    }

    override fun getAsyncExecutor(): ScheduledExecutorService {
        return ScriptRuntime.current().executor.value
    }

    override fun getLocalizedText(node: String, vararg params: Any): String {
        val locale = PlatformFactory.getAPIOrNull<KetherLoader>()?.locale
        return if (locale != null) {
            locale.getString(node, "{$node}")!!.replaceWithOrder(*params)
        } else {
            "{$node}(${params.joinToString(", ")})"
        }
    }

    override fun startQuest(context: ScriptContext) {
        mainspace.runScript(UUID.randomUUID().toString(), context)
    }

    override fun terminateQuest(context: ScriptContext) {
        mainspace.terminateScript(context)
    }
}

/** 共享消费者卸载时只停止自己的脚本和线程。 */
internal class ScriptRuntime private constructor(context: TabooLibContext) : AutoCloseable {

    companion object {
        fun current(): ScriptRuntime {
            val context = TabooLibContext.current()
            return context.resource(ScriptRuntime::class.java) { ScriptRuntime(context) }
        }
    }

    val workspace = lazy { Workspace(File(getDataFolder(), "kether")) }
    val mainCache = KetherShell.Cache()
    val transferCache = KetherShell.Cache()
    val transferNamespace = ArrayList<String>()
    var allowToleranceParser = true
    val executor = lazy {
        val factory = Executors.defaultThreadFactory()
        Executors.newScheduledThreadPool(2) { task ->
            factory.newThread {
                val previous = TabooLibContext.bind(context)
                try {
                    task.run()
                } finally {
                    TabooLibContext.unbind(previous)
                }
            }
        }
    }

    override fun close() {
        try {
            if (workspace.isInitialized()) workspace.value.cancelAll()
        } finally {
            if (executor.isInitialized()) executor.value.shutdownNow()
        }
    }
}
