package suite.@suffix@

import org.bukkit.Bukkit
import taboolib.common.LifeCycle
import taboolib.common.OpenListener
import taboolib.common.OpenResult
import taboolib.common.TabooLib
import taboolib.common.TabooLibContext
import taboolib.common.platform.Awake
import taboolib.common.platform.Plugin
import taboolib.common.platform.function.getOpenContainer
import taboolib.common.platform.function.getOpenContainers
import taboolib.common.platform.function.submit
import top.wcpe.taboolib.ioc.annotation.*
import top.wcpe.taboolib.ioc.bean.BeanContainer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE

private const val ID = "@id@"
private const val PEER = "@peer@"
private val results = Path.of(System.getProperty("shared.test.results"))

// 两个插件在 Paper 主线程顺序追加固定事件，重复回调不能覆盖先前的记录。
private fun record(stage: String) {
    Files.writeString(results.resolve("ioc.events"), "$ID $stage\n", CREATE, APPEND)
}

@Configuration
@PropertySource("shared-ioc.properties")
class Settings

class LocalCondition : Condition {
    override fun matches(context: ConditionContext): Boolean = context.getClassLoader() === javaClass.classLoader
}

@Service
@Conditional(LocalCondition::class)
@ConditionalOnClass("suite.@suffix@.Settings")
class LocalOnly

@Service("sameService")
class Greeting {
    @field:Value("\${probe.owner}")
    lateinit var owner: String

    @PostConstruct
    fun start() = record("created")

    @PreDestroy
    fun stop() = record("destroyed")
}

@Service
@ConditionalOnMissingClass("suite.@suffix@.Settings")
class Unexpected

@Service
class Endpoint {
    @field:Inject
    lateinit var service: Greeting
}

@Awake
object IocProbe : Plugin(), OpenListener {
    private val context = TabooLibContext.current()
    private var service: Greeting? = null

    override fun onLoad() {
        record("load")
        TabooLib.registerLifeCycleTask(LifeCycle.DISABLE, Int.MAX_VALUE) {
            check(!BeanContainer.initialized && BeanContainer.getBeanNames().isEmpty())
            service = null
            record("cleared")
        }
    }

    override fun onEnable() {
        record("enable")
    }

    override fun onActive() {
        try {
            verifyLocal()
            if (ID == System.getProperty("shared.test.survivor")) {
                submit(delay = 2) {
                    try {
                        exercise()
                    } finally {
                        Files.createFile(results.resolve("ioc-done"))
                    }
                }
            }
        } catch (error: Throwable) {
            Files.createFile(results.resolve("ioc-failed"))
            throw error
        }
    }

    private fun contexts(name: String): Map<*, *> {
        val field = TabooLibContext::class.java.getDeclaredField(name).apply { isAccessible = true }
        return field.get(null) as Map<*, *>
    }

    private fun verifyLocal() {
        val provider = checkNotNull(Bukkit.getPluginManager().getPlugin("TabooLib"))
        check(provider.isEnabled && provider.javaClass.classLoader === TabooLib::class.java.classLoader)
        check(javaClass.classLoader !== provider.javaClass.classLoader)
        val owner = checkNotNull(Bukkit.getPluginManager().getPlugin(ID))
        check(context.owner === owner && javaClass.classLoader === owner.javaClass.classLoader)
        check(BeanContainer.javaClass.classLoader === javaClass.classLoader && BeanContainer.initialized)
        // 临时解除线程绑定，确保真实调用栈缓存已有条目，停用后的清理检查才有意义。
        val bound = TabooLibContext.getBound()
        try {
            TabooLibContext.unbind(null)
            check(TabooLibContext.current() === context)
            check(contexts("CALLER_CACHE")[javaClass] === context)
        } finally {
            TabooLibContext.unbind(bound)
        }
        check(contexts("REGISTRY")[context.name] === context)
        record("framework")
        check(BeanContainer.getBean(LocalOnly::class.java) != null)
        check(BeanContainer.getBean(Unexpected::class.java) == null)
        record("condition")
        val greeting = checkNotNull(BeanContainer.getBean(Greeting::class.java, "sameService"))
        check(greeting.javaClass.classLoader === javaClass.classLoader)
        service = greeting
        check(answer() == ID)
        record("ready")
    }

    private fun answer(): String {
        check(TabooLibContext.current() === context && Plugin.getInstance() === this)
        val endpoint = checkNotNull(BeanContainer.getBean(Endpoint::class.java))
        check(endpoint.service === service)
        return endpoint.service.owner
    }

    private fun visit(method: String) {
        val peer = checkNotNull(getOpenContainer(PEER))
        val data = arrayOf<Any>(TabooLib::class.java, context, BeanContainer, checkNotNull(service))
        val before = TabooLibContext.getBound()
        check(peer.call(method, data).value == PEER)
        check(TabooLibContext.getBound() === before)
        check(answer() == ID)
        record("cross")
    }

    override fun call(name: String, data: Array<out Any>?): OpenResult {
        if (name == "ioc.ping") return OpenResult.successful(ID)
        if (name != "ioc.visit" && name != "ioc.reply") return OpenResult.unhandled()
        check(TabooLibContext.getBound() === context)
        val (framework, caller, container, bean) = checkNotNull(data)
        check(framework === TabooLib::class.java && caller !== context)
        check(container !== BeanContainer && bean !== service)
        check(checkNotNull(bean).javaClass.classLoader !== javaClass.classLoader)
        if (name == "ioc.visit") visit("ioc.reply")
        return OpenResult.successful(answer())
    }

    private fun exercise() {
        check(Bukkit.isPrimaryThread() && Bukkit.getName() == "Paper")
        visit("ioc.visit")
        val target = checkNotNull(Bukkit.getPluginManager().getPlugin(PEER))
        val handle = checkNotNull(getOpenContainer(PEER))
        val old = checkNotNull(TabooLibContext.findByOwner(target))
        check(handle.isValid && old !== context)
        check(handle.call("ioc.ping", emptyArray()).value == PEER)
        Bukkit.getPluginManager().disablePlugin(target)
        check(!target.isEnabled && TabooLibContext.findByOwner(target) == null)
        check(!handle.isValid && getOpenContainer(PEER) == null && getOpenContainers().none { it.name == PEER })
        check(runCatching { handle.call("ioc.ping", emptyArray()) }.exceptionOrNull() is IllegalStateException)
        // findByOwner 会过滤已释放的上下文，还要排除注册表或调用栈缓存仍持有它的情况。
        for (name in listOf("REGISTRY", "CALLER_CACHE")) {
            val map = contexts(name)
            check(map.values.none { it === old })
            check(map.keys.none { it is Class<*> && it.classLoader === target.javaClass.classLoader })
        }
        check(contexts("CALLER_CACHE")[javaClass] === context)
        record("released")
        check(TabooLibContext.findByOwner(checkNotNull(context.owner)) === context)
        check(answer() == ID)
        record("survived")
    }

    override fun onDisable() {
        record("disable")
    }
}
