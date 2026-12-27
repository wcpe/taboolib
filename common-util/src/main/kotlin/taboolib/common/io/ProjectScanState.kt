package taboolib.common.io

import org.tabooproject.reflex.ReflexClass
import taboolib.common.PrimitiveIO
import taboolib.common.TabooLib
import taboolib.common.TabooLibContext
import taboolib.common.util.CompositeClassMap
import taboolib.common.util.execution
import java.net.URL
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.collections.AbstractMap
import kotlin.collections.AbstractSet

/**
 * 每插件的扫描状态。
 * <p>
 * 共享框架模式（多个插件共用同一份 taboolib.* 类）下，扫描结果不再天然按插件隔离：
 * 各插件的本体 jar 不同，类图必须各扫各的。这里把扫描产物挂到插件上下文
 * （extensions["taboolib.scan"]）上，原有顶层 facade 转发到这里。
 * <p>
 * 注意「由 ClassAppender 加载的模块内容」（extraLoaded*）不在此处——模块 jar 是
 * 进程级同一批文件、同一个 Class，必须保持全局共享（见 .tmp/p2-design.md D3）。
 *
 * @param owner 持有本状态的插件上下文（扫描根与类解析都以它为准，
 *              而不是读取时的 TabooLibContext.current()——避免懒计算落到
 *              未绑定线程时被错误归因到首个插件）
 */
class ProjectScanState internal constructor(private val owner: TabooLibContext) {

    /**
     * 当前插件的所有类（在本体中）。
     * 懒计算：首次访问时扫描本插件的 jar，结果长期持有。
     * <p>
     * 共享框架模式下还要并入「框架 jar 中的框架类」：消费者插件的 jar 里没有
     * taboolib 模块/平台实现类（它们由提供者插件承载），不并入的话服务注册、
     * @Awake 注入全部缺失；但框架 jar 里可能混有提供者插件的业务类，必须按
     * 框架包名过滤，否则会把提供者的业务类错误唤醒到本插件。
     */
    val runningClassMapInJar: Map<String, ReflexClass> by lazy(LazyThreadSafetyMode.NONE) {
        val (map, time) = execution {
            // 直接使用 LazyReflexClassMap，不要复制到 HashMap（会触发全部反序列化）
            val baseMap = scanRoot().getClasses()
            // 框架 jar 中的框架类（仅当框架位置与本插件 jar 不同时才需要扫描）
            val frameworkMap = scanFrameworkClasses()
            // 额外扫描入口
            val extraMaps = mutableListOf<Map<String, ReflexClass>>()
            System.getProperty("taboolib.scan")?.split(',')?.forEach { name ->
                if (name.isEmpty()) return@forEach
                extraMaps += Class.forName(name).protectionDomain.codeSource.location.getClasses()
            }
            // 扫描额外主类
            val main = System.getProperty("taboolib.main")
            if (main != null) {
                extraMaps += Class.forName(main).protectionDomain.codeSource.location.getClasses()
            }
            // 组装：本插件类图 + 框架类图 + 额外入口（保持懒加载，不复制）
            val maps = mutableListOf<Map<String, ReflexClass>>()
            if (frameworkMap != null) {
                maps += frameworkMap
            }
            maps += baseMap
            maps += extraMaps
            if (maps.size == 1) {
                baseMap
            } else {
                CompositeClassMap(maps)
            }
        }
        PrimitiveIO.debug("ProjectScanner 扫描到 {0} 个类，用时 {1} 毫秒。", map.size, time)
        map
    }

