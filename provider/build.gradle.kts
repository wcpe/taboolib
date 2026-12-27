import java.io.BufferedOutputStream
import java.util.Properties
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.Directory
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.Remapper

buildscript {
    repositories {
        mavenCentral()
    }
    dependencies {
        // Shadow 9 不再向脚本类路径暴露未重定位的 ASM，提供者构建脚本显式声明。
        classpath("org.ow2.asm:asm:9.9")
        classpath("org.ow2.asm:asm-commons:9.9")
    }
}

// 共享模式提供者插件：合并本仓库构建的框架模块（保持 taboolib.* 原包名），
// 按 TabooLib 共享规则把 Kotlin / 协程引用重定位到版本号命名空间，
// 供各 release 作为可手动安装/更新的 TabooLibProvider-<version>.jar 发布。
// 核心模块与业务工具模块的选择与 TabooLibProvider 保持一致；模块自带的初始化入口
// 从各模块源码资源读取，生成 bundled.properties，避免手工维护初始化清单。
// core 模块是两种平台提供者共用的引导集合。
val coreModulePaths = listOf(
    ":common",
    ":common-env",
    ":common-util",
    ":common-legacy-api",
    ":common-platform-api",
    ":common-reflex"
)

val providerModulePaths = coreModulePaths + listOf(
    ":module:basic:basic-configuration",
    ":module:basic:basic-submit-chain",
    ":module:bukkit:bukkit-hook",
    ":module:bukkit:bukkit-ui",
    ":module:bukkit:bukkit-ui:bukkit-ui-12100",
    ":module:bukkit:bukkit-ui:bukkit-ui-legacy",
    ":module:bukkit:bukkit-util",
    ":module:bukkit:bukkit-xseries",
    ":module:bukkit-nms",
    ":module:bukkit-nms:bukkit-nms-stable",
    ":module:bukkit-nms:bukkit-nms-tag",
    ":module:bukkit-nms:bukkit-nms-tag:bukkit-nms-tag-modern",
    ":module:bukkit-nms:bukkit-nms-tag:bukkit-nms-tag-legacy",
    ":module:minecraft:minecraft-chat",
    ":module:minecraft:minecraft-command-helper",
    ":module:minecraft:minecraft-i18n",
    ":module:minecraft:minecraft-kether",
    ":platform:platform-bukkit",
    ":platform:platform-bukkit-impl"
)

// Velocity 提供者变体：核心模块 + Velocity 平台实现 + incision（织入模块）。
// 模块清单须覆盖 Velocity 消费者会声明的模块，否则消费者构造期会走模块补全重复加载。
val providerVelocityModulePaths = coreModulePaths + listOf(
    ":platform:platform-velocity",
    ":platform:platform-velocity-impl",
    ":module:incision"
)

// env.properties 的 bundled-modules 只登记非 core 模块（core 模块属于默认引导集合）。
val bundledModuleNames = listOf(
    "basic-configuration",
    "basic-submit-chain",
    "bukkit-hook",
    "bukkit-nms",
    "bukkit-nms-stable",
    "bukkit-nms-tag",
    "bukkit-nms-tag-legacy",
    "bukkit-nms-tag-modern",
    "bukkit-ui",
    "bukkit-ui-12100",
    "bukkit-ui-legacy",
    "bukkit-util",
    "bukkit-xseries",
    "minecraft-chat",
    "minecraft-command-helper",
    "minecraft-i18n",
    "minecraft-kether",
    "platform-bukkit",
    "platform-bukkit-impl"
)

val velocityBundledModuleNames = listOf(
    "incision",
    "platform-velocity",
    "platform-velocity-impl"
)

fun providerInitFiles(modulePaths: List<String>) = modulePaths.map { path ->
    project(path).file("src/main/resources/META-INF/taboolib/extra.properties")
}

val providerDefaultResources = mapOf(
    "kether.yml" to project(":module:minecraft:minecraft-kether").file("src/main/resources/kether.yml"),
    "datasource.yml" to project(":module:database").file("src/main/resources/datasource.yml")
)

/**
 * 注册一份提供者元数据生成任务。
 *
 * @param platform `bukkit` 生成 plugin.yml；`velocity` 生成 velocity-plugin.json（不含 plugin.yml，
 *                 Velocity 会拒绝带 plugin.yml 的插件 jar）
 */
