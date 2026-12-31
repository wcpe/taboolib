import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import top.wcpe.mc.testkit.dsl.McbotMessageKind
import top.wcpe.mc.testkit.dsl.McbotScenario

plugins {
    id("top.wcpe.mc-testkit")
}

// 本机 Maven settings.xml 可重定向 localRepository。
// e2e 服务端按文件路径读仓库，必须与 Gradle publishToMavenLocal 的实际落点一致，
// 否则 -local 构件明明发布成功、服务端却按错误路径报「无法下载」。
fun resolveLocalMavenRepository(): String {
    System.getProperty("maven.repo.local")?.takeIf { it.isNotBlank() }?.let { return it }
    val settingsFile = file("${System.getProperty("user.home")}/.m2/settings.xml")
    if (settingsFile.isFile) {
        val match = Regex("<localRepository>([^<]+)</localRepository>").find(settingsFile.readText())
        match?.groupValues?.get(1)?.takeIf { it.isNotBlank() }?.let { return it }
    }
    return file("${System.getProperty("user.home")}/.m2/repository").absolutePath
}
val localMavenRepository = file(resolveLocalMavenRepository()).toURI().toString().removeSuffix("/")
val localTabooLibVersion = "${project.version}-local"

dependencies {
    implementation(project(":common"))
    implementation(project(":platform:platform-bukkit"))
    compileOnly(project(":common-util"))
    testImplementation(project(":common-util"))
    compileOnly(project(":common-platform-api"))
    // wait 归属续体回归探针需要直接驱动 kether 脚本
    compileOnly(project(":module:minecraft:minecraft-kether"))
    // Folia 调度类型可见性（探针直接引用 threadedregions 调度器接口）。
    // 必须先于 ink.ptms.core 声明：ptms core 的旧版 org.bukkit 类不含 teleportAsync 等
    // Folia 方法，先声明者赢得 classpath 遮蔽，否则编译期不可见。
    compileOnly("io.paper:folia-api:1.20.4")
    // folia-api 赢得遮蔽后 Player 父型追溯需要 adventure 类型
    compileOnly("net.kyori:adventure-api:4.14.0")
    compileOnly("ink.ptms.core:v12104:12104:mapped")
    compileOnly("io.netty:netty-all:4.1.73.Final")
    compileOnly(project(":common-legacy-api"))
    compileOnly(project(":platform:platform-bukkit-impl"))
    compileOnly(project(":module:minecraft:minecraft-chat"))
    compileOnly(project(":module:bukkit:bukkit-util"))
    compileOnly(project(":module:bukkit-nms"))
    compileOnly(project(":module:bukkit-nms:bukkit-nms-stable"))
    compileOnly(project(":module:bukkit-nms:bukkit-nms-tag"))
    compileOnly(project(":module:bukkit-nms:bukkit-nms-data-serializer"))
    compileOnly(project(":module:bukkit-nms:bukkit-nms-ai"))
    compileOnly(project(":module:incision"))
}

tasks {
    // 测试服只加载包含引导器和 Bukkit 入口的完整插件。
    jar {
        enabled = false
    }

    processResources {
        inputs.property("localMavenRepository", localMavenRepository)
        inputs.property("localTabooLibVersion", localTabooLibVersion)
        filesMatching("META-INF/taboolib/env.properties") {
            expand("localMavenRepository" to localMavenRepository)
        }
        filesMatching("META-INF/taboolib/version.properties") {
            expand("localTabooLibVersion" to localTabooLibVersion)
        }
    }
}

// 仅测试插件编入实机探针，框架和共享 Provider 不携带这些类。
kotlin.sourceSets.named("main") { kotlin.srcDir("../probes/src/main/kotlin") }

val nativeBot = providers.gradleProperty("mcbotBin").orNull?.let { rootProject.file(it) }
val foliaVersion = providers.gradleProperty("foliaVersion").orElse("1.20.1").get()
val play = McbotScenario {
    waitSpawn()
    waitReady()
    waitMessage("E2E_ACTION", timeoutMs = 120_000, kind = McbotMessageKind.ACTION_BAR)
    switchItem(5)
    command("tbprobe")
}

mcTestkit {
    dependencies {
        pluginUnderTest(from = tasks.named<ShadowJar>("shadowJar"))
    }

    backend("folia") {
        platform = folia
        version = foliaVersion
        port = 25700
        templateDirectory("../templates/folia")
        env("JAVA_TOOL_OPTIONS", "-Dtaboolib.dev=true -Dtaboolib.syncExecutor.timeoutMillis=1000 -Dtaboolib.folia.syncTimeoutMillis=1000")
    }
    scenario("folia-multi-region") {
        backend = "folia"
        resultTimeoutSeconds = 240
    }

    // 矩阵的 bot=true 会选择脚本机器人。所有版本先做无人服测试，再按原生协议能力增加玩家场景。
    versionMatrix("nms") {
        platform = paper
        portBase = 25600
        versions(
            "1.12.2", "1.13.2", "1.14.4", "1.15.2", "1.16.5", "1.17.1", "1.18.2",
            "1.19.2", "1.19.3", "1.19.4", "1.20.1", "1.20.2", "1.20.4", "1.20.6",
            "1.21.1", "1.21.5", "1.21.8", "26.1.2", "26.2", "26.3",
        )
    }

    // 支持 763 和 767 的直连协议。显式选择 mcbot，不降级到脚本运行时。
    for ((id, server) in mapOf("full-1201" to "v1201", "full-1211" to "v1211", "folia-thread-model" to "folia")) {
        // 非原生协议版本仍可单独跑 Folia 多区域测试。
        if (server == "folia" && foliaVersion !in setOf("1.20", "1.20.1", "1.21", "1.21.1")) continue
        scenario(id) {
            backend = server
            resultTimeoutSeconds = 240
            bot {
                username = "TabooProbe"
                mcbot {
                    version = "v0.35.0"
                    executable = nativeBot
                    include(play)
                }
            }
        }
    }
}
