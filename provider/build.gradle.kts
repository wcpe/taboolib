import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.util.Properties
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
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

dependencies {
    // 旧容器从主类包名推导回调地址，保留 Bukkit 兼容入口。
    compileOnly(project(":common"))
    compileOnly(project(":platform:platform-bukkit"))
    compileOnly("ink.ptms.core:v12104:12104:universal")
    testImplementation(project(":common"))
    testImplementation("org.yaml:snakeyaml:2.6")
}

// 四种插件描述符共用一份引导和平台服务，独立应用使用自己的 App 入口。
val coreModulePaths = listOf(
    ":common",
    ":common-env",
    ":common-util",
    ":common-legacy-api",
    ":common-platform-api"
)

val providerModulePaths = coreModulePaths + listOf(
    // 显式登记内嵌的反射库，补全模块须与引导模块共用这一份映射器和类缓存。
    ":common-reflex",
    ":module:basic:basic-configuration",
    ":module:basic:basic-submit-chain",
    ":module:minecraft:minecraft-chat",
    ":module:minecraft:minecraft-i18n",
    ":platform:platform-bukkit",
    ":platform:platform-bukkit-impl",
    ":platform:platform-bungee",
    ":platform:platform-bungee-impl",
    ":platform:platform-velocity",
    ":platform:platform-velocity-impl",
    ":platform:platform-afybroker"
)

// 保留原有平台的默认模块范围。只有宿主对应的补充包才会加入类路径、扫描和初始化。
val bukkitModules = listOf(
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
    ":module:minecraft:minecraft-command-helper",
    ":module:minecraft:minecraft-kether"
)
val velocityModules = listOf(":module:incision")

fun moduleNames(paths: List<String>) = paths.map { it.substringAfterLast(':') }.sorted().joinToString(",")

val providerDefaultResources = mapOf(
    "kether.yml" to project(":module:minecraft:minecraft-kether").file("src/main/resources/kether.yml"),
    "datasource.yml" to project(":module:database").file("src/main/resources/datasource.yml")
)

