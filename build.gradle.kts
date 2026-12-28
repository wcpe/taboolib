import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

val reflexVersion: String by project

plugins {
    `maven-publish`
    java
    // Gradle 9.9.3 已移除旧 API；构建插件升级到 1.9.24，编译语言/元数据仍保持 1.8。
    id("org.jetbrains.kotlin.jvm") version "1.9.24" apply false
    // Shadow 9 起插件改由 com.gradleup.shadow 发布，并兼容 Gradle 9。
    id("com.gradleup.shadow") version "9.6.1" apply false
    id("top.wcpe.mc-testkit") version "0.15.0" apply false
}

// 只接受 vX.Y.Z 和点分预发布标签；纯数字段不允许前导零。
val numberPart = "(?:0|[1-9][0-9]*)"
val prereleasePart = "(?:$numberPart|[0-9]*[A-Za-z-][A-Za-z0-9-]*)"
val releaseTag = Regex("""v$numberPart\.$numberPart\.$numberPart(?:-$prereleasePart(?:\.$prereleasePart)*)?""")

fun git(vararg args: String): String? {
    if (!rootDir.resolve(".git").exists()) return null
    return try {
        val output = providers.exec {
            commandLine("git", *args)
            isIgnoreExitValue = true
        }
        if (output.result.get().exitValue == 0) output.standardOutput.asText.get().trim().ifEmpty { null } else null
    } catch (_: GradleException) {
        null
    }
}

fun versionTags(filter: String) = git("tag", "--list", "v*", filter, "HEAD").orEmpty().lines().filter { releaseTag.matches(it) }

// 显式版本优先；非标签提交从最近的有效标签追加提交距离和短哈希。
val headTags = versionTags("--points-at")
val resolvedVersion = providers.gradleProperty("version").orNull?.trim()?.takeIf { it.isNotEmpty() }
    ?: headTags.firstOrNull()?.drop(1)
    ?: versionTags("--merged").takeIf { it.isNotEmpty() }?.let { tags ->
        git("describe", "--tags", "--long", "--abbrev=7", *tags.map { "--match=$it" }.toTypedArray())?.drop(1)
    } ?: "0.0.0-dev"

allprojects {
    group = rootProject.group
    version = resolvedVersion
    tasks.withType<PublishToMavenRepository>().configureEach {
        val tags = headTags
        doFirst {
            val versionText = publication.version
            check(repository.url.scheme == "file" || versionText.endsWith("-SNAPSHOT") || "v$versionText" in tags) {
                "远程发布要求当前提交带有与发布版本一致的有效标签：v$versionText（快照版本除外）"
            }
        }
    }
}

