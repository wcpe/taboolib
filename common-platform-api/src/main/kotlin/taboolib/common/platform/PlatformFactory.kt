package taboolib.common.platform

import org.tabooproject.reflex.ReflexClass
import org.tabooproject.reflex.serializer.BinaryReader
import org.tabooproject.reflex.serializer.BinaryWriter
import taboolib.common.*
import taboolib.common.env.RuntimeEnv
import taboolib.common.inject.ClassVisitor
import taboolib.common.inject.ClassVisitorHandler
import taboolib.common.io.*
import taboolib.common.platform.function.registerLifeCycleTask
import taboolib.common.platform.function.unregisterCommands
import taboolib.common.util.t
import java.util.concurrent.ConcurrentHashMap

@Suppress("UNCHECKED_CAST")
object PlatformFactory {

    /**
     * 当前插件的跨平台注入缓存名称。
     *
     * 必须是 getter 而非冻结值：[BinaryCache.primarySrcId] 在共享框架模式下按当前插件上下文
     * 解析（per-plugin），冻结会把首个插件的缓存名钉死到所有插件上。
     */
    val injectCacheName: String
        get() = "inject/${BinaryCache.SCAN_GENERATION}/platform-${BinaryCache.primarySrcId}"

    /** 已被唤醒的类 */
    val awokenMap: ConcurrentHashMap<String, Any>
        get() = TabooLib.getAwakenedClasses() as ConcurrentHashMap

    /**
     * 已注册的服务。
     *
     * 本体在各插件的 [TabooLibContext.serviceMap] 中，这里只是路由到当前插件上下文的门面：
     * 共享框架模式下每个插件注册/解析到的必须是自己上下文里的服务实例。
     */
    val serviceMap: ConcurrentHashMap<String, Any>
        get() = TabooLibContext.current().serviceMap

    @JvmStatic
    private fun init() {
        // 在 CONST 生命周期下注册优先级为 0 的任务
        registerLifeCycleTask(LifeCycle.CONST) {
            // 注册 Awake 接口
            try {
                LifeCycle.values().forEach { ClassVisitorHandler.register(ClassVisitorAwake(it)) }
            } catch (_: NoClassDefFoundError) {
            }

            // 获取所有运行类
            val includedClasses = ClassVisitorHandler.getClasses()

            // 开发环境
            if (PrimitiveSettings.IS_DEBUG_MODE) {
                // 注意：只输出不触发全量反序列化的统计信息
                // runningExactClasses 和 runningClassesWithoutLibrary 会触发全量遍历，在调试模式下跳过
                PrimitiveIO.debug("RunningClasses (All)            : {0}", runningClassMapInJar.size + extraLoadedClasses.size)
                PrimitiveIO.debug("RunningClasses (Jar)            : {0}", runningClassMapInJar.size)
                PrimitiveIO.debug("RunningClasses (Included)       : {0}", includedClasses.size)
            }

            val time = System.nanoTime()
            // 是否有缓存
            val useCache = BinaryCache.read(injectCacheName, BinaryCache.primarySrcVersion) { bytes ->
                // 覆盖度校验：缓存里的唤醒类必须覆盖当前所有带 @Awake 的类，
                // 否则说明这份缓存是残缺的（典型来源：写缓存时某个 TabooLib 模块尚未下载落地，
                // 模块里的 @Awake 类不在缓存名单里且版本校验发现不了）。
                // 残缺缓存直接弃用回退全量扫描，避免模块类永远醒不来。
                val missing = missingAwakeClasses(bytes, includedClasses)
                if (missing.isNotEmpty()) {
                    PrimitiveIO.warning("跨平台注入缓存缺少 {0} 个唤醒类（{1}），已弃用并重新扫描。", missing.size, missing.take(5))
                    null
                } else {
                    injectByCache(bytes, time)
                    Unit
                }
            }
            if (useCache == null) {
                inject(includedClasses, time)
            }
        }

        // 在 DISABLE 生命周期下注册优先级为 1 的任务
        registerLifeCycleTask(LifeCycle.DISABLE, 1) {
            runCatching { unregisterCommands() }
            runCatching {
                awokenMap.values.forEach {
                    if (it is Releasable) {
                        it.release()
                    }
                }
            }
        }
    }

    /**
     * 获取已被唤醒的 API 实例
     */
    fun <T> getAPI(name: String) = (awokenMap[name] ?: error("API ($name) not found, currently: ${awokenMap.keys}")) as T

