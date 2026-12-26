package taboolib.common

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import taboolib.common.io.extraLoadedFiles
import java.io.File

/**
 * `BinaryCache.primarySrcVersion` 纳入模块摘要的回归测试。
 *
 * 历史事故：缓存版本只由「TabooLib 版本 + 插件主 jar 摘要」组成，
 * 与运行时下载的模块 jar 无关。某插件首次启动时其 TabooLib 模块下载失败，
 * 写出的注入缓存缺了该模块的 `@Awake` 类；之后模块补下载完成，
 * 但缓存版本仍匹配（主 jar 摘要没变）→ 残缺缓存被永久命中。
 *
 * 修复：版本串拼接 `modulesDigest`（已加载模块 jar 的集合摘要），
 * 模块一出现（或变化）缓存自动失效重扫。
 */
class BinaryCacheModuleDigestTest {

    private val original = extraLoadedFiles.toList()

    @AfterEach
    fun tearDown() {
        extraLoadedFiles.clear()
        extraLoadedFiles.addAll(original)
    }

    @Test
    @DisplayName("模块集合变化时 primarySrcVersion 必须变化")
    fun versionChangesWhenModulesChange() {
        extraLoadedFiles.clear()
        val before = BinaryCache.primarySrcVersion

        // 模拟「模块补下载完成」：新增一个已加载模块文件
        val module = File.createTempFile("taboolib-module-", ".jar")
        try {
            module.writeBytes(byteArrayOf(1, 2, 3, 4))
            extraLoadedFiles += module
            val after = BinaryCache.primarySrcVersion

            assertNotEquals(before, after, "模块集合变化后缓存版本必须变，否则残缺缓存会被永久命中")
            assertEquals(
                "${PrimitiveSettings.TABOOLIB_VERSION}:${BinaryCache.primarySrcDigest}:${BinaryCache.modulesDigest}",
                after,
                "版本串必须由 TabooLib 版本、主 jar 摘要和模块摘要组成",
            )
        } finally {
            module.delete()
        }
    }

    @Test
    @DisplayName("模块集合不变时 primarySrcVersion 稳定")
    fun versionStableWhenModulesUnchanged() {
        extraLoadedFiles.clear()
        val a = BinaryCache.primarySrcVersion
        val b = BinaryCache.primarySrcVersion
        assertEquals(a, b, "同一时刻重复读取必须得到同一个版本，否则缓存永远无法命中")
    }

    @Test
    @DisplayName("模块内容变化（同路径不同内容）也必须使版本变化")
    fun versionChangesWhenModuleContentChanges() {
        extraLoadedFiles.clear()
        val module = File.createTempFile("taboolib-module-", ".jar")
        try {
            module.writeBytes(byteArrayOf(1, 2, 3))
            extraLoadedFiles += module
            val v1 = BinaryCache.primarySrcVersion

            module.writeBytes(byteArrayOf(9, 9, 9))
            val v2 = BinaryCache.primarySrcVersion

            assertNotEquals(v1, v2, "模块内容变化也必须让缓存失效（否则换了模块仍然命中的是旧内容）")
        } finally {
            module.delete()
        }
    }
}
