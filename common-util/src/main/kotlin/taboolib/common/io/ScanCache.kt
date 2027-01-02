package taboolib.common.io

import org.tabooproject.reflex.ClassAnalyser
import org.tabooproject.reflex.ReflexClass
import org.tabooproject.reflex.ReflexClassMap
import taboolib.common.BinaryCache
import taboolib.common.PrimitiveSettings
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.function.Function
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

private typealias IndexFactory = Function<ClassAnalyser.ClassFinder, Map<String, ReflexClass>>

internal data class ScanResult(val classes: Map<String, ReflexClass>, val inject: Set<String>)

/**
 * 只缓存扫描结果。对象按内容寻址，多个写者只能发布完整的一代，旧读者切片路径保持不变。
 * 不把插件实例、类加载器、平台注册表写入共享对象。
 */
internal class ScanCache private constructor(private val root: File, private val key: String) {

    private val manifest = root.resolve("$key.manifest")

    fun read(finder: ClassAnalyser.ClassFinder): ScanResult? {
        return try {
            if (!manifest.isFile) return null
            val bytes = manifest.readBytes()
            require(bytes.size >= 32)
            val bodySize = bytes.size - 32
            val checksum = MessageDigest.getInstance("SHA-256")
            checksum.update(bytes, 0, bodySize)
            require(checksum.digest().contentEquals(bytes.copyOfRange(bodySize, bytes.size)))
            val input = DataInputStream(bytes.inputStream(0, bodySize))
            require(input.readUTF() == key)
            val prior = synchronized(recent) { recent[manifest]?.get() }?.takeIf { it.manifest.contentEquals(bytes) }
            val table = readObject(input.readUTF(), "cache")
            val names = readObject(input.readUTF(), "inject")
            val side = names.readBytes()
            require(side.sha256() == names.nameWithoutExtension)
            if (prior != null) {
                prior.checkTable(table)
                return ScanResult(view(prior.index.apply(finder), prior.order), prior.inject)
            }
            val sample = if (prepareIndex != null && table.length() in MIN_SNAPSHOT..MAX_SNAPSHOT) {
                table.readBytes().also { require(it.sha256() == table.nameWithoutExtension) }
            } else {
                require(fingerprint(table) == table.nameWithoutExtension)
                null
            }
            @Suppress("UNCHECKED_CAST")
            val index = prepareIndex?.invoke(ReflexClassMap, table) as? IndexFactory
            val classes = index?.apply(finder) ?: ReflexClassMap.deserializeFromFile(table, finder)
            val inject = if (side.isEmpty()) emptySet() else side.toString(Charsets.UTF_8).split('\n').toSet()
            require(inject.all { it in classes } && side.contentEquals(encodeNames(inject)))
            val order = readOrder(classes, input)
            require(input.read() == -1)
            val candidates = Collections.unmodifiableSet(inject)
            if (index != null) {
                val item = Prepared(bytes, index, order, candidates, sample)
                remember(manifest, item)
            }
            ScanResult(view(classes, order), candidates)
        } catch (_: Exception) {
            // 既不删旧对象，也不把半套名单写进上下文。调用方将从源文件重建。
            null
        }
    }

    /** 先验证对象和索引，发布前复核源摘要。中途中止仅留下不可变对象，不会发布半套数据。 */
    fun publish(scan: ScanResult, finder: ClassAnalyser.ClassFinder, unchanged: () -> Boolean): ScanResult? {
        return try {
            val bytes = if (stableWriter != null) {
                stableWriter.invoke(ReflexClassMap, scan.classes) as ByteArray
            } else {
                // 共享空间版本协商仍可能选中旧版 Reflex，只固定顶层顺序，分开缓存。
                ReflexClassMap.serializeToBytes(scan.classes.toSortedMap())
            }
            val table = store(bytes, "cache")
            val side = store(encodeNames(scan.inject), "inject")
            val classes = ReflexClassMap.deserializeFromFile(checkedFile(table, "cache"), finder)
            checkedFile(side, "inject")
            require(classes.keys == scan.classes.keys && scan.inject.all { it in classes })
            val body = ByteArrayOutputStream()
            val output = DataOutputStream(body)
            output.writeUTF(key)
            output.writeUTF(table)
            output.writeUTF(side)
            val ranks = classes.keys.withIndex().associate { it.value to it.index }
            for (name in scan.classes.keys) {
                val rank = ranks.getValue(name)
                if (classes.size <= 65536) output.writeShort(rank) else output.writeInt(rank)
            }
            body.write(MessageDigest.getInstance("SHA-256").digest(body.toByteArray()))
            if (!unchanged()) return null
            replace(manifest, body.toByteArray())
            ScanResult(view(classes, scan.classes.keys.toCollection(LinkedHashSet())), scan.inject)
        } catch (_: Exception) {
            // 不支持原子移动、磁盘不可写等情况，仍可使用本轮解析出的内存类图。
            null
        }
    }

    private fun checkedFile(record: String, suffix: String): File {
        val file = readObject(record, suffix)
        require(fingerprint(file) == file.nameWithoutExtension)
        return file
    }

    private fun readObject(record: String, suffix: String): File {
        val digest = record.substringBefore(' ')
        require(hex.matches(digest))
        val size = record.substringAfter(' ').toLong()
        val file = root.resolve("$digest.$suffix")
        require(size in 0..Int.MAX_VALUE.toLong() && file.length() == size)
        return file
    }

    private fun store(bytes: ByteArray, suffix: String): String {
        val digest = bytes.sha256()
        val file = root.resolve("$digest.$suffix")
        if (file.length() != bytes.size.toLong() || fingerprint(file) != digest) replace(file, bytes)
        return "$digest ${bytes.size}"
    }

