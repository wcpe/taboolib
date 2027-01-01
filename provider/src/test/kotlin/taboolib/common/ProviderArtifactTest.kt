package taboolib.common

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.io.File
import java.util.Properties
import java.util.zip.CRC32
import java.util.zip.ZipFile

/** 直接验证交付的通用包，不从构建脚本推导期望内容。 */
class ProviderArtifactTest {

    private val artifact = File(System.getProperty("taboolib.provider.jar"))
    private val version = System.getProperty("taboolib.provider.version")
    private val descriptors = mapOf(
        "plugin.yml" to "Bukkit",
        "bungee.yml" to "Bungee",
        "velocity-plugin.json" to "Velocity",
        "broker.yml" to "AfyBroker"
    )

    @Test
    fun `四个平台的描述符指向正确入口并包含对应实现`() {
        assertEquals("TabooLibProvider-$version.jar", artifact.name)
        val yaml = Yaml(SafeConstructor(LoaderOptions().apply { isAllowDuplicateKeys = false }))
        ZipFile(artifact).use { jar ->
            for ((name, platform) in descriptors) {
                val main = if (platform == "Bukkit") "top.wcpe.shared.taboolib.platform.BukkitPlugin" else "taboolib.platform.${platform}Plugin"
                jar.requireEntries(name)
                val descriptor = jar.getInputStream(jar.getEntry(name)).bufferedReader().use { reader ->
                    if (platform == "Velocity") {
                        val json = JsonParser.parseReader(reader).asJsonObject
                        assertEquals("taboolib", json["id"].asString)
                        listOf("name", "version", "main").associateWith { json[it].asString }
                    } else {
                        yaml.load<Map<String, Any>>(reader)
                    }
                }
                assertEquals("TabooLib", descriptor["name"], name)
                assertEquals(version, descriptor["version"], name)
                assertEquals(main, descriptor["main"], name)
                if (platform == "Bukkit") assertEquals(true, descriptor["folia-supported"], name)
                jar.requireEntries(main.replace('.', '/') + ".class")
                for (kind in listOf("Plugin", "Adapter", "IO", "Executor", "Command", "Listener", "OpenContainer")) {
                    jar.requireEntries("taboolib/platform/$platform$kind.class")
                }
            }
        }
    }

    @Test
    fun `引导顺序和运行配置符合共享提供者约定`() {
        ZipFile(artifact).use { jar ->
            val versions = jar.properties("version")
            assertEquals(version, versions["taboolib"])
            assertEquals("2.3.21", versions["kotlin"])
            assertEquals("1.8.1", versions["kotlin-coroutines"])
            assertEquals("shared", versions["kotlin-relocation"])
            assertEquals("true", versions["skip-taboolib-relocate"])
            assertEquals("false", versions["skip-kotlin-download"])
            assertEquals("false", versions["skip-kotlin-relocate"])

            val env = jar.properties("env")
            assertFalse(env.values.any { "/home/" in it } || env["repo-taboolib"].orEmpty().startsWith("file:"))
            assertEquals("", env["module"])
            assertEquals("false", env["enable-isolated-classloader"])
            val modules = listOf(
                "basic-configuration", "basic-submit-chain", "common-reflex", "minecraft-chat", "minecraft-i18n",
                "platform-bukkit", "platform-bukkit-impl", "platform-bungee", "platform-bungee-impl",
                "platform-velocity", "platform-velocity-impl", "platform-afybroker"
            )
            val bukkit = listOf(
                "bukkit-hook", "bukkit-ui", "bukkit-ui-12100", "bukkit-ui-legacy", "bukkit-util", "bukkit-xseries",
                "bukkit-nms", "bukkit-nms-stable", "bukkit-nms-tag", "bukkit-nms-tag-modern", "bukkit-nms-tag-legacy",
                "minecraft-command-helper", "minecraft-kether"
            )
            assertEquals(modules.sorted(), env.getValue("bundled-modules").split(',').sorted())
            assertEquals(bukkit.sorted(), env.getValue("bundled-modules.BUKKIT").split(',').sorted())
            assertEquals("incision", env["bundled-modules.VELOCITY"])
            val hooks = listOf(
                "common.env.RuntimeEnv", "common.inject.ClassVisitorHandler", "common.io.ProjectScannerKt",
                "common.platform.PlatformFactory", "common.ProviderModules"
            )
            assertEquals(hooks.map { it to "init" }, jar.properties("bundled").toList())
        }
    }

