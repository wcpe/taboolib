import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import java.util.Properties

// 共享模式提供者插件：合并本仓库构建的框架模块（保持 taboolib.* 原包名），
// 供各 release 作为可手动安装/更新的 TabooLibProvider-<version>.jar 发布。
// 核心模块与业务工具模块的选择与 TabooLibProvider 保持一致；模块自带的初始化入口
// 从各模块源码资源读取，生成 bundled.properties，避免手工维护初始化清单。
val providerModulePaths = listOf(
    ":common",
    ":common-env",
    ":common-util",
    ":common-legacy-api",
    ":common-platform-api",
    ":common-reflex",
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

val providerInitSources = providerModulePaths.map { path ->
    project(path).file("src/main/resources/META-INF/taboolib/extra.properties")
}

val generateProviderMetadata = tasks.register("generateProviderMetadata") {
    val outputDir = layout.buildDirectory.dir("generated/provider-resources")
    val versionText = project.version.toString()
    outputs.dir(outputDir)
    inputs.property("version", versionText)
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
        providerInitSources.filter { it.isFile }.forEach { file ->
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
            |bundled-modules=${bundledModuleNames.joinToString(",")}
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
    }
}

val providerJar = tasks.register<ShadowJar>("providerJar") {
    group = "build"
    description = "合并框架模块并生成 release 附带的 TabooLibProvider-<version>.jar"
    archiveBaseName.set("TabooLibProvider")
    archiveVersion.set(project.version.toString())
    archiveClassifier.set("")
    destinationDirectory.set(layout.buildDirectory.dir("libs"))
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE

    from(generateProviderMetadata)
    providerModulePaths.forEach { path ->
        val module = project(path)
        val moduleShadowJar = module.tasks.named<ShadowJar>("shadowJar")
        dependsOn(moduleShadowJar)
        from(moduleShadowJar.flatMap { it.archiveFile }.map { file ->
            zipTree(file).matching {
                exclude("META-INF/MANIFEST.MF")
                exclude("META-INF/taboolib/extra.properties")
                exclude("META-INF/taboolib/env.properties")
                exclude("META-INF/taboolib/version.properties")
                exclude("META-INF/taboolib/bundled.properties")
            }
        })
    }
}

tasks.named("build") {
    dependsOn(providerJar)
}
