package taboolib.module.configuration

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import taboolib.common.TabooLibContext
import taboolib.common.platform.PlatformFactory
import taboolib.common.platform.service.PlatformExecutor
import taboolib.common.platform.service.PlatformIO
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LocalDataTest {

    private data class Fixture(
        val context: TabooLibContext,
        val dataFolder: File,
        val executor: RecordingExecutor,
    )

    private class RecordingTask : PlatformExecutor.PlatformTask {

        var cancelled = false

        override fun cancel() {
            cancelled = true
        }
    }

    private data class Submission(
        val runnable: PlatformExecutor.PlatformRunnable,
        val task: RecordingTask,
    )

    private class RecordingExecutor(failures: Int = 0) : PlatformExecutor {

        private val failuresRemaining = AtomicInteger(failures)
        val attempts = AtomicInteger()
        val submissions = CopyOnWriteArrayList<Submission>()

        override fun submit(runnable: PlatformExecutor.PlatformRunnable): PlatformExecutor.PlatformTask {
            attempts.incrementAndGet()
            if (failuresRemaining.getAndDecrement() > 0) {
                throw IllegalStateException("测试调度器故意注册失败")
            }
            val task = RecordingTask()
            submissions += Submission(runnable, task)
            return task
        }

        override fun start() {
        }

        fun run(index: Int = 0) {
            val submission = submissions[index]
            submission.runnable.executor.invoke(submission.task)
        }
    }

    private class TestPlatformIO(
        override val pluginId: String,
        private val dataFolder: File,
    ) : PlatformIO {

        override val pluginVersion: String = "test"
        override val isPrimaryThread: Boolean = true

        override fun <T> server(): T {
            error("测试不应访问服务器对象")
        }

        override fun info(vararg message: Any?) {
        }

        override fun severe(vararg message: Any?) {
        }

        override fun warning(vararg message: Any?) {
        }

        override fun releaseResourceFile(source: String, target: String, replace: Boolean): File {
            error("测试不应释放资源文件")
        }

        override fun getJarFile(): File {
            return File(dataFolder.parentFile, "$pluginId.jar")
        }

        override fun getDataFolder(): File {
            return dataFolder
        }

        override fun getPlatformData(): Map<String, Any> {
            return emptyMap()
        }
    }

    @Test
    fun samePathIsIsolatedAndEachContextSchedulesOnce(@TempDir tempDir: File) {
        val fixtureA = fixture(tempDir, "plugin-a")
        val fixtureB = fixture(tempDir, "plugin-b")
        val path = uniquePath()

        val configA = inContext(fixtureA.context) {
            val config = createTempData(path, saveTime = 11)
            config["owner"] = "a"
            assertSame(config, createTempData(path, saveTime = 99))
            config
        }
        val configB = inContext(fixtureB.context) {
            val config = createTempData(path, saveTime = 22)
            config["owner"] = "b"
            config
        }

        assertNotSame(configA, configB)
        assertEquals(1, fixtureA.executor.submissions.size)
        assertEquals(1, fixtureB.executor.submissions.size)
        assertEquals(11L, fixtureA.executor.submissions.single().runnable.period)
        assertEquals(22L, fixtureB.executor.submissions.single().runnable.period)

        val fileA = File(fixtureA.dataFolder, path)
        val fileB = File(fixtureB.dataFolder, path)
        assertTrue(fileA.exists())
        assertTrue(fileB.exists())
        assertEquals("", fileB.readText())

        inContext(fixtureA.context) {
            LocalData.saveAll()
        }
        assertEquals("a", Configuration.loadFromFile(fileA).getString("owner"))
        assertEquals("", fileB.readText())

        inContext(fixtureB.context) {
            fixtureA.executor.run()
        }
        assertEquals("a", Configuration.loadFromFile(fileA).getString("owner"))
        assertEquals("", fileB.readText())

        inContext(fixtureA.context) {
            fixtureB.executor.run()
        }
        assertEquals("b", Configuration.loadFromFile(fileB).getString("owner"))
    }

    @Test
    fun concurrentFirstCallReusesOneConfigurationAndOneTimer(@TempDir tempDir: File) {
        val fixture = fixture(tempDir, "plugin-concurrent")
        val path = uniquePath()
        val workers = Executors.newFixedThreadPool(8)
        val ready = CountDownLatch(8)
        val start = CountDownLatch(1)
        val results = Collections.synchronizedList(mutableListOf<Configuration>())
        val failures = Collections.synchronizedList(mutableListOf<Throwable>())

        try {
            repeat(8) {
                workers.submit {
                    val previous = TabooLibContext.bind(fixture.context)
                    try {
                        ready.countDown()
                        assertTrue(start.await(5, TimeUnit.SECONDS))
                        results += createTempData(path, saveTime = 17)
                    } catch (throwable: Throwable) {
                        failures += throwable
                    } finally {
                        TabooLibContext.unbind(previous)
                    }
                }
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            workers.shutdown()
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS))

            assertTrue(failures.isEmpty(), failures.joinToString())
            assertEquals(8, results.size)
            results.forEach { assertSame(results.first(), it) }
            assertEquals(1, fixture.executor.submissions.size)
        } finally {
            // 即使栅栏断言失败，也必须释放工作线程，避免测试进程被挂起。
            start.countDown()
            workers.shutdownNow()
            workers.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun concurrentFirstCallRetriesAfterScheduleRegistrationFailure(@TempDir tempDir: File) {
        val fixture = fixture(tempDir, "plugin-concurrent-retry", RecordingExecutor(failures = 1))
        val path = uniquePath()
        val workers = Executors.newFixedThreadPool(2)
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val results = Collections.synchronizedList(mutableListOf<Configuration>())
        val failures = Collections.synchronizedList(mutableListOf<Throwable>())

        try {
            repeat(2) {
                workers.submit {
                    val previous = TabooLibContext.bind(fixture.context)
                    try {
                        ready.countDown()
                        assertTrue(start.await(5, TimeUnit.SECONDS))
                        results += createTempData(path, saveTime = 23)
                    } catch (throwable: Throwable) {
                        failures += throwable
                    } finally {
                        TabooLibContext.unbind(previous)
                    }
                }
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            workers.shutdown()
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS))

            assertEquals(1, failures.size)
            assertTrue(failures.single() is IllegalStateException)
            assertEquals(1, results.size)
            val config = inContext(fixture.context) {
                createTempData(path, saveTime = 99)
            }
            assertSame(results.single(), config)
            assertEquals(2, fixture.executor.attempts.get())
            assertEquals(1, fixture.executor.submissions.size)
        } finally {
            // 首次注册失败也不能让任何工作线程永远堵在栅栏上。
            start.countDown()
            workers.shutdownNow()
            workers.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun unusedContextDoesNotCreateLocalDataState(@TempDir tempDir: File) {
        val fixture = fixture(tempDir, "plugin-unused")

        inContext(fixture.context) { LocalData.saveAll() }
        assertTrue(fixture.executor.submissions.isEmpty())
        assertTrue(fixture.context.extensions.isEmpty())
    }

    @Test
    fun failedScheduleRegistrationCanBeRetried(@TempDir tempDir: File) {
        val fixture = fixture(tempDir, "plugin-retry", RecordingExecutor(failures = 1))
        val path = uniquePath()

        inContext(fixture.context) {
            assertThrows(IllegalStateException::class.java) {
                createTempData(path, saveTime = 19)
            }
            assertEquals(1, fixture.executor.attempts.get())

            val config = createTempData(path, saveTime = 19)
            assertSame(config, createTempData(path, saveTime = 99))
        }

        assertEquals(2, fixture.executor.attempts.get())
        assertEquals(1, fixture.executor.submissions.size)
        assertFalse(fixture.executor.submissions.single().task.cancelled)
    }

    private fun fixture(tempDir: File, name: String, executor: RecordingExecutor = RecordingExecutor()): Fixture {
        val context = TabooLibContext.of("local-data-test-${UUID.randomUUID()}")
        val dataFolder = File(tempDir, name).apply { mkdirs() }
        inContext(context) {
            context.extensions.clear()
            PlatformFactory.registerService<PlatformIO>(TestPlatformIO(context.name, dataFolder))
            PlatformFactory.registerService<PlatformExecutor>(executor)
        }
        return Fixture(context, dataFolder, executor)
    }

    private fun uniquePath(): String {
        return "shared-${UUID.randomUUID()}.yml"
    }

    private inline fun <T> inContext(context: TabooLibContext, block: () -> T): T {
        val previous = TabooLibContext.bind(context)
        return try {
            block()
        } finally {
            TabooLibContext.unbind(previous)
        }
    }
}
