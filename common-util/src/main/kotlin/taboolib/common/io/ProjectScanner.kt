package taboolib.common.io

import org.tabooproject.reflex.LazyClass
import org.tabooproject.reflex.Reflex
import org.tabooproject.reflex.ReflexClass
import org.tabooproject.reflex.ReflexClassMap
import taboolib.common.BinaryCache
import taboolib.common.ClassAppender
import taboolib.common.Inject
import taboolib.common.TabooLibContext
import taboolib.common.classloader.IsolatedClassLoader
import taboolib.common.util.CompositeClassMap
import java.io.File
import java.net.JarURLConnection
import java.net.URISyntaxException
import java.net.URL
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.jar.JarFile

/**
 * 当前插件的所有类（在本体中）。
 * <p>
 * 共享框架模式下按当前插件上下文路由（见 ProjectScanState），
 * 签名与类型保持原样以维持二进制兼容。
 */
val runningClassMapInJar: Map<String, ReflexClass>
    get() = scanState().runningClassMapInJar

/**
 * 当前插件的所有类
 */
val runningClassMap: Map<String, ReflexClass>
    get() {
        // 如果没有额外加载的类，直接返回 Jar 中的类（保持懒加载）
        if (extraLoadedClasses.isEmpty()) {
            return runningClassMapInJar
        }
        // 有额外的类时，创建组合视图
        return CompositeClassMap(listOf(runningClassMapInJar, extraLoadedClasses))
    }

/**
 * 当前插件的所有类（排除第三方库）
 */
val runningClassMapWithoutLibrary: Map<String, ReflexClass>
    get() = runningClassMap.filterKeys { !it.contains(".library.") && !it.contains(".libs.") && it.startsWith(groupId) }

/**
 * 当前插件的所有类的集合
 */
val runningClasses: List<ReflexClass>
    get() = LinkedList(runningClassMap.values)

/**
 * 当前插件的所有类的集合（排除 TabooLib 第三方库）
 */
val runningClassesWithoutLibrary: List<ReflexClass>
    get() = LinkedList(runningClassMapWithoutLibrary.values)

/**
 * 当前插件的所有类（排除匿名类、内部类）
 */
val runningExactClassMap: Map<String, ReflexClass>
    get() = runningClassMap.filter { !it.key.contains('$') && it.key.substringAfterLast('$').toIntOrNull() == null }

/**
 * 当前插件的所有类的集合（排除匿名类、内部类）
 */
val runningExactClasses: List<ReflexClass>
    get() = LinkedList(runningExactClassMap.values)

/**
 * 当前插件的所有资源文件（在本体中）。
 * <p>
 * 共享框架模式下按当前插件上下文路由（见 ProjectScanState），
 * 签名与类型保持原样以维持二进制兼容。
 */
val runningResourcesInJar: Map<String, ByteArray>
    get() = scanState().runningResourcesInJar

/**
 * 当前插件的所有资源文件
 */
val runningResources: Map<String, ByteArray>
    get() = ResourceMap.combine(listOf(runningResourcesInJar, extraLoadedResources) + extraLoadedResourceViews)

/**
 * 由 ClassAppender 加载的文件。
 * <p>
 * 保持进程级全局共享：共享框架模式下模块 jar 是同一批文件，
 * 模块类是同一个 Class，扫描结果必须共享，否则后续插件的 CONST
 * 扫不到模块里的 @Awake 服务类（见 .tmp/p2-design.md D3）。
 */
val extraLoadedFiles = CopyOnWriteArrayList<File>()

/**
 * 由 ClassAppender 加载的类（全局共享，原因见 extraLoadedFiles）
 */
var extraLoadedClasses = ConcurrentHashMap<String, ReflexClass>()

/**
 * 由 ClassAppender 加载的资源文件（全局共享，原因见 extraLoadedFiles）
 */
var extraLoadedResources = ConcurrentHashMap<String, ByteArray>()

/**
 * 由 ClassAppender 加载的资源文件视图（全局共享，原因见 extraLoadedFiles）
 */
internal val extraLoadedResourceViews = CopyOnWriteArrayList<Map<String, ByteArray>>()

/**
 * TabooLib 自身类里带类级 `@Inject` 注解的类名集合（来自扫描缓存的侧文件 `.inject`）。
 * <p>
 * ClassVisitorHandler 第一阶段过滤用：TabooLib 自己的类只有在带类级 @Inject 时才会被保留，
 * 用它提前筛掉注定会被丢弃的类，避免为它们反序列化/构建类结构。
 * null 表示未知（没有侧文件），此时不做预过滤，保持原行为。
 * <p>
 * 共享框架模式下按当前插件上下文路由（见 ProjectScanState），
 * getter/setter 签名保持原样以维持二进制兼容。
 */