fun registerProviderMetadataTask(
    taskName: String,
    outputDirProvider: Provider<Directory>,
    modulePaths: List<String>,
    bundledNames: List<String>,
    platform: String,
): TaskProvider<Task> = tasks.register(taskName) {
    val outputDir = outputDirProvider
    val versionText = project.version.toString()
    val initSources = providerInitFiles(modulePaths)
    outputs.dir(outputDir)
    inputs.property("version", versionText)
    inputs.property("platform", platform)
    inputs.property("bundled", bundledNames.joinToString(","))
    if (platform == "bukkit") {
        inputs.files(providerDefaultResources.values)
    }
    doLast {
        val root = outputDir.get().asFile
        root.deleteRecursively()
        fun writeText(path: String, text: String) {
            val target = root.resolve(path)
            target.parentFile.mkdirs()
            target.writeText(text, Charsets.UTF_8)
        }

        fun priority(className: String): Int = when {
            className == "common.env.RuntimeEnv" -> 0
            className.startsWith("common.inject.") || className.startsWith("common.io.") -> 1
            className.startsWith("common.platform.") -> 2
            className.startsWith("module.nms.") -> 3
            else -> 10
        }

        val inits = linkedMapOf<String, String>()
        initSources.filter { it.isFile }.forEach { file ->
            val props = Properties()
            file.inputStream().use { props.load(it) }
            val method = props.getProperty("main-method")?.trim()
            val classes = props.getProperty("main", "").split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (method != null && classes.isNotEmpty()) {
                classes.forEach { inits.put(it, method) }
            }
        }
        val bundledLines = inits.entries
            .sortedWith(compareBy({ priority(it.key) }, { it.key }))
            .joinToString("\n") { "${it.key}=${it.value}" }

        if (platform == "velocity") {
            writeText("velocity-plugin.json", """
                |{
                |  "id": "taboolib",
                |  "name": "TabooLib",
                |  "version": "$versionText",
                |  "description": "TabooLib 共享运行时提供者插件（Velocity，taboolib.* 原包名，供其它插件复用）",
                |  "authors": ["WCPE"],
                |  "main": "taboolib.platform.VelocityPlugin"
                |}
                |""".trimMargin())
        } else {
            writeText("plugin.yml", """
                |# 由 TabooLib 构建插件生成
                |
                |name: TabooLib
                |main: taboolib.platform.BukkitPlugin
                |version: $versionText
                |authors:
                |  - 'WCPE'
                |api-version: 1.13
                |description: TabooLib 共享运行时提供者插件（taboolib.* 原包名，供其它插件复用）
                |folia-supported: true
                |""".trimMargin())
        }

        writeText("META-INF/taboolib/env.properties", """
            |# 由 TabooLib 构建插件生成
            |
            |debug=false
            |force-download-in-dev=true
            |repo-central=https://maven.aliyun.com/repository/central
            |repo-taboolib=https://repo.wcpe.top/repository/maven-public/
            |file-libs=libraries
            |file-assets=assets
            |enable-legacy-dependency-resolver=false
            |enable-isolated-classloader=false
            |disable-on-skipped-version=true
            |disable-on-unsupported-version=true
            |disable-when-primitive-loader-error=false
            |module=
            |bundled-modules=${bundledNames.joinToString(",")}
            |""".trimMargin())

        writeText("META-INF/taboolib/version.properties", """
            |# 由 TabooLib 构建插件生成
            |
            |kotlin=2.3.21
            |kotlin-coroutines=1.8.1
            |taboolib=$versionText
            |skip-kotlin-download=false
            |skip-kotlin-relocate=false
            |skip-taboolib-relocate=true
            |""".trimMargin())

        writeText("META-INF/taboolib/extra.properties", """
            |main=common.env.RuntimeEnv
            |main-method=init
            |""".trimMargin())

        writeText("META-INF/taboolib/bundled.properties", bundledLines + "\n")
        if (platform == "bukkit") {
            providerDefaultResources.forEach { (name, file) ->
                if (file.isFile) {
                    writeText(name, file.readText(Charsets.UTF_8))
                }
            }
        }
    }
}

val providerMetadataDir = layout.buildDirectory.dir("generated/provider-resources")
val providerVelocityMetadataDir = layout.buildDirectory.dir("generated/provider-velocity-resources")

val generateProviderMetadata = registerProviderMetadataTask(
    "generateProviderMetadata", providerMetadataDir, providerModulePaths, bundledModuleNames, "bukkit"
)
val generateProviderVelocityMetadata = registerProviderMetadataTask(
    "generateProviderVelocityMetadata", providerVelocityMetadataDir, providerVelocityModulePaths, velocityBundledModuleNames, "velocity"
)

