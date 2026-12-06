package taboolib.common.inject

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.tabooproject.reflex.ReflexClass
import java.util.LinkedHashSet
import java.util.Objects
import java.util.stream.Collectors

/**
 * 候选类懒加载读取隔离的单元测试
 */
class ClassVisitorCandidateTest {

    class ValidCandidate

    @Test
    @DisplayName("单条缓存记录读取失败时不影响其他候选类")
    fun badLazyRecordDoesNotBlockOtherCandidates() {
        val failuresBefore = ClassVisitorHandler.getFailedCandidateCount()
        val bad = lazyEntry("example.Bad") {
            throw IllegalStateException("缓存记录损坏")
        }
        val goodValue = ReflexClass.of(ValidCandidate::class.java, true)
        val good = lazyEntry("example.Good") { goodValue }

        val result = listOf(bad, good).parallelStream()
            .map { entry -> ClassVisitorHandler.readInjectableCandidate(entry) }
            .filter(Objects::nonNull)
            .collect(Collectors.toCollection(::LinkedHashSet))

        assertEquals(setOf(goodValue), result)
        assertEquals(failuresBefore + 1, ClassVisitorHandler.getFailedCandidateCount())
    }

    private fun lazyEntry(entryKey: String, lazyValue: () -> ReflexClass): MutableMap.MutableEntry<String, ReflexClass> {
        return object : MutableMap.MutableEntry<String, ReflexClass> {
            override val key: String = entryKey

            override val value: ReflexClass
                get() = lazyValue()

            override fun setValue(newValue: ReflexClass): ReflexClass {
                throw UnsupportedOperationException()
            }
        }
    }
}