    @Test
    fun `主包和补充包完整且没有重复类或内嵌运行库`(@TempDir directory: File) {
        val classes = mutableSetOf<String>()
        ZipFile(artifact).use { jar ->
            jar.verifyEntries(classes)
            jar.requireEntries(
                "META-INF/taboolib/extra.properties", "kether.yml", "datasource.yml",
                "taboolib/common/PrimitiveLoader.class", "taboolib/common/SharedFrameworkCheck.class",
                "taboolib/common/ProviderModules.class", "taboolib/common/LegacyAsmBootstrap.class",
                "taboolib/common/SharedOpenContainer.class", "taboolib/common/OpenAPI.class",
                "top/wcpe/shared/taboolib/common/OpenAPI.class", "taboolib/library/reflex/ClassAnalyser.class",
                "taboolib/module/configuration/Configuration.class", "taboolib/expansion/Chain.class",
                "taboolib/library/reflex/Reflex.class", "taboolib/module/chat/Components.class", "taboolib/module/lang/Language.class"
            )
            for (name in listOf("BUKKIT.jar", "VELOCITY.jar")) {
                val path = "META-INF/libraries/taboolib/$name"
                jar.requireEntries(path)
                val file = directory.resolve(name)
                jar.getInputStream(jar.getEntry(path)).use { input -> file.outputStream().use { input.copyTo(it) } }
                ZipFile(file).use { platform ->
                    platform.verifyEntries(classes)
                    assertFalse(descriptors.keys.any { platform.getEntry(it) != null }, "$name 不应包含平台描述符")
                    if (name == "BUKKIT.jar") {
                        platform.requireEntries(
                            "mapping.json", "taboolib/module/nms/MeteorReflection.class",
                            "taboolib/module/kether/Kether.class", "taboolib/module/ui/ClickListener.class"
                        )
                        assertEquals(mapOf("main" to "module.nms.MeteorReflection", "main-method" to "init"), platform.properties("extra"))
                    } else {
                        platform.requireEntries("taboolib/module/incision/IncisionBootstrap.class")
                    }
                }
            }
        }
    }

    @Test
    fun `共享提供者不携带默认统计实现或可选统计模块`() {
        ZipFile(artifact).use { jar ->
            assertNull(jar.getEntry("taboolib/platform/BukkitMetrics.class"))
            assertNull(jar.getEntry("taboolib/module/metrics/Metrics.class"))
        }
    }

    private fun ZipFile.requireEntries(vararg paths: String) {
        for (path in paths) assertTrue(getEntry(path) != null, "$name 缺少 $path")
    }

    private fun ZipFile.verifyEntries(classes: MutableSet<String>) {
        val runtime = Regex("""(?:taboolib/)?kotlin\d*(?:/jvm/internal/Intrinsics|x/coroutines\d*/(?:CoroutineScope|SupervisorKt))\.class""")
        val seen = mutableSetOf<String>()
        for (entry in entries()) {
            val path = entry.name
            assertTrue(seen.add(path), "$name 条目重复：$path")
            if (path.endsWith(".class")) {
                assertFalse(runtime.matches(path), "$name 不应内嵌运行库：$path")
                assertFalse(path.startsWith("taboolib/module/") && "/test/" in path, "$name 不应包含实机测试类：$path")
                assertTrue(classes.add(path), "$name 与其他包的类重复：$path")
            }
            val checksum = CRC32()
            getInputStream(entry).use { checksum.update(it.readBytes()) }
            assertEquals(entry.crc, checksum.value, "$name 条目损坏：$path")
        }
    }

    private fun ZipFile.properties(key: String): Map<String, String> {
        val path = "META-INF/taboolib/$key.properties"
        requireEntries(path)
        // 解析时保留声明顺序，避免 Properties 覆盖重复键后遗漏错误。
        val result = linkedMapOf<String, String>()
        val parser = object : Properties() {
            override fun put(key: Any, value: Any): Any? {
                assertFalse(result.containsKey(key.toString()), "$path 重复声明 $key")
                result[key.toString()] = value.toString()
                return super.put(key, value)
            }
        }
        getInputStream(getEntry(path)).bufferedReader().use { parser.load(it) }
        return result
    }
}
