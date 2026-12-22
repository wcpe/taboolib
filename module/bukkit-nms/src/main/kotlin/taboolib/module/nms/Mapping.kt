package taboolib.module.nms

import com.google.gson.JsonParser
import net.minecraft.server.v1_16_R3.it
import taboolib.common.PrimitiveIO
import taboolib.common.env.RuntimeEnv
import taboolib.common.io.newFile
import taboolib.common.io.runningResources
import taboolib.common.platform.function.warning
import taboolib.common.util.t
import taboolib.common.util.unsafeLazy
import taboolib.platform.bukkit.Exchanges
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.*

/**
 * TabooLib
 * taboolib.module.nms.Mapping
 *
 * @author sky
 * @since 2021/6/17 10:59 下午
 */
class Mapping(
    // <Spigot.SimpleName, Spigot.FullName>
    val classMapSpigotS2F: MutableMap<String, String> = HashMap(),
    // 内存换性能
    // <Spigot.FullName, Mojang.FullName>
    val classMapSpigotToMojang: MutableMap<String, String> = HashMap(),
    // <Mojang.SimpleName, Mojang.Fullname>
    val classMapMojangS2F: MutableMap<String, String> = HashMap(),
    // <Mojang.FullName, Spigot.FullName>
    val classMapMojangToSpigot: MutableMap<String, String> = HashMap(),
    // 字段
    val fields: MutableList<Field> = LinkedList(),
    // 函数 1.18+
    val methods: MutableList<Method> = LinkedList(),
) {

    /**
     * 将数据写入 Exchanges 空间。
     * 类名映射写出后即可被其他插件复用；成员表由 MemberInflater 在首次真正用到时
     * 解析并以列式存储写入 Exchanges（见 [MemberColumns]），这里不触碰 fields/methods。
     */
    fun exchange(id: String): Mapping {
        Exchanges["$id#classMapSpigotS2F"] = classMapSpigotS2F
        Exchanges["$id#classMapSpigotToMojang"] = classMapSpigotToMojang
        Exchanges["$id#classMapMojangS2F"] = classMapMojangS2F
        Exchanges["$id#classMapMojangToSpigot"] = classMapMojangToSpigot
        Exchanges[id] = true
        return this
    }

    /**
     * 按所属类名（path）取该类的字段映射：只物化该类的成员，不触碰其他类的十几万条目。
     */
    @Suppress("UNCHECKED_CAST")
    fun fieldsByPath(path: String): List<Field> {
        val list = fields
        return if (list is LazyMemberList<*>) (list as LazyMemberList<Field>).byPath(path) else list.filter { it.path == path }
    }

    /**
     * 按所属类名（path）取该类的方法映射：只物化该类的成员。
     */
    @Suppress("UNCHECKED_CAST")
    fun methodsByPath(path: String): List<Method> {
        val list = methods
        return if (list is LazyMemberList<*>) (list as LazyMemberList<Method>).byPath(path) else list.filter { it.path == path }
    }

    /**
     * 在一组候选类名（类层次）中按谓词查找字段映射。
     */
    fun findFieldInPaths(paths: Collection<String>, predicate: (Field) -> Boolean): Field? {
        for (path in paths) {
            fieldsByPath(path).firstOrNull(predicate)?.let { return it }
        }
        return null
    }

    /**
     * 在一组候选类名（类层次）中按谓词查找方法映射。
     */
    fun findMethodInPaths(paths: Collection<String>, predicate: (Method) -> Boolean): Method? {
        for (path in paths) {
            methodsByPath(path).firstOrNull(predicate)?.let { return it }
        }
        return null
    }

    /**
     * 根据 Spigot 全限定类名重建唯一的短类名索引
     * 不同包下存在同名类时不写入索引，避免历史 NMS 路径被错误映射。
     */
    internal fun rebuildSpigotSimpleNames() {
        val ambiguousSpigotNames = HashSet<String>()
        classMapSpigotS2F.clear()
        for (spigotName in classMapSpigotToMojang.keys) {
            if (!spigotName.startsWith("net.minecraft.")) continue
            val simpleName = spigotName.substringAfterLast('.', "")
            val previousName = classMapSpigotS2F[simpleName]
            if (previousName != null && previousName != spigotName) {
                // simple-name 仅用于唯一类回退，冲突项必须保留原路径匹配。
                classMapSpigotS2F.remove(simpleName)
                ambiguousSpigotNames += simpleName
            } else if (simpleName !in ambiguousSpigotNames) {
                classMapSpigotS2F[simpleName] = spigotName
            }
        }
    }

    /**
     * 字段映射
     */
    data class Field(val path: String, val mojangName: String, val translateName: String) {

        // 派生值按需计算：十几万条目各自驻留一份重复字符串是纯粹的堆浪费
        val className get() = path.substringAfterLast('.', "")
    }

    /**
     * 方法映射，1.18+
     */
    data class Method(val path: String, val mojangName: String, val translateName: String, val descriptor: String) {

        // 派生值按需计算：十几万条目各自驻留一份重复字符串是纯粹的堆浪费
        val className get() = path.substringAfterLast('.', "")
    }

    // region spigot/paper/exchange 读取逻辑
    companion object {

        const val OSS_URL = "https://skymc.oss-cn-shanghai.aliyuncs.com/taboolib/resources/"

        val mappingJson: ByteArray? by unsafeLazy {
            var mappingJson = runningResources["mapping.json"]
            if (mappingJson == null) {
                // 从文件系统中获取
                val localCache = File("cache/mapping.json")
                if (localCache.exists()) {
                    mappingJson = localCache.readBytes()
                } else {
                    warning(
                        """
                        未能找到资源文件 "mapping.json"，请重启服务器并检查插件是否正常工作。
                        Resource file "mapping.json" not found, please restart the server and check if the plugin is working properly.
                    """.t()
                    )
                    warning(
                        """
                        已检索到的资源文件: ${runningResources.keys}
                        Available resource files: ${runningResources.keys}
                    """.t()
                    )
                    return@unsafeLazy null
                }
            }
            // 写入文件
            newFile("cache/mapping.json").writeBytes(mappingJson)
            mappingJson
        }

        /**
         * 读取 Spigot 格式的映射文件（一次性 InputStream 兼容入口，保持急切解析语义）。
         * 框架内部走 [spigotLazy]——成员表懒加载，类名映射立即解析。
         */
        fun spigot(inputStreamCombined: InputStream, inputStreamFields: InputStream): Mapping {
            // region
            val time = System.currentTimeMillis()
            val mapping = Mapping()
            inputStreamCombined.use { parseSpigotClasses(it, mapping) }
            val dedup = HashMap<String, String>()
            val (fieldColumns, methodColumns) = inputStreamFields.use { parseSpigotMembers(it, dedup) }
            for (i in 0 until fieldColumns.size) {
                mapping.fields += Field(fieldColumns[0][i], fieldColumns[1][i], fieldColumns[2][i])
            }
            for (i in 0 until methodColumns.size) {
                mapping.methods += Method(methodColumns[0][i], methodColumns[1][i], methodColumns[2][i], methodColumns[3][i])
            }
            PrimitiveIO.debug("Spigot 映射表已加载，用时 {0} 毫秒。", System.currentTimeMillis() - time)
            PrimitiveIO.debug("Classes: ${mapping.classMapSpigotS2F.size}, Fields: ${mapping.fields.size}, Methods: ${mapping.methods.size}")
            return mapping
            // endregion
        }

        /**
         * 懒加载版 Spigot 映射读取：类名映射立即解析（量小、启动期类加载翻译必需），
         * 成员表（十万级对象）推迟到首次真实成员查找时才解析。
         */
        internal fun spigotLazy(combinedOpener: () -> InputStream, fieldsOpener: () -> InputStream): Mapping {
            val time = System.currentTimeMillis()
            val lazy = lazyMemberLists(
                Exchanges.MAPPING_SPIGOT,
                parse = {
                    val dedup = HashMap<String, String>()
                    fieldsOpener().use { parseSpigotMembers(it, dedup) }
                },
            )
            val mapping = Mapping(fields = lazy.first, methods = lazy.second)
            combinedOpener().use { parseSpigotClasses(it, mapping) }
            PrimitiveIO.debug("Spigot 类名映射已加载（成员表延迟至首次使用），用时 {0} 毫秒。", System.currentTimeMillis() - time)
            return mapping
        }

        private fun parseSpigotClasses(inputStream: InputStream, mapping: Mapping) {
            inputStream.bufferedReader().forEachLine { line ->
                if (line.startsWith('#')) {
                    return@forEachLine
                }
                if (line.contains(' ')) {
                    val name = line.substringAfterLast(' ')
                    mapping.classMapSpigotS2F[name.substringAfterLast('/', "")] = name.replace('/', '.')
                }
            }
        }

        /**
         * 解析 Spigot 成员表为列式字符串数组（字符串经 dedup 去重，数组即可跨插件安全共享）。
         */
        private fun parseSpigotMembers(inputStream: InputStream, dedup: HashMap<String, String>): Pair<MemberColumns, MemberColumns> {
            fun String.shared(): String = dedup.getOrPut(this) { this }
            val fieldPath = ArrayList<String>()
            val fieldObf = ArrayList<String>()
            val fieldDeobf = ArrayList<String>()
            val methodPath = ArrayList<String>()
            val methodObf = ArrayList<String>()
            val methodDeobf = ArrayList<String>()
            val methodDesc = ArrayList<String>()
            inputStream.bufferedReader().forEachLine { line ->
                if (line.startsWith('#')) {
                    return@forEachLine
                }
                val args = line.split(' ')
                if (args.size >= 3) {
                    // 1.18 开始支持方法映射
                    if (args[2].startsWith('(')) {
                        val name = args.last()
                        val parameter = args[args.size - 2]
                        methodPath += args[0].replace('/', '.').shared()
                        methodObf += args[1]
                        methodDeobf += name
                        methodDesc += parameter.shared()
                    } else {
                        fieldPath += args[0].replace('/', '.').shared()
                        fieldObf += args[1]
                        fieldDeobf += args[2]
                    }
                }
            }
            return MemberColumns.of(arrayOf(fieldPath.toTypedArray(), fieldObf.toTypedArray(), fieldDeobf.toTypedArray())) to
                    MemberColumns.of(arrayOf(methodPath.toTypedArray(), methodObf.toTypedArray(), methodDeobf.toTypedArray(), methodDesc.toTypedArray()))
        }

        /**
         * 读取 Paper 格式 (reobf.tiny) 的映射文件。
         * 类名映射立即解析（量小、MeteorReflection 类加载翻译必需），
         * 成员表（十万级对象）懒加载——只在真实发生 NMS 成员查找时解析。
         */
        fun paper(): Mapping {
            // region
            val time = System.currentTimeMillis()
            val opener = resolvePaperOpener()
            val lazy = lazyMemberLists(
                Exchanges.MAPPING_PAPER,
                parse = {
                    val dedup = HashMap<String, String>()
                    opener().use { parsePaperMembers(it, dedup) }
                },
            )
            val mapping = Mapping(fields = lazy.first, methods = lazy.second)
            // 第一遍：只提取类名映射，成员行全部跳过（纯 CPU 扫描，不驻留对象）
            opener().use { parsePaperClasses(it, mapping) }
            mapping.rebuildSpigotSimpleNames()
            PrimitiveIO.debug("Paper 类名映射已加载（成员表延迟至首次使用），用时 {0} 毫秒。", System.currentTimeMillis() - time)
            PrimitiveIO.debug("Classes: {0}", mapping.classMapSpigotToMojang.size)
            return mapping
            // endregion
        }

        /**
         * 解析 reobf.tiny 的可重开数据源：Paper 服务端内嵌资源可直接重复打开，
         * Spigot 服务端则下载到 assets 后按文件重开。
         */
        private fun resolvePaperOpener(): () -> InputStream {
            // 优先使用服务端内嵌资源（Paper）
            val probe = obcClass("CraftServer").classLoader.getResourceAsStream("META-INF/mappings/reobf.tiny")
            if (probe != null) {
                probe.close()
                return {
                    obcClass("CraftServer").classLoader.getResourceAsStream("META-INF/mappings/reobf.tiny")
                        ?: error("reobf.tiny 资源在二次打开时消失，服务端环境异常。")
                }
            }
            // Spigot 服务端：读取 mapping.json，远程下载对应版本的 reobf.tiny
            var reobfFile = ""
            var reobfHash = ""
            val version = if (MinecraftVersion.isUniversal) MinecraftVersion.runningVersion else "1.17"
            JsonParser().parse(mappingJson!!.decodeToString()).asJsonArray.forEach {
                val obj = it.asJsonObject
                if (version == obj["version"].asString) {
                    val reobf = obj["reobf"].asJsonObject
                    reobfFile = reobf["file"].asString
                    reobfHash = reobf["hash"].asString
                    RuntimeEnv.ENV_ASSETS.loadAssets(reobfHash.substring(0, 2) + File.separator + reobfFile, reobfHash, "${OSS_URL}$reobfFile", false)
                }
            }
            val path = "assets/${reobfHash.substring(0, 2)}/$reobfFile"
            return { FileInputStream(path) }
        }

        private fun parsePaperClasses(inputStream: InputStream, mapping: Mapping) {
            var i = 0
            inputStream.bufferedReader().forEachLine { line ->
                if (i++ == 0) return@forEachLine
                val args = line.split('	')
                if (args[0] == "c") {
                    val mojangName = args[1].replace('/', '.')
                    val spigotName = args[2].replace('/', '.')
                    mapping.classMapSpigotToMojang[spigotName] = mojangName
                    mapping.classMapMojangToSpigot[mojangName] = spigotName
                    mapping.classMapMojangS2F[mojangName.substringAfterLast('.', "")] = mojangName
                }
            }
        }

        /**
         * 解析 Paper 成员表为列式字符串数组。成员行归属类上下文，
         * 因此类行仍需顺次跟踪（仅取包名，不写类名映射）。
         */
        private fun parsePaperMembers(inputStream: InputStream, dedup: HashMap<String, String>): Pair<MemberColumns, MemberColumns> {
            fun String.shared(): String = dedup.getOrPut(this) { this }
            val fieldPath = ArrayList<String>()
            val fieldObf = ArrayList<String>()
            val fieldDeobf = ArrayList<String>()
            val methodPath = ArrayList<String>()
            val methodObf = ArrayList<String>()
            val methodDeobf = ArrayList<String>()
            val methodDesc = ArrayList<String>()
            var i = 0
            var mojangName = ""
            inputStream.bufferedReader().forEachLine { line ->
                if (i++ == 0) return@forEachLine
                val args = line.split('	')
                if (args[0] == "c") {
                    mojangName = args[1].replace('/', '.')
                }
                // 方法
                // Paper 在运行时会将方法转换为 Mojang Deobf 名，但 Spigot 不会（Spigot 环境时，方法名为 Mojang Obf 名）
                else if (args[1] == "m" && !args[3].startsWith("lambda\$")) {
                    methodPath += mojangName
                    methodObf += args[4] // Mojang obf
                    methodDeobf += args[3] // Mojang DeObf
                    methodDesc += args[2].shared()  // descriptor
                }
                // 字段
                else if (args[1] == "f") {
                    fieldPath += mojangName
                    fieldObf += args[4] // Mojang obf
                    fieldDeobf += args[3]  // Mojang DeObf
                }
            }
            return MemberColumns.of(arrayOf(fieldPath.toTypedArray(), fieldObf.toTypedArray(), fieldDeobf.toTypedArray())) to
                    MemberColumns.of(arrayOf(methodPath.toTypedArray(), methodObf.toTypedArray(), methodDeobf.toTypedArray(), methodDesc.toTypedArray()))
        }

        /**
         * 装配懒加载成员表：首次访问时经 MemberInflater 统一膨胀——优先读 Exchanges 共享列，
         * 没有则自行解析并把列写回 Exchanges 供后续插件复用。
         */
        private fun lazyMemberLists(exchangeId: String, parse: () -> Pair<MemberColumns, MemberColumns>): Pair<MutableList<Field>, MutableList<Method>> {
            val inflater = MemberInflater(exchangeId, parse)
            return LazyMemberList<Field>(inflater, 0) { columns, index -> Field(columns[0][index], columns[1][index], columns[2][index]) } to
                    LazyMemberList<Method>(inflater, 1) { columns, index -> Method(columns[0][index], columns[1][index], columns[2][index], columns[3][index]) }
        }

        /**
         * 从 Exchanges 空间中读取数据。
         * 成员表恢复为懒加载列表：数组在 Exchanges 中就绪则膨胀时直接包装，
         * 否则膨胀时退回自行解析（与首个插件同一条路径）。
         */
        fun exchange(id: String): Mapping {
            val mapping = Mapping(
                Exchanges["$id#classMapSpigotS2F"],
                Exchanges["$id#classMapSpigotToMojang"],
                Exchanges.getOrPut("$id#classMapMojangS2F") { Exchanges.get<Map<String, String>>("$id#classMapSpigotToMojang").values.associateBy { it.substringAfterLast('.', "") }.toMutableMap() },
                Exchanges["$id#classMapMojangToSpigot"],
            )
            // 旧版 TabooLib 可能已交换完整 Paper 映射，但没有生成 Spigot 短类名索引。
            if (mapping.classMapSpigotS2F.isEmpty() && mapping.classMapSpigotToMojang.isNotEmpty()) {
                mapping.rebuildSpigotSimpleNames()
            }
            val lazy = lazyMemberLists(
                id,
                parse = {
                    // 膨胀时 Exchanges 无线数组才走到这里：按格式自行解析
                    if (id == Exchanges.MAPPING_PAPER) {
                        val dedup = HashMap<String, String>()
                        resolvePaperOpener()().use { parsePaperMembers(it, dedup) }
                    } else {
                        val current = SpigotMapping.current
                        if (current == null) {
                            MemberColumns.EMPTY to MemberColumns.EMPTY
                        } else {
                            val dedup = HashMap<String, String>()
                            FileInputStream("assets/${current.fields.substring(0, 2)}/${current.fields}").use { parseSpigotMembers(it, dedup) }
                        }
                    }
                },
            )
            return Mapping(
                mapping.classMapSpigotS2F,
                mapping.classMapSpigotToMojang,
                mapping.classMapMojangS2F,
                mapping.classMapMojangToSpigot,
                lazy.first,
                lazy.second,
            )
        }
    }
    // endregion
}