    /**
     * 获取已注册的跨平台服务
     */
    fun <T> getService(name: String) = (serviceMap[name] ?: error("Service ($name) not found, currently: ${serviceMap.keys}")) as T

    /**
     * 获取已被唤醒的 API 实例
     */
    inline fun <reified T> getAPI(): T = getAPI(T::class.java.name)

    /**
     * 获取已被唤醒的 API 实例（可能为空）
     */
    inline fun <reified T> getAPIOrNull() = awokenMap[T::class.java.name] as? T

    /**
     * 获取已注册的跨平台服务
     */
    inline fun <reified T> getService(): T = getService(T::class.java.name)

    /**
     * 获取已注册的跨平台服务（可能为空）
     */
    inline fun <reified T> getServiceOrNull() = serviceMap[T::class.java.name] as? T

    /**
     * 注册 API 实例
     */
    inline fun <reified T : Any> registerAPI(instance: T) {
        awokenMap[T::class.java.name] = instance
    }

    /**
     * 注册跨平台服务
     */
    inline fun <reified T : Any> registerService(instance: T) {
        serviceMap[T::class.java.name] = instance
    }

    private data class CachedAwakeInstance(val meta: AwakeClass, val instance: Any)

    /**
     * 注入缓存字节的解析结果。
     */
    private data class InjectCacheData(
        val envNames: List<String>,
        val mainName: String?,
        val awakeClasses: List<AwakeClass>,
    )

    /**
     * 按 [inject] 的写出格式解析注入缓存字节。
     *
     * 缓存格式只在此处维护：覆盖度校验（[readCachedAwakeNames]）与回放（[injectByCache]）共用，
     * 避免两处各自解析格式、调整格式时漏改导致错位。
     */
    private fun parseInjectCache(bytes: ByteArray): InjectCacheData {
        val reader = BinaryReader(bytes)
        val envNames = reader.readList { reader.readString() }
        val mainName = reader.readNullableString()
        val awakeClasses = reader.readList {
            AwakeClass(reader.readString(), reader.readBoolean(), reader.readList { reader.readString() })
        }
        return InjectCacheData(envNames, mainName, awakeClasses)
    }

    /**
     * 读取缓存里记录的唤醒类名单（只读解析，不产生任何副作用）。
     */
    internal fun readCachedAwakeNames(bytes: ByteArray): List<String> {
        return parseInjectCache(bytes).awakeClasses.map { it.name }
    }

    /**
     * 覆盖度校验：返回「当前扫描到带 @Awake 但缓存里缺失」的类名。
     *
     * 空列表表示缓存完整可用。非空说明这份缓存写于某个类尚未进入扫描范围时
     * （典型是 TabooLib 模块尚未下载落地），必须弃用重扫。
     */
    internal fun missingAwakeClasses(bytes: ByteArray, includedClasses: Set<ReflexClass>): List<String> {
        val cached = readCachedAwakeNames(bytes).toSet()
        return includedClasses
            .filter { it.hasAnnotation(Awake::class.java) }
            .map { it.name!! }
            .filter { it !in cached }
    }

    private fun injectByCache(bytes: ByteArray, time: Long) {
        val (envNames, mainName, awakeClasses) = parseInjectCache(bytes)

        // 先解析依赖清单并完成依赖注入，保持缓存回放与非缓存路径的初始化顺序一致。
        val envClasses = envNames.map { name ->
            requireNotNull(runningClassMap[name]) { "平台缓存引用的类不存在: $name" }
        }
        envClasses.forEach { RuntimeEnv.ENV.inject(it) }

        // 缓存回放必须在写入全局注册表前完整解析引用的主类、唤醒类和实例；
        // 否则坏记录在中途触发回退扫描时，已注册的访问器会被重复注册。
        val mainInstance = mainName?.let { name ->
            val main = requireNotNull(runningClassMap[name]) { "平台缓存引用的主类不存在: $name" }
            requireNotNull(main.getInstance() ?: main.newInstance()) { "平台缓存引用的主类无法实例化: $name" } as Plugin
        }
        val awakeInstances = awakeClasses.map { awake ->
            val cls = requireNotNull(runningClassMap[awake.name]) { "平台缓存引用的唤醒类不存在: ${awake.name}" }
            val instance = requireNotNull(cls.getInstance() ?: cls.newInstance()) { "平台缓存引用的唤醒类无法实例化: ${awake.name}" }
            if (awake.isClassVisitor && instance !is ClassVisitor) {
                error("平台缓存引用的访问器类型不正确: ${awake.name}")
            }
            CachedAwakeInstance(awake, instance)
        }

        // 代理主类
        if (mainInstance != null) {
            Plugin.setInstance(mainInstance)
        }

        // 自唤醒
        awakeInstances.forEach {
            // 是依赖注入接口
            if (it.meta.isClassVisitor) {
                ClassVisitorHandler.register(it.instance as ClassVisitor)
            }
            // 是平台服务
            it.meta.platformService.forEach { name ->
                serviceMap[name] = it.instance
            }
            awokenMap[it.meta.name] = it.instance
        }

        // 调试信息
        if (PrimitiveSettings.IS_DEBUG_MODE) {
            PrimitiveIO.debug("跨平台服务初始化完成，用时 {0} 毫秒。(使用 BinaryCache）", (System.nanoTime() - time) / 1_000_000)
        }
    }

