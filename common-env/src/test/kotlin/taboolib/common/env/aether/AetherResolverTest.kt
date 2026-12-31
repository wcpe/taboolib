package taboolib.common.env.aether

import org.eclipse.aether.DefaultRepositorySystemSession
import org.eclipse.aether.RepositorySystem
import org.eclipse.aether.repository.RemoteRepository
import org.eclipse.aether.resolution.ArtifactRequest
import org.eclipse.aether.resolution.ArtifactResolutionException
import org.eclipse.aether.resolution.ArtifactResult
import org.eclipse.aether.resolution.DependencyRequest
import org.eclipse.aether.resolution.DependencyResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.Isolated
import taboolib.common.CacheStatistics
import taboolib.common.PrimitiveIO
import taboolib.common.PrimitiveSettings
import taboolib.common.RuntimeCache
import taboolib.common.classloader.IsolatedClassLoader
import taboolib.common.env.DependencyScope
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

@Isolated
class AetherResolverTest {

    private val remote = RemoteRepository.Builder("test", "default", "https://repo.invalid/").build()
    private val session = DefaultRepositorySystemSession()

    private fun resolver(expected: String, handle: (Any) -> Any): AetherResolver {
        val system = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(RepositorySystem::class.java)) { _, method, args ->
            assertEquals(expected, method.name)
            assertSame(session, args[0])
            handle(args[1])
        } as RepositorySystem
        return AetherResolver(system, session, listOf(remote))
    }

    @Test
    fun `非传递模式只请求指定构件并保留仓库和分类器`() {
        val jar = File("demo-1-all.jar")
        val resolver = resolver("resolveArtifact") { value ->
            val request = value as ArtifactRequest
            assertEquals("example:demo:jar:all:1", request.artifact.toString())
            assertEquals(listOf(remote), request.repositories)
            ArtifactResult(request).setArtifact(request.artifact.setFile(jar))
        }
        assertEquals(listOf(jar), resolver.resolve("example:demo:jar:all:1", emptyList(), false, true))
    }

    @Test
    fun `传递模式仍然解析依赖图`() {
        val resolver = resolver("resolveDependencies") { value ->
            val request = value as DependencyRequest
            assertEquals("demo", request.collectRequest.root.artifact.artifactId)
            assertEquals(listOf(remote), request.collectRequest.repositories)
            DependencyResult(request)
        }
        assertEquals(emptyList<File>(), resolver.resolve("example:demo:1", listOf(DependencyScope.RUNTIME), true, true))
    }

    @Test
    fun `传递解析直接使用 Maven 主构件和 Gradle 含分类器的子构件`(@TempDir emptyRepo: File) {
        // 测试进程的两个构建工具仓库都在独立临时目录内，远程仓库留空。
        val tmp = File(System.getProperty("java.io.tmpdir"))
        val maven = tmp.resolve("maven/example/aether/root/1")
        val gradle = tmp.resolve("gradle/caches/modules-2/files-2.1/example.aether/child/1")
        val dependency = """
            <dependencies><dependency>
                <groupId>example.aether</groupId><artifactId>child</artifactId><version>1</version>
                <classifier>all</classifier>
            </dependency></dependencies>
        """.trimIndent()
        fun pom(id: String, dependencies: String = "") = """
            <project><modelVersion>4.0.0</modelVersion>
            <groupId>example.aether</groupId><artifactId>$id</artifactId><version>1</version>
            $dependencies</project>
        """.trimIndent()
        val jar = ByteArrayOutputStream().apply {
            JarOutputStream(this).use {
                it.putNextEntry(JarEntry("sample").apply { time = 0 })
                it.write(1)
            }
        }.toByteArray()
        maven.mkdirs()
        val rootJar = maven.resolve("root-1.jar").apply { writeBytes(jar) }
        maven.resolve("root-1.pom").writeText(pom("root", dependency))
        val childPom = pom("child")
        val hash = PrimitiveIO.bytesToHex(MessageDigest.getInstance("SHA-1").digest(jar))
        val childJar = gradle.resolve("$hash/child-1-all.jar").apply {
            parentFile.mkdirs()
            writeBytes(jar)
        }
        gradle.resolve("${PrimitiveIO.getHash(childPom)}/child-1.pom").apply {
            parentFile.mkdirs()
            writeText(childPom)
        }

        val repo = emptyRepo.toURI().toString()
        val resolved = AetherResolver(repo).resolve("example.aether:root:1", listOf(DependencyScope.COMPILE), true, true)
        assertEquals(setOf(rootJar, childJar), resolved.toSet())
        assertTrue(RuntimeCache.repository(repo).walk().none { it.extension == "jar" || it.extension == "pom" })
        assertEquals(2, maven.walk().count { it.isFile })
        assertEquals(2, gradle.walk().count { it.isFile })
    }

    @Test
    fun `四种布局中同一模块的不同版本使用相同注入键`() {
        val tmp = File(System.getProperty("java.io.tmpdir"))
        val maven = tmp.resolve("maven/example/aether/demo/1/demo-1.jar")
        val gradle = tmp.resolve("gradle/caches/modules-2/files-2.1/example.aether/demo/2/abc123/demo-2.jar")
        val local = RuntimeCache.repository(remote.url).resolve("aether/example/aether/demo/3/demo-3.jar")
        val instance = File("libraries/example/aether/demo/4/demo-4.jar")
        for (source in listOf(maven, gradle, local, instance)) {
            assertEquals("example.aether:demo", AetherResolver.moduleId(source))
        }
    }

    @Test
    fun `同一加载器保留主包和分类包且不会重复注入其他版本`() {
        val tmp = File(System.getProperty("java.io.tmpdir"))
        val main = tmp.resolve("maven/example/aether/demo/1/demo-1.jar")
        val classified = tmp.resolve("gradle/caches/modules-2/files-2.1/example.aether/demo/1/abc123/demo-1-all.jar")
        val before = CacheStatistics.snapshot()
        CacheStatistics.candidate(main, true)
        CacheStatistics.candidate(classified, false)
        assertEquals(before, CacheStatistics.snapshot(), "仅探测出候选文件还不算命中")
        val previous = IsolatedClassLoader.INSTANCE
        val isolated = PrimitiveSettings.IS_ISOLATED_MODE
        IsolatedClassLoader(emptyArray(), javaClass.classLoader).use { loader ->
            try {
                IsolatedClassLoader.INSTANCE = loader
                PrimitiveSettings.IS_ISOLATED_MODE = true
                for (file in listOf(main, classified)) {
                    file.parentFile.mkdirs()
                    JarOutputStream(file.outputStream()).use { it.putNextEntry(JarEntry(file.name)) }
                    assertSame(loader, AetherResolver.inject(file, emptyList(), true))
                }
                assertNull(AetherResolver.inject(File("libraries/example/aether/demo/2/demo-2-all.jar"), emptyList(), true))
                assertEquals(listOf(main, classified), loader.getURLs().map { File(it.toURI()) })
                val expected = Regex("(?:Maven|Gradle) 命中 (\\d+)").replace(before) {
                    it.value.substringBeforeLast(' ') + " " + (it.groupValues[1].toInt() + 1)
                }
                assertEquals(expected, CacheStatistics.snapshot())
            } finally {
                PrimitiveSettings.IS_ISOLATED_MODE = isolated
                IsolatedClassLoader.INSTANCE = previous
            }
        }
    }

    @Test
    fun `解析失败时保留坐标但不传播仓库地址及原始异常链`(@TempDir local: File) {
        val resolver = resolver("resolveArtifact") {
            throw ArtifactResolutionException(emptyList(), local.toURI().toString(), IOException(local.absolutePath))
        }
        val error = assertThrows(RuntimeException::class.java) {
            resolver.resolve("example:demo:1", emptyList(), false, true)
        }
        assertTrue(error.message!!.contains("example:demo"))
        val reason = checkNotNull(error.cause)
        assertFalse(reason.message!!.contains(local.name))
        assertNull(reason.cause)
        assertTrue(reason.suppressed.isEmpty())
    }
}
