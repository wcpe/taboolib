package taboolib.common.env.aether

import org.eclipse.aether.DefaultRepositorySystemSession
import org.eclipse.aether.RepositorySystem
import org.eclipse.aether.repository.RemoteRepository
import org.eclipse.aether.resolution.ArtifactRequest
import org.eclipse.aether.resolution.ArtifactResult
import org.eclipse.aether.resolution.DependencyRequest
import org.eclipse.aether.resolution.DependencyResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import taboolib.common.env.DependencyScope
import java.io.File
import java.lang.reflect.Proxy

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
}
