import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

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
    compileOnly(project(":common-platform-api"))
    // wait 归属续体回归探针需要直接驱动 kether 脚本
    compileOnly(project(":module:minecraft:minecraft-kether"))
    // Folia 调度类型可见性（探针直接引用 threadedregions 调度器接口）。
    // 必须先于 ink.ptms.core 声明：ptms core 的旧版 org.bukkit 类不含 teleportAsync 等
    // Folia 方法，先声明者赢得 classpath 遮蔽，否则编译期不可见。
    compileOnly("io.paper:folia-api:1.20.4")
    // folia-api 赢得遮蔽后 Player 父型追溯需要 adventure 类型
    compileOnly("net.kyori:adventure-api:4.14.0")
    compileOnly("ink.ptms.core:v12104:12104:universal")
}

tasks {
    // thin jar 与 shadowJar 在本模块同名（根构建把 shadowJar 的 classifier 设为空）会互相覆盖，
    // 本模块的产物就是 fat jar，故禁用 thin jar
    jar {
        enabled = false
    }

    withType<ShadowJar> {
        dependsOn(project(":common").tasks.named("shadowJar"))
        dependsOn(project(":platform:platform-bukkit").tasks.named("shadowJar"))
        archiveClassifier.set("")
    }

    test {
        dependsOn(project(":common").tasks.named("shadowJar"))
        dependsOn(project(":platform:platform-bukkit").tasks.named("shadowJar"))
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

// NMS 兼容性断点矩阵（Paper only）：mc-testkit versionMatrix 一等公民声明。
// 每个 Minecraft 大版本的最新断点跑 bot-full，其余断点跑 smoke。
// 展开为 backend v<key> + scenario full/smoke-<key>，聚合任务 e2eMatrixNms / e2eMatrixNmsSmokeOnly。
mcTestkit {
    // 待测产物 = 本模块 fat jar（ADR-0025）：框架据此自动建立产物任务依赖，无需手写 dependsOn
    dependencies {
        pluginUnderTest(from = tasks.named<ShadowJar>("shadowJar"))
    }

    backend("folia") {
        platform = folia
        // Folia 版本可按场景覆盖：-PfoliaVersion=1.20.1 / 1.20.4
        version = (project.findProperty("foliaVersion") as String?) ?: "1.20.4"
        port = 25700
        // 模板注入 threaded-regions.threads=4：容器内 JVM 自动识别的 tick 线程数常为 1，
        // 多区域竞争验证需要显式抬升区域调度线程池
        templateDirectory("mc-testkit-folia-template")
        // 本地 publishToMavenLocal 不产生 .sha1 文件；dev 模式允许下载器自行生成校验值。
        // 同步等待超时压到 1 秒，让 tick 线程误用 sync/callGlobal 的诊断路径可在 E2E 时限内验证。
        env("JAVA_TOOL_OPTIONS", "-Dtaboolib.dev=true -Dtaboolib.syncExecutor.timeoutMillis=1000 -Dtaboolib.folia.syncTimeoutMillis=1000")
    }

    scenario("folia-thread-model") {
        backend = "folia"
        bot {
            username = "FoliaBot"
            action = "folia-thread-model"
        }
    }

    // 多区域真实竞争：无需 bot，ACTIVE 即跑（服务端内部构造双区域）
    scenario("folia-multi-region") {
        backend = "folia"
    }

    versionMatrix("nms") {
        platform = paper
        portBase = 25600
        botUsernamePrefix = "Tb"
        botAction = "taboolib-full"

        // 1.12–1.17：Paperclip 在现代 Maven 上可能解析到 snakeyaml 2.x 导致旧服务端拒启；
        // 先 smoke 验证插件/NMS，bot-full 从 1.18+ 起（mineflayer + Paperclip 更稳）。
        entry("1.12.2")
        entry("1.13.2")
        entry("1.14.4")
        entry("1.15.2")
        entry("1.16.5")
        entry("1.17.1")
        entry("1.18.2") { bot = true }
        entry("1.19.2")
        entry("1.19.3")
        entry("1.19.4") { bot = true }
        entry("1.20.1")
        entry("1.20.2")
        entry("1.20.4")
        entry("1.20.6") { bot = true }
        entry("1.21.1")
        entry("1.21.5")
        entry("1.21.8") { bot = true }
        // 26.x：mineflayer 尚不支持协议 777，统一 smoke（无 bot）
        entry("26.1.2")
        entry("26.2")
        entry("26.3")
    }
}