    /**
     * 当前插件的所有资源文件（在本体中）。
     * 懒计算：首次访问时扫描本插件的 jar，结果长期持有。
     */
    val runningResourcesInJar: Map<String, ByteArray> by lazy(LazyThreadSafetyMode.NONE) {
        val (map, time) = execution {
            val maps = mutableListOf(scanRoot().getResourceView())
            // 共享框架模式：并入框架 jar 中框架命名空间下的资源（语言文件、模块内置资源）。
            // 资源没有包结构可依托，按路径前缀保守过滤（taboolib/ 与 META-INF/taboolib/），
            // 避免把提供者插件的业务资源（config.yml、插件数据等）并入本插件。
            val frameworkLocation = TabooLib::class.java.protectionDomain.codeSource.location
            if (!sameFile(frameworkLocation, scanRoot())) {
                val frameworkResources = frameworkLocation.getResourceView().filterKeys {
                    it == "mapping.json" ||
                        it == "kether.yml" ||
                        it == "datasource.yml" ||
                        it.startsWith("taboolib/") ||
                        it.startsWith("META-INF/taboolib")
                }
                if (frameworkResources.isNotEmpty()) {
                    maps += frameworkResources
                }
            }
            // 额外扫描入口
            System.getProperty("taboolib.scan")?.split(",")?.forEach { name ->
                if (name.isEmpty()) return@forEach
                PrimitiveIO.println("Scanning $name")
                maps += Class.forName(name).protectionDomain.codeSource.location.getResourceView()
            }
            // 扫描额外主类
            val main = System.getProperty("taboolib.main")
            if (main != null) {
                maps += Class.forName(main).protectionDomain.codeSource.location.getResourceView()
            }
            ResourceMap.combine(maps)
        }
        PrimitiveIO.debug("ProjectScanner 扫描到 {0} 个资源文件，用时 {1} 毫秒。", map.size, time)
        map
    }

    /**
     * 本插件扫描范围内「TabooLib 自身类 + 带类级 @Inject」的类名集合。
     * null 表示未知（没有侧文件），此时 ClassVisitorHandler 第一阶段不做预过滤。
     */
    var taboolibInjectClasses: Set<String>? = null

    init {
        // 共享框架模式下，模块 jar 的扫描集中发生在启动期（归属首个插件的上下文），
        // 后加载插件的扫描状态创建时已错过那次累加；从进程级并集播种，保证
        // isTabooLibInjectCandidate 预过滤不会错丢模块里带类级 @Inject 的框架类
        // （如 bukkit-nms 的 ProtocolHandler）。
        val seed = scannedInjectClassesUnion
        if (seed.isNotEmpty()) {
            taboolibInjectClasses = HashSet(seed)
        }
    }

    /**
     * 累加「框架类 + 类级 @Inject」名单：写入本插件状态，同时并入进程级并集
     * （供之后创建的插件上下文播种，见 init）。
     */
    fun addTaboolibInjectClasses(inject: Set<String>) {
        if (inject.isEmpty()) return
        taboolibInjectClasses = (taboolibInjectClasses ?: emptySet()) + inject
        scannedInjectClassesUnion += inject
    }

    /**
     * 扫描根：本插件的源文件；上下文中缺失时回落到框架自身位置（旧行为）。
     */
    private fun scanRoot(): URL {
        val sourceFile = owner.sourceFile
        if (sourceFile != null) {
            return sourceFile.toURI().toURL()
        }
        return TabooLib::class.java.protectionDomain.codeSource.location
    }

    /**
     * 框架包名前缀（如 {@code org.example.taboolib}；未重定位/共享模式下为裸 {@code taboolib}）。
     */
    private val frameworkPrefix: String by lazy {
        val self = TabooLib::class.java.name
        val suffix = ".common.TabooLib"
        if (self.endsWith(suffix)) self.substring(0, self.length - suffix.length) else "taboolib"
    }

    /**
     * 扫描框架 jar 中的框架类（共享框架模式用）。
     * <p>
     * 返回 null 表示框架位置与本插件 jar 相同（本插件自己就是框架承载者，
     * 旧行为：全量扫描已由 baseMap 覆盖，无需再过滤）；否则返回按框架包名
     * 过滤后的类图——提供者 jar 里混有的业务类不会进入本插件的扫描结果。
     * 内容若已被 BinaryCache 缓存（同一 jar 文件），直接命中缓存，代价可控。
     */
    private fun scanFrameworkClasses(): Map<String, ReflexClass>? {
        val frameworkLocation = TabooLib::class.java.protectionDomain.codeSource.location
        val ownRoot = scanRoot()
        if (sameFile(frameworkLocation, ownRoot)) {
            return null
        }
        val scanned = frameworkLocation.getClasses()
        val filtered = filterFrameworkClasses(scanned, frameworkPrefix)
        if (filtered.isEmpty()) {
            return null
        }
        PrimitiveIO.debug("ProjectScanner 并入框架类 {0}/{1} 个（共享框架模式）。", filtered.size, scanned.size)
        return filtered
    }