/**
 * 提供者打包任务：只重定位 Kotlin / 协程引用，保留 taboolib.* 原包名。
 * 规则与 TabooLibGradle 插件的 shared 提供者保持一致（kotlin2321 / coroutines181）。
 */
abstract class ProviderJarTask : DefaultTask() {
    @get:InputFiles
    abstract val sourceJars: ConfigurableFileCollection

    @get:InputDirectory
    abstract val metadataDir: DirectoryProperty

    @get:OutputFile
    abstract val outputJar: RegularFileProperty

    // @com.velocitypowered.api.plugin.Plugin 注解里的构建期占位符（来自 platform-velocity 源码），
    // 打包提供者时按实际值替换（与 TabooLib Gradle 插件的 PluginAnnotationVisitor 行为一致）。
    @get:Input
    abstract val pluginId: Property<String>

    @get:Input
    abstract val pluginName: Property<String>

    @get:Input
    abstract val pluginVersion: Property<String>

    private val skipKotlinAnnotations = listOf(
        "kotlin/annotation/Repeatable",
        "kotlin/annotation/Retention",
        "kotlin/annotation/Target",
        "kotlin/jvm/JvmField",
        "kotlin/jvm/JvmInline",
        "kotlin/jvm/JvmStatic",
        "kotlin/jvm/PurelyImplements",
        "kotlin/Metadata",
        "kotlin/Deprecated",
        "kotlin/ReplaceWith"
    )

    private inner class ProviderRemapper : Remapper() {
        override fun map(internalName: String): String {
            if (skipKotlinAnnotations.any { internalName.startsWith(it) }) {
                return internalName
            }
            if (internalName.startsWith("kotlin/")) {
                return "kotlin2321/" + internalName.substring("kotlin/".length)
            }
            if (internalName.startsWith("kotlinx/coroutines/")) {
                return "kotlin2321x/coroutines181/" + internalName.substring("kotlinx/coroutines/".length)
            }
            return internalName
        }

        override fun mapValue(value: Any?): Any? {
            if (value is String) {
                if (value.startsWith("kotlin.")) {
                    return "kotlin2321." + value.substring("kotlin.".length)
                }
                if (value.startsWith("kotlinx.coroutines.")) {
                    return "kotlin2321x.coroutines181." + value.substring("kotlinx.coroutines.".length)
                }
            }
            return super.mapValue(value)
        }
    }

    private fun remapClass(bytes: ByteArray): ByteArray {
        val reader = ClassReader(bytes)
        val writer = ClassWriter(0)
        val remapper = ClassRemapper(writer, ProviderRemapper())
        // 仅替换 Velocity 插件注解中的占位符，其余类原样透传（重定位交给 ClassRemapper）。
        val annotationRewriter = object : ClassVisitor(Opcodes.ASM9, remapper) {
            override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                val delegate = super.visitAnnotation(descriptor, visible)
                if (delegate != null && descriptor == "Lcom/velocitypowered/api/plugin/Plugin;") {
                    return object : AnnotationVisitor(Opcodes.ASM9, delegate) {
                        override fun visit(name: String?, value: Any?) {
                            if (value is String) {
                                super.visit(
                                    name, value
                                        .replace("@plugin_id@", pluginId.get())
                                        .replace("@plugin_name@", pluginName.get())
                                        .replace("@plugin_version@", pluginVersion.get())
                                )
                            } else {
                                super.visit(name, value)
                            }
                        }
                    }
                }
                return delegate
            }
        }
        reader.accept(annotationRewriter, 0)
        return writer.toByteArray()
    }

    @TaskAction
    fun buildJar() {
        val output = outputJar.get().asFile
        output.parentFile.mkdirs()
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
        }
        JarOutputStream(BufferedOutputStream(output.outputStream()), manifest).use { out ->
            val written = mutableSetOf("META-INF/MANIFEST.MF")
            fun addEntry(name: String, bytes: ByteArray?) {
                if (name in written) return
                if (name.endsWith("/")) {
                    out.putNextEntry(ZipEntry(name))
                    out.closeEntry()
                    written.add(name)
                    return
                }
                out.putNextEntry(ZipEntry(name))
                if (bytes != null) out.write(bytes)
                out.closeEntry()
                written.add(name)
            }

            val metadataRoot = metadataDir.get().asFile
            metadataRoot.walkTopDown().forEach { file ->
                if (file.isFile) {
                    val relative = file.relativeTo(metadataRoot).invariantSeparatorsPath
                    addEntry(relative, file.readBytes())
                }
            }

            sourceJars.files.sortedBy { it.name }.forEach { source ->
                ZipFile(source).use { zip ->
                    zip.entries().asSequence().forEach { entry ->
                        val name = entry.name
                        if (entry.isDirectory) {
                            addEntry(name, null)
                        } else {
                            val bytes = zip.getInputStream(entry).use { it.readBytes() }
                            val outputBytes = if (name.endsWith(".class")) remapClass(bytes) else bytes
                            addEntry(name, outputBytes)
                        }
                    }
                }
            }
        }
    }
}

