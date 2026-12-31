package taboolib.common.env.legacy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.Isolated
import taboolib.common.CacheStatistics
import taboolib.common.PrimitiveIO
import taboolib.common.PrimitiveSettings
import taboolib.common.classloader.IsolatedClassLoader
import taboolib.common.env.DependencyScope
import taboolib.common.env.JarRelocation
import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

@Isolated
class LegacyArtifactCacheTest {

    @TempDir
    lateinit var root: File

    private val group get() = "legacy.${root.name}"
    private val library get() = File(PrimitiveSettings.FILE_LIBS)

    private fun writeJar(file: File): File {
        file.parentFile.mkdirs()
        JarOutputStream(file.outputStream()).use {
            it.putNextEntry(JarEntry("example.txt"))
            it.write(1)
            it.closeEntry()
        }
        return file
    }

    private fun inject(downloader: DependencyDownloader, dependencies: Set<Dependency>): Set<File> {
        val before = IsolatedClassLoader.INSTANCE
        val isolated = PrimitiveSettings.IS_ISOLATED_MODE
        IsolatedClassLoader(emptyArray(), javaClass.classLoader).use { loader ->
            try {
                IsolatedClassLoader.INSTANCE = loader
                PrimitiveSettings.IS_ISOLATED_MODE = true
                downloader.injectClasspath(dependencies)
                return loader.getURLs().map { File(it.toURI()) }.toSet()
            } finally {
                IsolatedClassLoader.INSTANCE = before
                PrimitiveSettings.IS_ISOLATED_MODE = isolated
            }
        }
    }

    @Test
    fun `直接加载本地分类构件和传递依赖且重定位不写入外部仓库`() {
        val temp = File(System.getProperty("java.io.tmpdir"))
        val maven = temp.resolve("maven")
        val gradle = temp.resolve("gradle/caches/modules-2/files-2.1")
        val main = Dependency(group, "main", "1", DependencyScope.RUNTIME).apply { setClassifier("tests") }
        val jar = writeJar(main.findFile(maven, "jar"))
        val pom = main.findFile(maven, "pom")
        assertEquals("main-1-tests.jar", jar.name)
        assertEquals("main-1.pom", pom.name)
        pom.writeText("""
            <project><dependencies><dependency>
              <groupId>$group</groupId><artifactId>child</artifactId><version>1</version>
            </dependency></dependencies></project>
        """.trimIndent())
        val childDir = gradle.resolve("$group/child/1")
        fun install(file: File): File {
            val cached = childDir.resolve(PrimitiveIO.getHash(file)).resolve(file.name)
            cached.parentFile.mkdirs()
            return Files.move(file.toPath(), cached.toPath()).toFile()
        }
        val childJar = install(writeJar(root.resolve("child-1.jar")))
        // 子依赖也引用主构件，验证分类器参与去重且循环不会触发补下载。
        val childPom = install(root.resolve("child-1.pom").apply {
            writeText("""
                <project><dependencies><dependency>
                  <groupId>$group</groupId><artifactId>main</artifactId><version>1</version><classifier>tests</classifier>
                </dependency></dependencies></project>
            """.trimIndent())
        })
        val repo = Repository(root.toURI().toString())
        val downloader = DependencyDownloader(library).apply { addRepository(repo) }
        fun hits() = Regex("(?:Maven|Gradle) 命中 (\\d+)").findAll(CacheStatistics.snapshot()).map { it.groupValues[1].toInt() }.toList()
        val before = hits()
        assertEquals(2, before.size)
        val resolved = downloader.loadDependency(downloader.repositories, main)
        assertEquals(before, hits())
        assertEquals(setOf(jar, childJar), inject(downloader, resolved))
        val after = before.map { it + 1 }
        assertEquals(after, hits())

        val relocated = DependencyDownloader(library, listOf(JarRelocation("example.", "other.")))
        val output = inject(relocated, setOf(main)).single()
        assertEquals(after, hits(), "重复注入同一源文件不能重复计数")
        assertTrue(output.toPath().startsWith(File(System.getProperty("taboolib.cache.root")).toPath()))
        assertEquals(setOf(jar, pom), jar.parentFile.listFiles()!!.toSet())
        assertEquals(setOf(childJar, childPom), childDir.walk().filter(File::isFile).toSet())
        assertFalse(repo.cacheDirectory().exists())

        val local = root.resolve("custom")
        val localJar = writeJar(main.findFile(local, "jar"))
        assertEquals(setOf(localJar), inject(DependencyDownloader(local), setOf(main)))
    }

