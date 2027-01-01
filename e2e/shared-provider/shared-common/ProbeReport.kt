package suite.@suffix@

import kotlinx.coroutines.CoroutineScope
import taboolib.common.LifeCycle
import taboolib.common.PrimitiveSettings
import taboolib.common.TabooLib
import taboolib.common.TabooLibContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/** 同一检查重复运行时保留失败，结果文件一次性替换，避免驱动读到尚未写完的记录。 */
internal class ProbeReport(private val id: String, private val platform: () -> String) {

    val owner = TabooLibContext.current()
    @Volatile private var providerHash: String? = null
    val outcomes = ConcurrentHashMap<String, String>()
    val phases = ArrayList<LifeCycle>()
    val folder = File(requireNotNull(System.getProperty("shared.test.results")) { "测试插件仅供隔离验收驱动使用" })

    /** 验证实际加载的运行库和消费插件的类引用，兼容原版 6.4.7 对照场景。 */
    fun verifyRuntime() {
        if (System.getProperty("shared.test.candidate") != null) {
            val provider = File(TabooLib::class.java.protectionDomain.codeSource.location.toURI())
            val digest = MessageDigest.getInstance("SHA-256").digest(provider.readBytes())
            providerHash = digest.joinToString("") { "%02x".format(it) }
        }
        check(TabooLib.isKotlinEnvironment() && TabooLib.isKotlinCoroutinesEnvironment())
        val standard = Lazy::class.java
        val coroutine = CoroutineScope::class.java
        check(standard.name == PrimitiveSettings.getRelocatedKotlinVersion() + ".Lazy")
        check(coroutine.name == PrimitiveSettings.getRelocatedKotlinCoroutinesVersion() + ".CoroutineScope")
        check(Class.forName("kotlinx.coroutines.CoroutineScope") === coroutine)
        if (PrimitiveSettings.VERSION_PROPERTIES.getProperty("kotlin-relocation") == "shared") {
            check(standard.name == "taboolib.kotlin.Lazy" && coroutine.name == "taboolib.kotlinx.coroutines.CoroutineScope")
            check(standard.classLoader === TabooLib::class.java.classLoader)
            check(coroutine.classLoader === TabooLib::class.java.classLoader)
        }
    }

    fun watchShutdown() {
        TabooLib.registerLifeCycleTask(LifeCycle.DISABLE, Int.MAX_VALUE) {
            phases += TabooLib.getCurrentLifeCycle()
            checkCase("shutdown") {
                check(TabooLibContext.current() === owner && outcomes.containsKey("disable"))
                check(phases == listOf(LifeCycle.LOAD, LifeCycle.ENABLE, LifeCycle.ACTIVE, LifeCycle.DISABLE))
            }
            save("disable")
        }
    }

    fun checkCase(key: String, block: () -> Unit) {
        try {
            block()
            outcomes.putIfAbsent(key, "PASS")
        } catch (error: Throwable) {
            outcomes[key] = "FAIL ${error.javaClass.name} ${error.message}"
            error.printStackTrace()
        }
    }

    fun save(stage: String) {
        val data = Properties()
        data.putAll(outcomes)
        data.setProperty("status", if (outcomes.isNotEmpty() && outcomes.values.all { it == "PASS" }) "PASS" else "FAIL")
        data.setProperty("message", "$id $stage")
        data.setProperty("phases", phases.joinToString(","))
        data.setProperty("finder", owner.classFinder.javaClass.name)
        data.setProperty("platform", platform())
        System.getProperty("shared.test.candidate")?.let { data.setProperty("binding", it) }
        providerHash?.let { data.setProperty("providerSha256", it) }
        val tmp = Files.createTempFile(folder.toPath(), id, ".tmp")
        Files.newOutputStream(tmp).use { data.store(it, null) }
        Files.move(tmp, folder.resolve("$id-$stage.properties").toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