val providerJar = tasks.register<ProviderJarTask>("providerJar") {
    group = "build"
    description = "合并框架模块并生成 release 附带的 TabooLibProvider-<version>.jar"
    outputJar.set(layout.buildDirectory.file("libs/TabooLibProvider-${project.version}.jar"))
    metadataDir.set(providerMetadataDir)
    pluginId.set("taboolib")
    pluginName.set("TabooLib")
    pluginVersion.set(project.version.toString())
    dependsOn(generateProviderMetadata)
    val sourceFiles = providerModulePaths.map { path ->
        val module = project(path)
        val moduleJar = module.tasks.named<org.gradle.api.tasks.bundling.Jar>("jar")
        val moduleShadowJar = module.tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar")
        dependsOn(moduleJar)
        dependsOn(moduleShadowJar)
        moduleShadowJar.configure { dependsOn(moduleJar) }
        moduleShadowJar.flatMap { it.archiveFile }
    }
    sourceJars.from(sourceFiles)
}

// Velocity 版共享提供者插件：与 Bukkit 变体同源，但描述符为 velocity-plugin.json，
// 打包核心模块 + Velocity 平台实现 + incision。
val providerVelocityJar = tasks.register<ProviderJarTask>("providerVelocityJar") {
    group = "build"
    description = "合并框架模块并生成 Velocity 版共享提供者插件 TabooLibProvider-Velocity-<version>.jar"
    outputJar.set(layout.buildDirectory.file("libs/TabooLibProvider-Velocity-${project.version}.jar"))
    metadataDir.set(providerVelocityMetadataDir)
    pluginId.set("taboolib")
    pluginName.set("TabooLib")
    pluginVersion.set(project.version.toString())
    dependsOn(generateProviderVelocityMetadata)
    val sourceFiles = providerVelocityModulePaths.map { path ->
        val module = project(path)
        val moduleJar = module.tasks.named<org.gradle.api.tasks.bundling.Jar>("jar")
        val moduleShadowJar = module.tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar")
        dependsOn(moduleJar)
        dependsOn(moduleShadowJar)
        moduleShadowJar.configure { dependsOn(moduleJar) }
        moduleShadowJar.flatMap { it.archiveFile }
    }
    sourceJars.from(sourceFiles)
}

tasks.named("build") {
    dependsOn(providerJar)
    dependsOn(providerVelocityJar)
}

// 提供者使用独立坐标发布，避免与普通框架模块的发布构件混淆。
val providerPublicationVersion = project.version.toString().let { version ->
    if ((project.hasProperty("devLocal") || project.hasProperty("dev")) && !version.endsWith("-local")) {
        "$version-local"
    } else {
        version
    }
}

publishing {
    repositories {
        val releaseRepository = "https://maven.wcpe.top/repository/maven-tabooproject-release/"
        val snapshotRepository = "https://maven.wcpe.top/repository/maven-snapshots/"
        maven {
            name = "wcpe"
            url = uri(if (providerPublicationVersion.endsWith("-SNAPSHOT")) snapshotRepository else releaseRepository)
            credentials {
                username = project.findProperty("wcpeUsername").toString()
                password = project.findProperty("wcpePassword").toString()
            }
            authentication {
                create<org.gradle.authentication.http.BasicAuthentication>("basic")
            }
        }
        mavenLocal()
    }
    publications {
        create<org.gradle.api.publish.maven.MavenPublication>("maven") {
            groupId = project.group.toString()
            artifactId = "provider"
            version = providerPublicationVersion
            artifact(providerJar)
            pom {
                name.set("TabooLibProvider")
                description.set("TabooLib 共享运行时提供者插件")
            }
        }
    }
}
