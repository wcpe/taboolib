package taboolib.common

import taboolib.common.io.digest
import taboolib.common.io.extraLoadedFiles
import taboolib.common.io.groupId
import taboolib.common.io.newFile
import taboolib.common.util.t
import java.io.File

object BinaryCache {

    /** 扫描策略与派生的平台注册索引共同换代，其他缓存的版本协议不变。 */
    const val SCAN_GENERATION = "scan-v2"

    /** 当前插件的源码文件（按当前插件上下文路由；上下文中缺失时回落到框架自身位置） */
    val primarySrcFile: File
        get() {
            val sourceFile = TabooLibContext.current().sourceFile
            if (sourceFile != null) {
                return sourceFile
            }
            return File(TabooLib::class.java.protectionDomain.codeSource.location.file)
        }

    /** 当前插件源码的内容摘要 */
    val primarySrcDigest: String
        get() = try {
            primarySrcFile.digest()
        } catch (_: Exception) {
            "unknown"
        }

    /** 当前插件源码的缓存标识，只用于隔离平台实例索引，不作为内容摘要。 */
    val primarySrcId: String
        get() = try {
            primarySrcFile.absolutePath.digest().take(8)
        } catch (_: Exception) {
            "unknown"
        }

    /**
     * 已加载 TabooLib 模块 jar 的集合摘要。
     *
     * 模块是运行时按插件声明的 install 逐个下载的，首次写缓存时可能尚有模块未落地
     * （下载失败会在后续启动时补下）。只按插件主 jar 判版本会让这份残缺缓存被永久命中，
     * 模块里的 @Awake 类（如 bukkit-nms 的 ProtocolHandler）此后永远扫不到、醒不来。
     * 把模块集合的摘要并入缓存版本后，模块一出现（或变化）缓存即自动失效重扫。
     */
    val modulesDigest: String
        get() = try {
            extraLoadedFiles
                .sortedBy { it.absolutePath }
                .joinToString("|") { "${it.name}:${it.digest()}" }
                .digest()
        } catch (ex: Throwable) {
            "unknown"
        }

    /** 当前插件源码与 TabooLib 版本（含已加载模块摘要）共同组成的缓存版本 */
    val primarySrcVersion: String
        get() = PrimitiveSettings.TABOOLIB_VERSION + ':' + primarySrcDigest + ':' + modulesDigest

    private fun validIdentity(name: String, version: String): Boolean {
        return !name.endsWith("platform-unknown") && version.isNotBlank() && version.split(':').none { it == "unknown" }
    }

    fun <T> read(name: String, version: String, block: (bytes: ByteArray) -> T): T? {
        return readFile(name, version) { block(it.readBytes()) }
    }

    /**
     * 读取二进制缓存，把缓存文件本身交给调用方处理。
     * 适用于需要「按需从文件切片读取」、避免整份字节常驻堆内存的场景（如类结构缓存）。
     */
    fun <T> readFile(name: String, version: String, block: (file: File) -> T): T? {
        if (!validIdentity(name, version)) return null
        // 是否有缓存文件
        val cacheFile = getCacheFile().resolve("binary/${name}.cache")
        // 开发模式同样使用缓存：版本号已含 jar 内容摘要（+ 模块摘要），内容变化即失效，不会读到过期缓存
        if (cacheFile.exists()) {
            // 检查版本
            val metaFile = getCacheFile().resolve("binary/${name}.cache.sha1")
            val sha1 = if (metaFile.exists()) metaFile.readText() else ""
            if (sha1 == version) {
                // 从缓存中读取
                try {
                    return block(cacheFile)
                } catch (ex: Throwable) {
                    PrimitiveIO.warning(
                        """
                            无法从缓存文件 "${cacheFile.name}" 中读取类信息。
                            Failed to read class information from cache file "${cacheFile.name}".
                        """.t()
                    )
                    ex.printStackTrace()
                    drop(name)
                }
            }
        }
        return null
    }

    fun save(name: String, version: String, bytes: ByteArray) = save(name, version) { bytes }

    fun save(name: String, version: String, block: () -> ByteArray) {
        if (!validIdentity(name, version)) return
        val cacheFile = getCacheFile().resolve("binary/${name}.cache")
        val metaFile = getCacheFile().resolve("binary/${name}.cache.sha1")
        try {
            newFile(cacheFile).writeBytes(block())
            newFile(metaFile).writeText(version)
        } catch (ex: Throwable) {
            PrimitiveIO.warning(
                """
                    无法将类信息写入缓存文件 "${cacheFile.name}"。
                    Failed to write class information to cache file "${cacheFile.name}".
                """.t()
            )
            ex.printStackTrace()
        }
    }

    fun drop(name: String) {
        try {
            getCacheFile().resolve("binary/${name}.cache").delete()
            getCacheFile().resolve("binary/${name}.cache.sha1").delete()
        } catch (ex: Throwable) {
            ex.printStackTrace()
        }
    }

    fun getCacheFile(): File {
        val file = File("cache/taboolib/${groupId}")
        if (!file.exists()) {
            file.mkdirs()
        }
        return file
    }
}