/**
 * 成员表的列式存储：只保存字符串引用，不为十万级条目各建一个对象。
 * 字段表列为 [path, mojangName, translateName]，方法表多一列 descriptor。
 * 一旦解析完成即写入 Exchanges 供后续插件共享，同一进程内只保留一份。
 */
internal class MemberColumns private constructor(
    private val columns: Array<Array<String>>,
    // 按字典序排列的类名，行已按类名分组排序（starts[i] until starts[i + 1] 为第 i 个类的行区间）
    private val paths: Array<String>,
    private val starts: IntArray,
) {

    val size: Int = if (columns.isEmpty()) 0 else columns[0].size

    operator fun get(column: Int): Array<String> = columns[column]

    /**
     * 按所属类名（path）二分查找行号区间，找不到返回 null。
     */
    fun rangeOf(path: String): IntRange? {
        var low = 0
        var high = paths.size - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val cmp = paths[mid].compareTo(path)
            if (cmp < 0) {
                low = mid + 1
            } else if (cmp > 0) {
                high = mid - 1
            } else {
                return starts[mid] until starts[mid + 1]
            }
        }
        return null
    }

    companion object {

        // 空表（非混淆服务端等场景）：无任何成员
        val EMPTY = MemberColumns(emptyArray(), emptyArray(), IntArray(1))

        /**
         * 由列式数组构建：按 path 排序分组后重排各列，并记录每个类的起始行号。
         * 排序后同一类的成员连续，按类查找只需二分 + 区间遍历。
         */
        fun of(columns: Array<Array<String>>): MemberColumns {
            val size = if (columns.isEmpty()) 0 else columns[0].size
            if (size == 0) {
                return EMPTY
            }
            val pathColumn = columns[0]
            // 临时分组表，构建完成后即丢弃
            val grouped = HashMap<String, MutableList<Int>>(size / 8 + 16)
            for (i in pathColumn.indices) {
                grouped.getOrPut(pathColumn[i]) { ArrayList() }.add(i)
            }
            val sortedPaths = grouped.keys.sorted().toTypedArray()
            val order = IntArray(size)
            val starts = IntArray(sortedPaths.size + 1)
            var position = 0
            for (i in sortedPaths.indices) {
                starts[i] = position
                for (row in grouped[sortedPaths[i]]!!) {
                    order[position++] = row
                }
            }
            starts[sortedPaths.size] = position
            val sorted = Array(columns.size) { c ->
                val source = columns[c]
                Array(size) { i -> source[order[i]] }
            }
            return MemberColumns(sorted, sortedPaths, starts)
        }
    }
}