    private fun replace(file: File, bytes: ByteArray) {
        Files.createDirectories(root.toPath())
        val temp = Files.createTempFile(root.toPath(), "scan-", ".part")
        try {
            Files.write(temp, bytes)
            Files.move(temp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    /**
     * 只复用不可变索引，不保存插件、查找器或反序列化结果。大表的二次读取与已校验字节逐块比较。
     * 弱引用释放后重新走完整校验，不以时间戳、文件长度或路径替代内容检查。
     */
    private class Prepared(
        val manifest: ByteArray,
        val index: IndexFactory,
        val order: Set<String>,
        val inject: Set<String>,
        val sample: ByteArray?,
    ) {
        fun checkTable(file: File) {
            if (sample == null) {
                require(fingerprint(file) == file.nameWithoutExtension)
                return
            }
            val buffer = ByteArray(65536)
            DataInputStream(file.inputStream()).use { input ->
                var pos = 0
                while (pos < sample.size) {
                    val size = minOf(buffer.size, sample.size - pos)
                    input.readFully(buffer, 0, size)
                    require(java.nio.ByteBuffer.wrap(buffer, 0, size) == java.nio.ByteBuffer.wrap(sample, pos, size))
                    pos += size
                }
                require(input.read() == -1)
            }
        }
    }

    companion object {
        private const val MIN_SNAPSHOT = 1024L * 1024
        private const val MAX_SNAPSHOT = 8L * 1024 * 1024
        private val recent = LinkedHashMap<File, WeakReference<Prepared>>(8, 0.75f, true)

        /** 每个框架加载器至多登记八份索引，弱引用的字节快照合计不超过 8 MiB。 */
        private fun remember(file: File, value: Prepared) {
            synchronized(recent) {
                recent[file] = WeakReference(value)
                var bytes = recent.values.sumOf { it.get()?.sample?.size?.toLong() ?: 0L }
                val iterator = recent.values.iterator()
                while ((bytes > MAX_SNAPSHOT || recent.size > 8) && iterator.hasNext()) {
                    bytes -= iterator.next().get()?.sample?.size?.toLong() ?: 0L
                    iterator.remove()
                }
            }
        }

        private val prepareIndex = try {
            ReflexClassMap::class.java.getMethod("prepareFileIndex", File::class.java)
        } catch (_: NoSuchMethodException) {
            null
        }

        // 同一个加载器可能因版本协商使用不同的包前缀。写入策略变化也必须升级。
        private const val GENERATION = BinaryCache.SCAN_GENERATION
        private val hex = Regex("[0-9a-f]{64}")
        // 保留对已发布 Reflex 的二进制兼容，启动时仅探测一次可选入口。
        private val stableWriter = try {
            ReflexClassMap::class.java.getMethod("serializeDeterministicToBytes", Map::class.java)
        } catch (_: NoSuchMethodException) {
            null
        }

        internal val runtimeVersion = System.getProperty("java.specification.version").substringAfterLast('.').toInt()

        fun open(digest: String, root: File? = null): ScanCache? {
            if (!hex.matches(digest)) return null
            val identity = listOf(GENERATION, digest, "inject-v1", taboolibPath, PrimitiveSettings.TABOOLIB_VERSION,
                ReflexClassMap::class.java.name, ReflexClassMap.VERSION, stableWriter != null, runtimeVersion)
            return ScanCache((root ?: BinaryCache.getCacheFile()).resolve("binary/$GENERATION"), identity.joinToString("\u0000").toByteArray().sha256())
        }

        fun fingerprint(file: File): String? = try {
            file.inputStream().use { it.sha256() }
        } catch (_: Exception) {
            null
        }

        private fun encodeNames(names: Set<String>) = names.sorted().joinToString("\n").toByteArray(Charsets.UTF_8)

        private fun ByteArray.sha256() = MessageDigest.getInstance("SHA-256").digest(this).hexString()

        private fun ByteArray.hexString(): String {
            val chars = "0123456789abcdef"
            val out = CharArray(size * 2)
            for (i in indices) {
                val value = this[i].toInt() and 255
                out[2 * i] = chars[value ushr 4]
                out[2 * i + 1] = chars[value and 15]
            }
            return String(out)
        }

        private fun InputStream.sha256(): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(65536)
            while (true) {
                val count = read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
            return digest.digest().hexString()
        }

        /** 清单只记 JAR 逻辑顺序对应的索引号，主表始终可按类名去重。遍历键时不解析类。 */
        private fun readOrder(classes: Map<String, ReflexClass>, input: DataInputStream): Set<String> {
            val index = classes.keys.toList()
            val names = LinkedHashSet<String>(index.size * 4 / 3 + 1)
            repeat(index.size) {
                val rank = if (index.size <= 65536) input.readUnsignedShort() else input.readInt()
                require(names.add(index[rank]))
            }
            return Collections.unmodifiableSet(names)
        }

        private fun view(classes: Map<String, ReflexClass>, names: Set<String>): Map<String, ReflexClass> {
            return object : AbstractMap<String, ReflexClass>() {
                override val keys: Set<String> = names
                override fun get(key: String) = classes[key]
                override fun containsKey(key: String) = classes.containsKey(key)
                override val entries: Set<Map.Entry<String, ReflexClass>> = object : AbstractSet<Map.Entry<String, ReflexClass>>() {
                    override val size get() = names.size
                    override fun iterator(): Iterator<Map.Entry<String, ReflexClass>> = names.asSequence().map { name ->
                        object : Map.Entry<String, ReflexClass> {
                            override val key = name
                            override val value get() = classes.getValue(name)
                        }
                    }.iterator()
                }
            }
        }
    }
}
