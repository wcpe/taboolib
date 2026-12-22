package taboolib.common

import taboolib.common.io.digest
import taboolib.common.io.extraLoadedFiles
import taboolib.common.io.groupId
import taboolib.common.io.newFile
import taboolib.common.util.t
import java.io.File

object BinaryCache {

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
        get() = cachedSrcMeta("digest") { file ->
            try {
                file.digest()
            } catch (ex: Throwable) {
                "unknown"
            }
        }

    /** 当前插件源码的缓存标识，避免相同 groupId 的插件共用缓存文件 */
    val primarySrcId: String
        get() = cachedSrcMeta("id") { file ->
            try {
                file.absolutePath.digest().take(8)
            } catch (ex: Throwable) {
                "unknown"
            }
        }

    /**
     * 按源文件路径缓存的源码元数据计算。
     * <p>
     * 摘要需要读完整 jar 计算 sha-1，代价不低；结果按「缓存类型 + 文件路径」为键
     * 缓存进当前插件上下文的 extensions。键里带路径是为了兼容 sourceFile 后置
     * 的场景（启动期上下文先按回落路径计算、认领后换到真实插件文件），路径不同
     * 即为不同的键，不会读到串文件的陈旧结果。
     */
    private fun cachedSrcMeta(kind: String, compute: (File) -> String): String {
        val ctx = TabooLibContext.current()
        val file = primarySrcFile
        val key = "taboolib.cache.src.$kind." + file.absolutePath
        return ctx.extensions.computeIfAbsent(key) { compute(file) } as String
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

    fun <T> read(name: String, version: String, block: (bytes: ByteArray) -> T): T? {
        return readFile(name, version) { block(it.readBytes()) }
    }

    /**
     * 读取二进制缓存，把缓存文件本身交给调用方处理。
     * 适用于需要「按需从文件切片读取」、避免整份字节常驻堆内存的场景（如类结构缓存）。
     */
    fun <T> readFile(name: String, version: String, block: (file: File) -> T): T? {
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