val providerMetadataDir = layout.buildDirectory.dir("generated/provider-resources")
val generateProviderMetadata = tasks.register("generateProviderMetadata") {
    val outputDir = providerMetadataDir
    val versionText = project.version.toString()
    val coreNames = moduleNames(coreModulePaths)
    val bundledNames = moduleNames(providerModulePaths - coreModulePaths.toSet())
    val bukkitNames = moduleNames(bukkitModules)
    val velocityNames = moduleNames(velocityModules)
    outputs.dir(outputDir)
    inputs.property("version", versionText)
    inputs.property("core", coreNames)
    inputs.property("bundled", bundledNames)
    inputs.property("bukkit", bukkitNames)
    inputs.property("velocity", velocityNames)
    inputs.files(providerDefaultResources.values)
    doLast {
        val root = outputDir.get().asFile
        root.deleteRecursively()
        fun writeText(path: String, text: String) {
            val target = root.resolve(path)
            target.parentFile.mkdirs()
            target.writeText(text, Charsets.UTF_8)
        }

        writeText("velocity-plugin.json", """
            |{
            |  "id": "taboolib",
            |  "name": "TabooLib",
            |  "version": "$versionText",
            |  "description": "TabooLib 共享运行时提供者插件",
            |  "authors": ["WCPE"],
            |  "main": "taboolib.platform.VelocityPlugin"
            |}
            |""".trimMargin())
        writeText("plugin.yml", """
            |name: TabooLib
            |main: top.wcpe.shared.taboolib.platform.BukkitPlugin
            |version: $versionText
            |authors: [WCPE]
            |api-version: 1.13
            |description: TabooLib 共享运行时提供者插件
            |folia-supported: true
            |commands:
            |  taboolib:
            |    description: 查看共享框架、消费者、模块和启动缓存统计
            |    usage: /taboolib [help|version|plugins|modules|cache]
            |    permission: taboolib.diagnostics
            |permissions:
            |  taboolib.diagnostics:
            |    description: 查看本机共享运行时诊断
            |    default: op
            |""".trimMargin())
        for ((name, entry) in mapOf("bungee.yml" to "BungeePlugin", "broker.yml" to "AfyBrokerPlugin")) {
            writeText(name, """
                |name: TabooLib
                |main: taboolib.platform.$entry
                |version: $versionText
                |author: WCPE
                |description: TabooLib 共享运行时提供者插件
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
            |bundled-core=$coreNames
            |bundled-modules=$bundledNames
            |bundled-modules.BUKKIT=$bukkitNames
            |bundled-modules.VELOCITY=$velocityNames
            |""".trimMargin())

        writeText("META-INF/taboolib/version.properties", """
            |# 由 TabooLib 构建插件生成
            |
            |kotlin=2.3.21
            |kotlin-coroutines=1.8.1
            |kotlin-relocation=shared
            |taboolib=$versionText
            |skip-kotlin-download=false
            |skip-kotlin-relocate=false
            |skip-taboolib-relocate=true
            |""".trimMargin())

        writeText("META-INF/taboolib/extra.properties", """
            |main=common.env.RuntimeEnv
            |main-method=init
            |""".trimMargin())

        providerDefaultResources.forEach { (name, file) -> writeText(name, file.readText(Charsets.UTF_8)) }
    }
}

/**
 * 提供者打包任务保留 taboolib.* 原包名，重定位 Kotlin、协程及框架内部的 ASM 引用。
 * 共享消费者与提供者共用固定私有包名，版本号只决定启动时解析的依赖。
 */
abstract class ProviderJarTask : DefaultTask() {
    @get:InputFiles
    abstract val sourceJars: ConfigurableFileCollection

    @get:InputFiles
    abstract val bukkitJars: ConfigurableFileCollection

    @get:InputFiles
    abstract val velocityJars: ConfigurableFileCollection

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

    private inner class ProviderRemapper(className: String) : Remapper(Opcodes.ASM9) {
        // Reflex 和 Incision 使用引导器准备的 ASM 9，避免代理自带旧 ASM 覆盖类访问器。
        private val frameworkAsm = className.startsWith("taboolib/library/reflex/") ||
            className.startsWith("taboolib/module/incision/")

        override fun map(internalName: String): String {
            if (skipKotlinAnnotations.any { internalName.startsWith(it) }) {
                return internalName
            }
            if (frameworkAsm && internalName.startsWith("org/objectweb/asm/")) {
                return "org/objectweb/asm9/" + internalName.removePrefix("org/objectweb/asm/")
            }
            if (internalName.startsWith("kotlin/") || internalName.startsWith("kotlinx/coroutines/")) {
                return "taboolib/$internalName"
            }
            return internalName
        }

        override fun mapValue(value: Any?): Any? {
            if (value is String) {
                if (frameworkAsm && value.startsWith("org.objectweb.asm.")) {
                    return "org.objectweb.asm9." + value.removePrefix("org.objectweb.asm.")
                }
                if (value.startsWith("kotlin.") || value.startsWith("kotlinx.coroutines.")) {
                    return "taboolib.$value"
                }
            }
            return super.mapValue(value)
        }
    }

    // d2 中记录 JVM 类型和方法描述符。d1 是序列化数据，不能做字符串替换。
    private val kotlinDescriptor = Regex("L(kotlin(?:x/coroutines)?/[^;]+);")

    private fun remapKotlinMetadata(delegate: AnnotationVisitor, mapping: ProviderRemapper): AnnotationVisitor {
        return object : AnnotationVisitor(Opcodes.ASM9, delegate) {
            override fun visitArray(name: String?): AnnotationVisitor? {
                val array = super.visitArray(name)
                if (name != "d2" || array == null) return array
                return object : AnnotationVisitor(Opcodes.ASM9, array) {
                    override fun visit(key: String?, value: Any?) {
                        val mapped = if (value is String && "Lkotlin" in value) {
                            kotlinDescriptor.replace(value) { "L${mapping.map(it.groupValues[1])};" }
                        } else value
                        super.visit(key, mapped)
                    }
                }
            }
        }
    }

    private fun remapClass(bytes: ByteArray): ByteArray {
        val reader = ClassReader(bytes)
        val writer = ClassWriter(0)
        val mapping = ProviderRemapper(reader.className)
        val remapper = ClassRemapper(writer, mapping)
        val annotationRewriter = object : ClassVisitor(Opcodes.ASM9, remapper) {
            override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                val delegate = super.visitAnnotation(descriptor, visible)
                if (delegate != null && descriptor == "Lkotlin/Metadata;") {
                    return remapKotlinMetadata(delegate, mapping)
                }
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

    // 固定时间和遍历顺序，保证相同输入的补充包可复用运行时缓存。
    private fun JarOutputStream.addEntry(name: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(name).apply { time = 0L })
        write(bytes)
        closeEntry()
    }

    // 直接读取将要合并的构件。主包与平台补充包分别收集初始化入口，不能用同名资源去重。
    private fun JarOutputStream.merge(jars: ConfigurableFileCollection, written: MutableSet<String>): Map<String, String> {
        val inits = sortedMapOf<String, String>(compareBy({ initPriority(it) }, { it }))
        for (source in jars.files.sortedBy { it.name }) {
            ZipFile(source).use { zip ->
                for (entry in zip.entries()) {
                    if (entry.isDirectory) continue
                    val name = entry.name
                    if (name == "META-INF/taboolib/extra.properties") {
                        val props = Properties()
                        zip.getInputStream(entry).use { props.load(it) }
                        val method = props.getProperty("main-method", "").trim()
                        val classes = props.getProperty("main", "").split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        check(method.isNotEmpty() && classes.isNotEmpty()) { "$source 的模块初始化入口不完整" }
                        for (cls in classes) {
                            val previous = inits.put(cls, method)
                            check(previous == null || previous == method) { "$source 的模块初始化方法冲突：$cls" }
                        }
                        continue
                    }
                    if (!written.add(name)) {
                        check(!name.endsWith(".class")) { "提供者包含重复类 $name，来源 $source" }
                        continue
                    }
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    addEntry(name, if (name.endsWith(".class")) remapClass(bytes) else bytes)
                }
            }
        }
        return inits
    }

    private fun initPriority(name: String) = when {
        name == "common.env.RuntimeEnv" -> 0
        name.startsWith("common.inject.") || name.startsWith("common.io.") -> 1
        name.startsWith("common.platform.") -> 2
        name == "common.ProviderModules" -> 3
        else -> 4
    }

    private fun platformJar(jars: ConfigurableFileCollection): ByteArray {
        val buffer = ByteArrayOutputStream()
        JarOutputStream(buffer).use { out ->
            val inits = out.merge(jars, mutableSetOf("META-INF/MANIFEST.MF"))
            if (inits.isNotEmpty()) {
                // 运行时 loadFile 按 extra.properties 的约定调用同一方法名下的全部入口。
                val method = inits.values.distinct().singleOrNull()
                    ?: error("同一平台补充包存在不同的初始化方法：$inits")
                val text = "main=${inits.keys.joinToString(",")}\nmain-method=$method\n"
                out.addEntry("META-INF/taboolib/extra.properties", text.toByteArray())
            }
        }
        return buffer.toByteArray()
    }

    @TaskAction
    fun buildJar() {
        val output = outputJar.get().asFile
        output.parentFile.mkdirs()
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
        }
        JarOutputStream(BufferedOutputStream(output.outputStream())).use { out ->
            val written = mutableSetOf("META-INF/MANIFEST.MF")
            out.addEntry("META-INF/MANIFEST.MF", ByteArrayOutputStream().apply { manifest.write(this) }.toByteArray())
            val root = metadataDir.get().asFile
            // Velocity 顺序读取 JAR，先写描述符，避免它遍历大型类文件和补充包。
            val order = compareBy<File>({ it.name != "velocity-plugin.json" }, { it.relativeTo(root).invariantSeparatorsPath })
            root.walkTopDown().filter { it.isFile }.sortedWith(order).forEach { file ->
                val name = file.relativeTo(root).invariantSeparatorsPath
                written.add(name)
                out.addEntry(name, file.readBytes())
            }
            val inits = out.merge(sourceJars, written)
            val bundled = inits.entries.joinToString("\n", postfix = "\n") { "${it.key}=${it.value}" }
            out.addEntry("META-INF/taboolib/bundled.properties", bundled.toByteArray())
            // 内部库不放在 META-INF/taboolib/，防止共享消费者把它们当作框架资源逐份读入内存。
            out.addEntry("META-INF/libraries/taboolib/BUKKIT.jar", platformJar(bukkitJars))
            out.addEntry("META-INF/libraries/taboolib/VELOCITY.jar", platformJar(velocityJars))
        }
    }
}

// 从任务输出取文件，保留 Gradle 的构建依赖，确保只合并重定位后的构件。
fun providerJars(paths: List<String>) = paths.map { path ->
    project(path).tasks.named<ShadowJar>("shadowJar").flatMap { it.archiveFile }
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
    sourceJars.from(tasks.named<Jar>("jar").flatMap { it.archiveFile })
    sourceJars.from(providerJars(providerModulePaths))
    bukkitJars.from(providerJars(bukkitModules))
    velocityJars.from(providerJars(velocityModules))
}

// 常规归档只含引导代码。安装目录只保留完整的通用提供者。
tasks.named<ShadowJar>("shadowJar") {
    enabled = false
}
tasks.named<Jar>("sourcesJar") {
    destinationDirectory.set(layout.buildDirectory.dir("plain-libs"))
}
tasks.named("assemble") {
    dependsOn(providerJar)
}

tasks.test {
    val artifact = providerJar.flatMap { it.outputJar }
    inputs.file(artifact)
    systemProperty("taboolib.provider.version", project.version.toString())
    systemProperty("taboolib.provider.jar", artifact.get().asFile.absolutePath)
    systemProperty("taboolib.cache.root", temporaryDir.resolve("runtime").absolutePath)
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
