package taboolib.module.configuration

import org.tabooproject.reflex.ClassField
import org.tabooproject.reflex.ReflexClass
import taboolib.common.Inject
import taboolib.common.LifeCycle
import taboolib.common.PrimitiveIO
import taboolib.common.env.RuntimeDependencies
import taboolib.common.env.RuntimeDependency
import taboolib.common.inject.ClassVisitor
import taboolib.common.platform.Awake
import taboolib.common.platform.PlatformFactory
import taboolib.common.platform.function.releaseResourceFile
import taboolib.common5.FileWatcher

@RuntimeDependencies(
    RuntimeDependency(
        "!org.yaml:snakeyaml:2.6",
        test = "!org.yaml.snakeyaml_2_6.Yaml",
        relocate = ["!org.yaml.snakeyaml", "!org.yaml.snakeyaml_2_6"]
    ),
    RuntimeDependency(
        "!com.typesafe:config:1.4.3",
        test = "!com.typesafe.config_1_4_3.Config",
        relocate = ["!com.typesafe.config", "!com.typesafe.config_1_4_3"]
    ),
    RuntimeDependency(
        "!com.electronwill.night-config:core:3.6.7",
        test = "!com.electronwill.nightconfig_3_6_7.core.Config",
        relocate = ["!com.electronwill.nightconfig", "!com.electronwill.nightconfig_3_6_7", "!com.typesafe.config", "!com.typesafe.config_1_4_3"]
    ),
    RuntimeDependency(
        "!com.electronwill.night-config:toml:3.6.7",
        test = "!com.electronwill.nightconfig_3_6_7.toml.TomlFormat",
        relocate = ["!com.electronwill.nightconfig", "!com.electronwill.nightconfig_3_6_7", "!com.typesafe.config", "!com.typesafe.config_1_4_3"]
    ),
    RuntimeDependency(
        "!com.electronwill.night-config:json:3.6.7",
        test = "!com.electronwill.nightconfig_3_6_7.json.JsonFormat",
        relocate = ["!com.electronwill.nightconfig", "!com.electronwill.nightconfig_3_6_7", "!com.typesafe.config", "!com.typesafe.config_1_4_3"]
    ),
    RuntimeDependency(
        "!com.electronwill.night-config:hocon:3.6.7",
        test = "!com.electronwill.nightconfig_3_6_7.hocon.HoconFormat",
        relocate = ["!com.electronwill.nightconfig", "!com.electronwill.nightconfig_3_6_7", "!com.typesafe.config", "!com.typesafe.config_1_4_3"]
    )
)
@Inject
@Awake
class ConfigLoader : ClassVisitor(1) {

    override fun visit(field: ClassField, owner: ReflexClass) {
        if (field.isAnnotationPresent(Config::class.java)) {
            val configAnno = field.getAnnotation(Config::class.java)
            val name = configAnno.property("value", "config.yml")
            val target = configAnno.property("target", name).let {
                it.ifEmpty { name }
            }
            if (files.containsKey(name)) {
                field.set(findInstance(owner), files[name]!!.configuration)
            } else {
                val file = releaseResourceFile(name, target = target)
                // 兼容模式加载
                val conf = if (field.fieldType == SecuredFile::class.java) {
                    SecuredFile.loadConfiguration(file)
                } else {
                    Configuration.loadFromFile(file, concurrent = configAnno.property("concurrent", true))
                }
                // 赋值
                field.set(findInstance(owner), conf)
                // 自动重载
                if (configAnno.property("autoReload", false)) {
                    PrimitiveIO.debug("正在监听文件变更: ${file.absolutePath}")
                    FileWatcher.INSTANCE.addSimpleListener(file) {
                        PrimitiveIO.debug("文件变更: ${file.absolutePath}")
                        if (file.exists()) {
                            conf.loadFromFile(file)
                        }
                    }
                }
                val configFile = ConfigNodeFile(conf, file)
                conf.onReload {
                    val loader = PlatformFactory.getAPI<ConfigNodeLoader>(ConfigNodeLoader::class.java.name)
                    configFile.nodes.forEach { loader.visit(it, owner) }
                }
                files[name] = configFile
                // 开发模式
                PrimitiveIO.debug("加载配置文件: ${file.absolutePath}")
            }
        }
    }

    override fun getLifeCycle(): LifeCycle {
        return LifeCycle.INIT
    }

    companion object {

        /**
         * 配置文件缓存（插件上下文名 → 文件名 → 配置）。
         * <p>
         * 共享框架模式下进程内只有一个 ConfigLoader 类，但每个插件的 config.yml
         * 是各自 jar 里的独立资源——若按文件名全局共享一份缓存，后加载的插件会
         * 命中先加载插件的同名配置（跨插件串配置，且互相覆盖 FileWatcher）。
         * 因此缓存键必须包含上下文名；访问入口统一走 [files]（按当前上下文解析）。
         */
        private val filesByContext = HashMap<String, HashMap<String, ConfigNodeFile>>()

        /**
         * 当前插件上下文名下的配置文件缓存。
         * 注入流程（ClassVisitor.visit）始终在当前插件上下文内执行，
         * 因此按 TabooLibContext.current() 归属是安全的。
         */
        val files: HashMap<String, ConfigNodeFile>
            get() {
                val ctxName = taboolib.common.TabooLibContext.current().name
                return synchronized(filesByContext) {
                    filesByContext.getOrPut(ctxName) { HashMap() }
                }
            }
    }
}