    private fun sameFile(a: URL, b: URL): Boolean {
        return try {
            java.io.File(a.toURI()).canonicalFile == java.io.File(b.toURI()).canonicalFile
        } catch (ex: Throwable) {
            a.toString() == b.toString()
        }
    }

    companion object {

        /**
         * 进程级「框架类 + 类级 @Inject」名单并集。
         * <p>
         * 只在共享框架模式下才会跨插件共享（其他模式下各插件的框架类本身就是
         * 独立的一份，本对象也随之隔离），而共享模式恰恰需要这份并集——
         * 模块 jar 全局只扫描一次，其注入名单必须能传播到每个插件的上下文。
         */
        private val scannedInjectClassesUnion = CopyOnWriteArraySet<String>()

        /**
         * 进程级并集的当前快照（供 ClassVisitorHandler 第一阶段预过滤）。
         * <p>
         * 预过滤必须用并集而不是各插件自己的 ScanState 快照：共享框架的模块补全在
         * 部分插件的首轮扫描之后才把新模块并入类路径，该次扫描的 add 只写进
         * 当时归因的（首个）上下文；已存在的其他插件快照不会 retro 更新，
         * 用快照预过滤会把迟到模块里带类级 @Inject 的类永久错丢。
         * 名单语义本身是「扫描范围内的 jar 里哪些框架类带类级 @Inject」——
         * 模块 jar 在进程内全局共享，这份名单天然是进程级事实。
         */
        @JvmStatic
        fun injectClassesUnionSnapshot(): Set<String>? {
            // 保持「未知即不过滤」语义：并集为空（还没有任何 jar 的名单被记录）时返回 null，
            // ClassVisitorHandler 第一阶段据此跳过预过滤，与旧版侧文件缺失的行为一致。
            if (scannedInjectClassesUnion.isEmpty()) {
                return null
            }
            return java.util.Collections.unmodifiableSet(java.util.HashSet(scannedInjectClassesUnion))
        }
    }
}

/**
 * 按框架包名前缀筛选类图。
 */
internal fun filterFrameworkClasses(
    scanned: Map<String, ReflexClass>,
    frameworkPrefix: String,
): Map<String, ReflexClass> {
    val prefix = "$frameworkPrefix."
    val matchCount = scanned.keys.count { it.startsWith(prefix) }
    if (matchCount == scanned.size) {
        return scanned
    }
    return object : AbstractMap<String, ReflexClass>() {

        override val size: Int
            get() = matchCount

        override fun containsKey(key: String): Boolean {
            return key.startsWith(prefix) && scanned.containsKey(key)
        }

        override fun get(key: String): ReflexClass? {
            if (!key.startsWith(prefix)) {
                return null
            }
            return scanned[key]
        }

        override val entries: Set<Map.Entry<String, ReflexClass>>
            get() = object : AbstractSet<Map.Entry<String, ReflexClass>>() {

                override val size: Int
                    get() = matchCount

                override fun iterator(): Iterator<Map.Entry<String, ReflexClass>> {
                    return scanned.entries.asSequence()
                        .filter { it.key.startsWith(prefix) }
                        .iterator()
                }
            }
    }
}

/**
 * 当前插件上下文的扫描状态（内部入口）。
 */
internal fun scanState(): ProjectScanState {
    val ctx = TabooLibContext.current()
    return ctx.extensions.computeIfAbsent("taboolib.scan") { ProjectScanState(ctx) } as ProjectScanState
}