subprojects {
    apply(plugin = "java-library")
    apply(plugin = "org.jetbrains.kotlin.jvm")
    apply(plugin = "com.gradleup.shadow")
    apply(plugin = "maven-publish")

    repositories {
        // Reflex 使用 wcpe 发布件，优先于上游仓库中已存在的同名旧版本
        maven("https://maven.wcpe.top/repository/maven-tabooproject-release/") {
            content {
                includeGroup("org.tabooproject.reflex")
            }
        }
        // 仅将已确认的专用构件优先交给发布仓库，其他版本仍按原有顺序回退。
        val tabooReleases = "https://repo.tabooproject.org/repository/releases"
        maven(tabooReleases) {
            name = "TabooProjectReleases"
            content {
                includeGroup("ink.ptms.core")
                includeModule("ink.ptms", "nms-all")
                includeModule("com.hypixel", "hytale-server")
                includeModule("io.paper", "folia-api")
                includeModule("net.md_5.bungee", "BungeeCord")
                includeModule("public", "PlaceholderAPI")
                includeModule("net.milkbowl.vault", "Vault")
                includeModule("com.electronwill.night-config", "core-conversion")
                // 新版 bungeecord-chat 由 Maven Central 提供。
                includeVersion("net.md-5", "bungeecord-chat", "1.17")
                includeVersion("net.md-5", "bungeecord-chat", "1.20")
            }
        }
        maven("https://repo.papermc.io/repository/maven-public/") {
            content {
                includeModule("com.velocitypowered", "velocity-api")
                includeModule("com.velocitypowered", "velocity-brigadier")
            }
        }
        // 专用仓库只解析对应依赖，通用库直接走后面的 Maven 仓库。
        maven("https://jitpack.io") {
            content { includeGroup("com.github.AfyerDev.AfyBroker") }
        }
        maven("https://libraries.minecraft.net") {
            content { includeGroup("com.mojang") }
        }
        maven("https://repo1.maven.org/maven2")
        maven("https://maven.aliyun.com/repository/central")
        maven("https://repo.codemc.io/repository/nms/")
        maven(tabooReleases)
        maven("https://maven.wcpe.top/repository/maven-public")
        mavenLocal()
        mavenCentral()
    }

    dependencies {
        compileOnly(kotlin("stdlib"))
        compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.3")
        compileOnly("com.google.guava:guava:21.0")
        compileOnly("com.google.code.gson:gson:2.8.7")
        compileOnly("org.apache.commons:commons-lang3:3.5")
        compileOnly("org.tabooproject.reflex:reflex:$reflexVersion")
        compileOnly("org.tabooproject.reflex:analyser:$reflexVersion")

        // 测试依赖
        testImplementation(kotlin("stdlib"))
        testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.3")
        testImplementation("com.google.guava:guava:21.0")
        testImplementation("com.google.code.gson:gson:2.8.7")
        testImplementation("org.apache.commons:commons-lang3:3.5")
        testImplementation("org.tabooproject.reflex:reflex:$reflexVersion")
        testImplementation("org.tabooproject.reflex:analyser:$reflexVersion")
        testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:5.11.4")
        testImplementation("org.junit.jupiter:junit-jupiter-api:5.11.4")
        // Gradle 9 要求显式提供 JUnit Platform Launcher。
        testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
    }

    java {
        withSourcesJar()
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
    }

    // 项目间依赖使用普通 jar，发布和 Provider 使用重定位后的 jar。两者不能写入同一路径。
    tasks.named<Jar>("jar") {
        destinationDirectory.set(layout.buildDirectory.dir("plain-libs"))
    }

    tasks.withType<ShadowJar>().configureEach {
        archiveClassifier.set("")
        relocate("org.tabooproject", "taboolib.library")
    }

    tasks.build {
        dependsOn("shadowJar")
    }

    tasks.withType<JavaCompile> {
        options.encoding = "UTF-8"
        options.compilerArgs.addAll(listOf("-XDenableSunApiLintControl"))
    }

    tasks.withType<KotlinCompile> {
        kotlinOptions {
            jvmTarget = "1.8"
            languageVersion = "1.8"
            apiVersion = "1.8"
            freeCompilerArgs = listOf("-Xjvm-default=all")
        }
    }

    extensions.configure<org.gradle.api.plugins.JavaPluginExtension> {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
}

// 只提前解析 Hytale 和 NMS 主模块，避免多个大包队列长期占用编译线程。
configure(listOf(project(":platform:platform-hytale"), project(":module:bukkit-nms"))) {
    fun isServerJar(group: String?, name: String) =
        group == "ink.ptms.core" || (group == "com.hypixel" && name == "hytale-server")

    val prefetch = tasks.register("ciPrefetchServerJars") {
        group = "build setup"
        description = "预取当前项目编译所需的服务端构件"
        val serverJars = configurations.getByName("compileClasspath").incoming.artifactView {
            componentFilter { id ->
                id is ModuleComponentIdentifier && isServerJar(id.group, id.module)
            }
        }.files
        doLast {
            logger.info("已预取 {} 个服务端构件", serverJars.files.size)
        }
    }
    // 只为清单内与编译坐标完全一致的构件准备候选，仍由 Gradle 核对远端摘要。
    if (providers.gradleProperty("ciServerRanges").orNull == "true" && !gradle.startParameter.isOffline) {
        val prepare = tasks.register<Exec>("prepareServerJars") {
            commandLine(
                "python3", rootProject.file(".github/scripts/server_jars.py"), "prepare",
                gradle.gradleUserHomeDir, providers.systemProperty("maven.repo.local").get()
            )
            configurations.getByName("compileOnly").dependencies.withType<ExternalModuleDependency>().forEach { dep ->
                if (!isServerJar(dep.group, dep.name)) return@forEach
                val coordinate = "${dep.group}:${dep.name}:${dep.version}"
                if (dep.artifacts.isEmpty()) args(coordinate)
                else dep.artifacts.forEach { args("$coordinate:${it.classifier}") }
            }
        }
        prefetch.configure { dependsOn(prepare) }
    }
}

tasks.register("ciUnitTest") {
    group = "verification"
    description = "运行有测试源码的项目，避免为无测试的模块编译主代码"
    // 按各项目声明的测试源目录选择任务，新模块无需维护清单。
    dependsOn(rootProject.allprojects.filter { proj ->
        val tests = proj.extensions.getByType<SourceSetContainer>()["test"]
        tests.allSource.srcDirs.any { it.isDirectory }
    }.map { it.tasks.named("test") })
}

subprojects
    .filter { it.name != "module" && it.name != "platform" && it.name != "expansion" && it.name != "e2e-harness" && it.name != "provider" && !it.name.startsWith("impl") }
    .forEach { proj ->
        proj.publishing { applyToSub(proj) }
    }

fun PublishingExtension.applyToSub(subProject: Project) {
    repositories {
        val releaseRepository = "https://maven.wcpe.top/repository/maven-tabooproject-release/"
        val snapshotRepository = "https://maven.wcpe.top/repository/maven-snapshots/"
        maven(if (subProject.version.toString().endsWith("-SNAPSHOT")) snapshotRepository else releaseRepository) {
            credentials {
                username = project.findProperty("wcpeUsername").toString()
                password = project.findProperty("wcpePassword").toString()
            }
            authentication {
                create<BasicAuthentication>("basic")
            }
        }
//        maven("http://repo.aeoliancloud.com/repository/releases") {
//            isAllowInsecureProtocol = true
//            credentials {
//                username = project.findProperty("aeolianUsername").toString()
//                password = project.findProperty("aeolianPassword").toString()
//            }
//            authentication {
//                create<BasicAuthentication>("basic")
//            }
//        }
        mavenLocal()
    }
    publications {
        create<MavenPublication>("maven") {
            // 构件名
            artifactId = if (subProject.ext.has("publishId")) subProject.ext.get("publishId").toString() else subProject.name
            groupId = subProject.group.toString()
            // 版本号
            // 注意：不能用 "-dev" 后缀——TabooLib 运行时 IS_DEV_MODE 会因版本以 -dev 结尾
            // 而强制联网下载 taboolib 模块（无视本地 libraries 缓存），导致 local-dev 版本
            // 在无网络/远程无此版本时无法加载。改用不带 -dev 的本地唯一版本号。
            version = when {
                project.hasProperty("devLocal") -> "${project.version}-local"
                project.hasProperty("dev") -> "${project.version}-local"
                else -> "${project.version}"
            }
            // 构件
            artifact(subProject.tasks["kotlinSourcesJar"])
            artifact(subProject.tasks["shadowJar"])
            println("> Apply \"$groupId:$artifactId:$version\"")
        }
    }
}