var taboolibInjectClasses: Set<String>?
    get() = scanState().taboolibInjectClasses
    set(value) {
        scanState().taboolibInjectClasses = value
    }

/**
 * 计算某份类图里「TabooLib 自身类 + 带类级 @Inject」的类名集合。
 */
private fun computeTaboolibInjectClasses(classes: Map<String, ReflexClass>): Set<String> {
    val result = HashSet<String>()
    for ((name, cls) in classes) {
        if ((name.startsWith(taboolibPath) || name.startsWith(taboolibId)) && cls.structure.isAnnotationPresent(Inject::class.java)) {
            result.add(name)
        }
    }
    return result
}

/**
 * 自托管插件的入口与运行期模块必须在同一个隔离加载器中解析。
 * 共享框架的消费者拥有独立的插件加载器，不能借用提供者的隔离加载器。
 */
private fun projectClassLoader(): ClassLoader {
    val moduleLoader = ClassAppender.getClassLoader()
    val pluginLoader = TabooLibContext.current().pluginClassLoader ?: return moduleLoader
    return if (moduleLoader is IsolatedClassLoader && moduleLoader.parent === pluginLoader) {
        moduleLoader
    } else {
        pluginLoader
    }
}

/** 获取 URL 下的所有类，显式指定加载器时沿用调用方的选择。 */
fun URL.getClasses(classLoader: ClassLoader = projectClassLoader()): Map<String, ReflexClass> {
    val classes = ConcurrentHashMap<String, ReflexClass>()
    val srcFile = try {
        File(toURI())
    } catch (ex: IllegalArgumentException) {
        File((openConnection() as JarURLConnection).jarFileURL.toURI())
    } catch (ex: URISyntaxException) {
        File(path)
    }
    // 是文件
    if (srcFile.isFile) {
        val srcVersion = if (srcFile.absoluteFile == BinaryCache.primarySrcFile.absoluteFile) BinaryCache.primarySrcDigest else srcFile.digest()
        val cacheName = srcFile.nameWithoutExtension
        // 从二进制缓存中读取（文件按需切片读取，不常驻整份字节）
        val classMap = BinaryCache.readFile(cacheName, srcVersion) { file ->
            // 读取 taboolib @Inject 名单侧文件（缺失则保持 null，不做预过滤）
            val inject = BinaryCache.read(cacheName + ".inject", srcVersion) { bytes ->
                bytes.toString(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }.toSet()
            }
            if (inject != null) {
                scanState().addTaboolibInjectClasses(inject)
            }
            ReflexClassMap.deserializeFromFile(file) { name -> Class.forName(name, false, classLoader) }
            // 注意：不再立即添加到 reflexClassCacheMap，延迟到访问时添加
        }
        if (classMap != null) return classMap
        // 从文件中解析
        JarFile(srcFile).use { jar ->
            jar.stream()
                .parallel()
                .filter { it.name.endsWith(".class") }
                .forEach {
                    val className = it.name.replace('/', '.').substringBeforeLast('.')
                    val lc = LazyClass.of(className) { Class.forName(className, false, classLoader) }
                    classes[className] = ReflexClass.of(lc, jar.getInputStream(it))
                }
        }
        // 保存
        BinaryCache.save(cacheName, srcVersion) { ReflexClassMap.serializeToBytes(classes) }
        // 保存 taboolib @Inject 名单侧文件（供下次启动第一阶段预过滤）
        val injectNames = computeTaboolibInjectClasses(classes)
        scanState().addTaboolibInjectClasses(injectNames)
        BinaryCache.save(cacheName + ".inject", srcVersion) { injectNames.joinToString("\n").toByteArray(Charsets.UTF_8) }
        // 缓存已写好：之后按需从缓存文件切片反序列化，避免整份（数千个类的）结构常驻堆内存
        // 同时清一下扫描过程留下的反射缓存键（WeakCache 的 key 是强引用，不清理会残留数千条）
        Reflex.clearCaches()
        return BinaryCache.readFile(cacheName, srcVersion) { file ->
            ReflexClassMap.deserializeFromFile(file) { name -> Class.forName(name, false, classLoader) }
        } ?: classes
    }
    // 是目录
    else {
        srcFile.walk().filter { it.extension == "class" }.forEach {
            val className = it.path.substringAfter(srcFile.path).drop(1).replace('/', '.').replace('\\', '.').substringBeforeLast(".class")
            val lc = LazyClass.of(className) { Class.forName(className, false, classLoader) }
            classes[className] = it.inputStream().use { input -> ReflexClass.of(lc, input) }
        }
        scanState().addTaboolibInjectClasses(computeTaboolibInjectClasses(classes))
    }
    return classes
}

