package taboolib.module.kether

import org.tabooproject.reflex.ClassMethod
import org.tabooproject.reflex.ReflexClass
import taboolib.common.Inject
import taboolib.common.LifeCycle
import taboolib.common.TabooLibContext
import taboolib.common.inject.ClassVisitor
import taboolib.common.platform.Awake
import taboolib.common.platform.function.openContainerService
import taboolib.common.util.asList
import taboolib.module.configuration.Config
import taboolib.module.configuration.Configuration
import java.util.concurrent.ConcurrentHashMap

/**
 * TabooLibKotlin
 * taboolib.module.kether.KetherLoader
 *
 * @author sky
 * @since 2021/2/6 3:33 下午
 */
@Awake
@Inject
class KetherLoader : ClassVisitor(0) {

    // 访问器为每个插件单独创建，避免共享单例字段被最后一个消费者覆盖。
    @Config("kether.yml")
    internal var locale: Configuration? = null

    override fun visit(method: ClassMethod, owner: ReflexClass) {
        val isParser = method.isAnnotationPresent(KetherParser::class.java) && method.returnType == ScriptActionParser::class.java
        val isProperty = method.isAnnotationPresent(KetherProperty::class.java) && method.returnType == ScriptProperty::class.java
        if (!isParser && !isProperty) return
        val name = owner.name.orEmpty()
        if (!TabooLibContext.isFrameworkClass(name)) {
            registerDefinition(method, owner, isParser)
            return
        }
        // 代理平台可能由消费者首次补齐 Kether。只跳过已经成功登记的框架定义，
        // 首次发现时归引导上下文所有，避免该消费者卸载时一并撤销内置动作。
        val key = "$name#${method.name}"
        if (!frameworkDefinitions.add(key)) return
        val previous = TabooLibContext.bind(TabooLibContext.framework())
        try {
            registerDefinition(method, owner, isParser)
        } catch (error: Throwable) {
            frameworkDefinitions.remove(key)
            throw error
        } finally {
            TabooLibContext.unbind(previous)
        }
    }

    private fun registerDefinition(method: ClassMethod, owner: ReflexClass, isParser: Boolean) {
        val instance = findInstance(owner)
        if (isParser) {
            val parser = (if (instance == null) method.invokeStatic() else method.invoke(instance)) as ScriptActionParser<*>
            val annotation = method.getAnnotation(KetherParser::class.java)
            val value = annotation.property<Any>("value")?.asList()?.toTypedArray() ?: arrayOf()
            val namespace = annotation.property("namespace", "kether")
            registerParser(parser, value, namespace, annotation.property("shared", false))
        } else {
            val property = (if (instance == null) method.invokeStatic() else method.invoke(instance)) as ScriptProperty<*>
            val annotation = method.getAnnotation(KetherProperty::class.java)
            val bind = annotation.type("bind").instance ?: error("KetherProperty bind is null")
            registerProperty(property, bind, annotation.property("shared", false))
        }
    }

    override fun getLifeCycle(): LifeCycle {
        return LifeCycle.LOAD
    }

    @Inject
    companion object {

        private val frameworkDefinitions = ConcurrentHashMap.newKeySet<String>()

        // 对外共享一个回调地址，撤销记录仍属于注册插件，不能因一个消费者关闭而全部撤销。
        @Suppress("UNCHECKED_CAST")
        val sharedParser: ArrayList<Pair<Array<String>, String>>
            get() = TabooLibContext.current().extensions.getOrPut("kether.sharedParser") {
                ArrayList<Pair<Array<String>, String>>()
            } as ArrayList<Pair<Array<String>, String>>

        @Suppress("UNCHECKED_CAST")
        val sharedScriptProperty: ArrayList<Pair<String, String>>
            get() = TabooLibContext.current().extensions.getOrPut("kether.sharedScriptProperty") {
                ArrayList<Pair<String, String>>()
            } as ArrayList<Pair<String, String>>

        @Awake(LifeCycle.DISABLE)
        private fun cancel() {
            SharedKetherRegistrations.current()?.let { it.close(); return }
            openContainerService.externalContainers().forEach { remote ->
                sharedParser.forEach {
                    remote.call(StandardChannel.REMOTE_REMOVE_ACTION, arrayOf(it.first, it.second))
                }
                sharedScriptProperty.forEach {
                    remote.call(StandardChannel.REMOTE_REMOVE_PROPERTY, arrayOf(it.first, it.second))
                }
            }
        }

        /** 注册 Parser */
        fun registerParser(parser: ScriptActionParser<*>, name: Array<String>, namespace: String = "kether", shared: Boolean = false) {
            val consumer = sharedKetherContainer()
            val names = name.copyOf()
            consumer?.let { SharedKetherRegistrations.of(it).parser(names, namespace, parser, shared) }
            if (shared) {
                sharedParser += names to namespace
                openContainerService.externalContainers().forEach {
                    it.call(StandardChannel.REMOTE_ADD_ACTION, arrayOf(openContainerService.localContainerName, names, namespace))
                }
            }
            if (consumer == null) names.forEach { Kether.addAction(it, parser, namespace) }
        }

        /** 注册脚本属性。 */
        fun registerProperty(property: ScriptProperty<*>, bind: Class<*>, shared: Boolean = false) {
            val consumer = sharedKetherContainer()
            consumer?.let { SharedKetherRegistrations.of(it).property(bind, property, shared) }
            if (shared) {
                val name = propertyAddress(bind)
                sharedScriptProperty += name to property.id
                openContainerService.externalContainers().forEach {
                    it.call(StandardChannel.REMOTE_ADD_PROPERTY, arrayOf(openContainerService.localContainerName, name, property.dispatcher))
                }
            }
            if (consumer == null) Kether.addScriptProperty(bind, property)
        }
    }
}