/**
 * 成员表统一膨胀器：fields 与 methods 共享一次解析，无论先访问哪边都只膨胀一次。
 * 解析结果为列式存储（[MemberColumns]），写入 Exchanges 供后续插件复用。
 */
internal class MemberInflater(
    private val exchangeId: String,
    private val parse: () -> Pair<MemberColumns, MemberColumns>,
) {

    @Volatile
    private var store: Pair<MemberColumns, MemberColumns>? = null

    fun obtain(side: Int): MemberColumns {
        store?.let { return if (side == 0) it.first else it.second }
        synchronized(this) {
            store?.let { return if (side == 0) it.first else it.second }
            val value = load()
            store = value
            return if (side == 0) value.first else value.second
        }
    }

    private fun load(): Pair<MemberColumns, MemberColumns> {
        // 其他插件已解析过：直接复用其列式存储，不再各自解析 10 万行
        val sharedFields: Any? = Exchanges["$exchangeId#fieldColumns"]
        val sharedMethods: Any? = Exchanges["$exchangeId#methodColumns"]
        if (sharedFields is MemberColumns && sharedMethods is MemberColumns) {
            return sharedFields to sharedMethods
        }
        val time = System.currentTimeMillis()
        val parsed = parse()
        Exchanges["$exchangeId#fieldColumns"] = parsed.first
        Exchanges["$exchangeId#methodColumns"] = parsed.second
        PrimitiveIO.debug("成员映射表已解析，字段 {0} 条、方法 {1} 条，用时 {2} 毫秒。", parsed.first.size, parsed.second.size, System.currentTimeMillis() - time)
        return parsed
    }
}