    @Test
    fun `子构件只加载项目直接声明的依赖并跳过管理项及构建配置`() {
        val maven = File(System.getProperty("java.io.tmpdir"), "maven")
        fun entry(name: String) = """
            <dependency>
                <groupId>$group</groupId><artifactId>$name</artifactId><version>1</version>
            </dependency>
        """.trimIndent()
        fun install(name: String, body: String): Dependency {
            val dep = Dependency(group, name, "1", DependencyScope.RUNTIME)
            writeJar(dep.findFile(maven, "jar"))
            dep.findFile(maven, "pom").writeText("<project>$body</project>")
            return dep
        }
        val main = install("main", "<dependencies>${entry("child")}</dependencies>")
        val child = install("child", """
            <dependencyManagement><dependencies>${entry("managed")}</dependencies></dependencyManagement>
            <build><plugins><plugin><dependencies>${entry("build-only")}</dependencies></plugin></plugins></build>
            <profiles><profile><dependencies>${entry("inactive")}</dependencies></profile></profiles>
            <dependencies>${entry("runtime")}</dependencies>
        """.trimIndent())
        val runtime = install("runtime", "")
        val repo = Repository(root.toURI().toString())
        val downloader = DependencyDownloader(library).apply { addRepository(repo) }
        val resolved = downloader.loadDependency(downloader.repositories, main)
        assertEquals(setOf(main, child, runtime), resolved)
        assertFalse(repo.cacheDirectory().exists(), "不应为构建插件或管理项创建下载目录")
    }

    @Test
    fun `非传递依赖先解析最新版本再按分类器直接加载本地文件`() {
        val source = Repository(root.toURI().toString())
        val dep = Dependency(group, "demo", "latest", DependencyScope.RUNTIME).apply { setClassifier("native") }
        val metadata = root.resolve("${group.replace('.', '/')}/demo/maven-metadata.xml")
        metadata.parentFile.mkdirs()
        metadata.writeText("<metadata><versioning><release>5</release></versioning></metadata>")
        val artifact = File(System.getProperty("java.io.tmpdir"), "maven/${group.replace('.', '/')}/demo/5/demo-5-native.jar")
        writeJar(artifact)
        val downloader = DependencyDownloader(library).apply {
            addRepository(source)
            isTransitive = false
        }
        assertEquals(setOf(artifact), inject(downloader, setOf(dep)))
        assertEquals("5", dep.version)
        assertFalse(source.cacheDirectory().exists())
    }

    @Test
    fun `仓库异常和字符串表示不携带本机路径`() {
        val source = Repository(root.toURI().toString())
        val dep = Dependency("example", "missing", "1", DependencyScope.RUNTIME)
        val error = assertThrows(IOException::class.java) { source.resolve(dep, "jar") }
        assertFalse(source.toString().contains(root.name))
        assertFalse(error.message!!.contains(root.name))
        assertNull(error.cause)
    }

    @Test
    fun `同仓库并发只下载一次并且校验失败不发布半成品`() {
        val requests = AtomicInteger()
        val dep = object : Dependency(group, "sample", "1", DependencyScope.RUNTIME) {
            override fun getURL(repo: Repository, ext: String): URL {
                if (ext == "jar") requests.incrementAndGet()
                return super.getURL(repo, ext)
            }
        }
        val source = writeJar(dep.findFile(root, "jar"))
        val checksum = File(source.path + ".sha1")
        val repo = Repository(root.toURI().toString())
        val target = dep.findFile(repo.cacheDirectory(), "jar")
        checksum.writeText("校验失败")
        assertThrows(IOException::class.java) { repo.resolve(dep, "jar") }
        assertTrue(target.parentFile.listFiles()!!.isEmpty())
        checksum.writeText(PrimitiveIO.getHash(source))
        requests.set(0)
        val pool = Executors.newFixedThreadPool(4)
        val barrier = CyclicBarrier(4)
        try {
            val calls = List(4) {
                pool.submit<File> {
                    barrier.await(10, TimeUnit.SECONDS)
                    repo.resolve(dep, "jar")
                }
            }
            calls.forEach { assertEquals(target, it.get(15, TimeUnit.SECONDS)) }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(1, requests.get())
        assertEquals(PrimitiveIO.getHash(source), PrimitiveIO.getHash(target))
        assertFalse(target.parentFile.listFiles()!!.any { it.name.endsWith(".part") })
    }
}
