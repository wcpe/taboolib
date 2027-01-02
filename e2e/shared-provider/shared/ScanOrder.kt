package suite.@suffix@

import taboolib.common.LifeCycle
import taboolib.common.TabooLib
import taboolib.common.io.runningClassMapInJar
import taboolib.common.platform.Awake
import taboolib.common.platform.PlatformFactory
import taboolib.common.platform.PlatformService
import java.util.jar.JarFile

@PlatformService
internal interface ScanService

private val calls = mutableListOf<Class<*>>()
private val priorities = mutableListOf<Class<*>>()

@Awake
internal object ZuluService : ScanService {
    @Awake(LifeCycle.LOAD)
    fun register() {
        TabooLib.registerLifeCycleTask(LifeCycle.ENABLE, -10) { priorities += javaClass }
    }

    @Awake(LifeCycle.ENABLE)
    fun enable() {
        calls += javaClass
    }
}

@Awake
internal object AlphaService : ScanService {
    @Awake(LifeCycle.LOAD)
    fun register() {
        TabooLib.registerLifeCycleTask(LifeCycle.ENABLE, 10) { priorities += javaClass }
    }

    @Awake(LifeCycle.ENABLE)
    fun enable() {
        calls += javaClass
    }
}

/** 独立读取插件中央目录作为期望值，不能拿扫描结果本身作对照。 */
internal fun verifyScanOrder() {
    val services = listOf(ZuluService.javaClass, AlphaService.javaClass).associateBy { it.name.replace('.', '/') + ".class" }
    val jar = ScanService::class.java.protectionDomain.codeSource.location
    val order = JarFile(java.io.File(jar.toURI())).use { file ->
        file.entries().asSequence().mapNotNull { services[it.name] }.toList()
    }
    check(order.size == 2 && calls == order) { "唤醒顺序 $calls 与目录 $order 不符" }
    check(priorities == listOf(ZuluService.javaClass, AlphaService.javaClass)) { "显式优先级失效 $priorities" }
    check(PlatformFactory.getService<ScanService>().javaClass === order.last())
}

/** 同一全限定名，字段名称与自引用签名由各自消费者提供。 */
internal fun verifyDuplicate() {
    val type = runningClassMapInJar.getValue("suite.collision.Twin").structure
    val source = requireNotNull(type.owner.instance)
    check(source.classLoader === ScanService::class.java.classLoader)
    val field = type.fields.single()
    check(field.name == "@suffix@" && field.fieldType === source)
    check(source.getDeclaredField(field.name).type === source)
}