/**
 * 按「所属类名(path)」索引、按需物化的懒加载成员表。
 *
 * 底层只持有列式字符串数组，不再为全部条目各建 Field/Method 对象；
 * 只有真正被查到（[byPath] 或按下标访问）的行才会物化并缓存。
 */
internal class LazyMemberList<T>(
    private val inflater: MemberInflater,
    private val side: Int,
    private val factory: (MemberColumns, Int) -> T,
) : java.util.AbstractList<T>(), MutableList<T>, RandomAccess {

    @Volatile
    private var columns: MemberColumns? = null
    private val materialized = HashMap<Int, T>(16)

    private fun columns(): MemberColumns {
        columns?.let { return it }
        val value = inflater.obtain(side)
        columns = value
        return value
    }

    override val size: Int
        get() = columns().size

    override fun get(index: Int): T {
        val cols = columns()
        synchronized(materialized) {
            materialized[index]?.let { return it }
        }
        val value = factory(cols, index)
        synchronized(materialized) {
            return materialized.getOrPut(index) { value }
        }
    }

    /**
     * 该类的全部成员（只物化该类）
     */
    fun byPath(path: String): List<T> {
        val range = columns().rangeOf(path) ?: return emptyList()
        return range.map { get(it) }
    }
}

class SpigotMapping(val combined: String, val fields: String) {

    companion object {

        /**
         * 当前运行环境所对应的 Spigot Mapping 文件
         */
        val current: SpigotMapping? by unsafeLazy {
            // 获取当前运行版本
            val version = if (MinecraftVersion.isUniversal) MinecraftVersion.runningVersion else "1.17"
            // 解析文件
            JsonParser().parse(Mapping.mappingJson!!.decodeToString()).asJsonArray.forEach {
                val obj = it.asJsonObject
                if (version == obj["version"].asString) {
                    // 解析 Json
                    val combined = obj["combined"].asJsonObject
                    val combinedHash = combined["hash"].asString
                    val fields = obj["fields"].asJsonObject
                    val fieldsHash = fields["hash"].asString
                    // 下载资源文件
                    RuntimeEnv.ENV_ASSETS.loadAssets("", combinedHash, "${Mapping.OSS_URL}${combined["file"].asString}", true)
                    RuntimeEnv.ENV_ASSETS.loadAssets("", fieldsHash, "${Mapping.OSS_URL}${fields["file"].asString}", true)
                    return@unsafeLazy SpigotMapping(combinedHash, fieldsHash)
                }
            }
            null
        }
    }
}
