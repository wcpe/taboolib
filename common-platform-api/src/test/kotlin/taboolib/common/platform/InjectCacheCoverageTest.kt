package taboolib.common.platform

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.tabooproject.reflex.ReflexClass
import org.tabooproject.reflex.serializer.BinaryWriter

/**
 * 跨平台注入缓存「覆盖度校验」的回归测试。
 *
 * 历史事故：某插件的 TabooLib 模块（如 bukkit-nms）首次启动时下载失败，
 * 写到 `binary/inject` 下的缓存文件里缺了该模块的 `@Awake` 类（如 ProtocolHandler）。
 * 缓存版本只按「TabooLib 版本 + 插件主 jar 摘要」校验，模块回补后版本仍匹配，
 * 于是这份残缺缓存被永久命中 → 那个 `@Awake` 类永远醒不来 →
 * OpenAPI 无人认领 → 被当成「取消」→ 全服入站包被吞。
 *
 * 这里钉住「缺项缓存必须被识别为残缺」这一判定。
 */
class InjectCacheCoverageTest {

    /** 与 [Awake] 同语义的测试用注解类：用于构造「应被唤醒」的类。 */
    @Awake
    class AwakeStubA

    @Awake
    class AwakeStubB

    class NotAwakeStub

    /** 按 PlatformFactory.inject 的写出格式构造缓存字节。 */
    private fun cacheBytes(awakeNames: List<String>, envNames: List<String> = emptyList(), mainName: String? = null): ByteArray {
        val writer = BinaryWriter()
        writer.writeList(envNames) { it -> writer.writeNullableString(it) }
        writer.writeNullableString(mainName)
        writer.writeList(awakeNames) { name ->
            // AwakeClass(name, isClassVisitor, platformService)
            writer.writeNullableString(name)
            writer.writeBoolean(false)
            writer.writeList(emptyList<String>()) { it -> writer.writeNullableString(it) }
        }
        return writer.toByteArray()
    }

    private fun reflexSet(vararg classes: Class<*>): Set<ReflexClass> =
        classes.map { ReflexClass.of(it, true) }.toSet()

    @Test
    @DisplayName("缓存缺了带 @Awake 的类 → 判定为残缺并列出缺失类名")
    fun missingAwakeIsDetected() {
        val bytes = cacheBytes(listOf(AwakeStubA::class.java.name))
        val included = reflexSet(AwakeStubA::class.java, AwakeStubB::class.java)

        val missing = PlatformFactory.missingAwakeClasses(bytes, included)
        assertEquals(listOf(AwakeStubB::class.java.name), missing, "带 @Awake 但缓存里没有的类必须被点名")
    }

    @Test
    @DisplayName("缓存覆盖了全部带 @Awake 的类 → 完整可用")
    fun fullCoverageIsClean() {
        val bytes = cacheBytes(listOf(AwakeStubA::class.java.name, AwakeStubB::class.java.name))
        val included = reflexSet(AwakeStubA::class.java, AwakeStubB::class.java)

        assertTrue(PlatformFactory.missingAwakeClasses(bytes, included).isEmpty(), "完整缓存不应被判残缺")
    }

    @Test
    @DisplayName("没有 @Awake 的类不进覆盖度要求")
    fun nonAwakeClassesAreNotRequired() {
        val bytes = cacheBytes(emptyList())
        val included = reflexSet(NotAwakeStub::class.java)

        assertTrue(PlatformFactory.missingAwakeClasses(bytes, included).isEmpty(), "非 @Awake 类不应被要求进缓存")
    }

    @Test
    @DisplayName("读缓存名单：按写出格式往返一致")
    fun readCachedAwakeNamesRoundTrip() {
        val names = listOf("a.B", "c.D")
        val bytes = cacheBytes(names, envNames = listOf("e.F"), mainName = "g.Main")
        assertEquals(names, PlatformFactory.readCachedAwakeNames(bytes), "缓存名单读取必须与写出格式一致")
    }
}