/**
 * 获取 URL 下的所有文件
 */
fun URL.getResources(): MutableMap<String, ByteArray> {
    val resources = ConcurrentHashMap<String, ByteArray>()
    val srcFile = try {
        File(toURI())
    } catch (ex: IllegalArgumentException) {
        File((openConnection() as JarURLConnection).jarFileURL.toURI())
    } catch (ex: URISyntaxException) {
        File(path)
    }
    if (srcFile.isFile) {
        JarFile(srcFile).use { jar ->
            jar.stream().parallel().filter { !it.name.endsWith(".class") && !it.isDirectory }.forEach {
                resources[it.name] = jar.getInputStream(it).readBytes()
            }
        }
    } else {
        srcFile.walk().filter { !it.isDirectory }.forEach {
            val relativePath = it.relativeTo(srcFile).path.replace('\\', '/')
            resources[relativePath] = it.readBytes()
        }
    }
    return resources
}

/**
 * 获取 URL 下的所有文件，资源内容在首次访问时读取
 *
 * @return 按需读取内容的资源视图
 */
internal fun URL.getResourceView(): Map<String, ByteArray> {
    val srcFile = try {
        File(toURI())
    } catch (ex: IllegalArgumentException) {
        File((openConnection() as JarURLConnection).jarFileURL.toURI())
    } catch (ex: URISyntaxException) {
        File(path)
    }
    return ResourceMap.of {
        val providers = LinkedHashMap<String, () -> ByteArray>()
        if (srcFile.isFile) {
            JarFile(srcFile).use { jar ->
                jar.stream().filter { !it.name.endsWith(".class") && !it.isDirectory }.forEach {
                    val name = it.name
                    providers[name] = {
                        JarFile(srcFile).use { currentJar -> currentJar.getInputStream(currentJar.getJarEntry(name)).readBytes() }
                    }
                }
            }
        } else {
            srcFile.walk().filter { !it.isDirectory }.forEach {
                val file = it
                val relativePath = file.relativeTo(srcFile).path.replace('\\', '/')
                providers[relativePath] = { file.readBytes() }
            }
        }
        providers
    }
}

/** ClassAppender 回调的全局注册守卫（模块初始化入口可能被反射调用多次） */
private val callbackRegistered = AtomicBoolean(false)

/**
 * 运行期类路径扫描代数：每当 ClassAppender 把新的内部库文件并入扫描范围时递增。
 * 各插件的注入扫描缓存（ClassVisitorHandler.VisitorState.classes）记录扫描时的代数，
 * 之后访问时若代数已变则重建——迟到的模块/依赖类才能进入已扫描插件的候选集。
 * 进程级共享：模块 jar 与 extraLoadedClasses 本身就是全局的（见 extraLoadedFiles 注释）。
 */
val scanGeneration = java.util.concurrent.atomic.AtomicInteger(0)

/**
 * 初始化函数（由 extra.properties 声明、PrimitiveLoader 反射调用）
 */
private fun init() {
    // 回调注册是进程级全局行为：共享框架模式下注册一次即可，重复注册会让
    // 每次 addPath 触发多遍扫描
    if (!callbackRegistered.compareAndSet(false, true)) {
        return
    }
    ClassAppender.registerCallback { loader, file, isExternal ->
        // 只有内部库会被收录
        if (!isExternal) {
            // 共享框架模式下模块 jar 全局唯一，重复 addPath 同一文件时按路径去重
            if (extraLoadedFiles.none { it.absolutePath == file.absolutePath }) {
                extraLoadedFiles += file
                extraLoadedClasses += file.toURI().toURL().getClasses(loader)
                extraLoadedResourceViews += file.toURI().toURL().getResourceView()
                // 扫描代数递增：共享框架的模块补全等场景会在部分插件的首轮注入扫描
                // 之后才把新类加进类路径。各插件的注入扫描缓存按代数比对失效重建，
                // 否则迟到模块里的 @Inject/@Awake 类对已扫描过的插件永远不可见。
                val gen = scanGeneration.incrementAndGet()
                taboolib.common.PrimitiveIO.debug("扫描代数递增到 {0}（并入 {1}）。", gen, file.name)
            }
        }
    }
}