    private fun inject(includedClasses: Set<ReflexClass>, time: Long) {
        var injected = 0
        val writer = BinaryWriter()

        val envList = arrayListOf<String>()
        var main: String? = null
        val awakeClassList = arrayListOf<AwakeClass>()

        // 加载运行环境
        for (cls in includedClasses) {
            try {
                val i = RuntimeEnv.ENV.inject(cls)
                if (i > 0) {
                    injected += i
                    envList += cls.name!!
                }
            } catch (_: NoClassDefFoundError) {
            } catch (ex: Throwable) {
                ex.printStackTrace()
            }
        }

        // 加载接口
        for (cls in includedClasses) {
            // 插件实例
            if (cls.structure.superclass?.name == Plugin::class.java.name) {
                Plugin.setInstance((cls.getInstance() ?: cls.newInstance()) as Plugin)
                main = cls.name
            }
            // 自唤醒
            if (cls.hasAnnotation(Awake::class.java)) {
                val instance = cls.getInstance() ?: cls.newInstance()
                if (instance != null) {
                    // 依赖注入接口
                    var isClassVisitor = false
                    if (ClassVisitor::class.java.isInstance(instance)) {
                        isClassVisitor = true
                        ClassVisitorHandler.register(instance as ClassVisitor)
                    }
                    // 平台服务
                    val platformService = arrayListOf<String>()
                    cls.interfaces.filter { it.hasAnnotation(PlatformService::class.java) }.forEach {
                        platformService += it.name!!
                        serviceMap[it.name!!] = instance
                    }
                    awokenMap[cls.name!!] = instance
                    awakeClassList += AwakeClass(cls.name!!, isClassVisitor, platformService)
                } else {
                    PrimitiveIO.error(
                        """
                            无法激活 ${cls.name} 的 @Awake 注解
                            Failed to enforce @Awake annotation on ${cls.name}
                        """.t()
                    )
                }
            }
        }

        // 写入缓存
        writer.writeList(envList) { writer.writeNullableString(it) }
        writer.writeNullableString(main)
        writer.writeList(awakeClassList)

        // 保存缓存；候选扫描有失败时本次清单不完整，写入缓存会让修复后的类在下一次启动仍缺失
        val failedCandidates = ClassVisitorHandler.getFailedCandidateCount()
        if (failedCandidates == 0) {
            BinaryCache.save(injectCacheName, BinaryCache.primarySrcVersion, writer.toByteArray())
        } else {
            PrimitiveIO.warning("检测到 {0} 个候选类读取失败，本次不写入跨平台注入缓存。", failedCandidates)
        }

        // 调试信息
        if (PrimitiveSettings.IS_DEBUG_MODE) {
            PrimitiveIO.debug("跨平台服务初始化完成，用时 {0} 毫秒。", (System.nanoTime() - time) / 1_000_000)
            PrimitiveIO.debug("  唤醒: {0}", awokenMap.size)
            PrimitiveIO.debug("  注入: {0}", injected)
            PrimitiveIO.debug("  服务: {0}", serviceMap.size)
            serviceMap.forEach { (k, v) ->
                PrimitiveIO.debug(" = {0} ({1})", k.substringAfterLast('.'), v.javaClass.simpleName)
            }
        }
    }
}
