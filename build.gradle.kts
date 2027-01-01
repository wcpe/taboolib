import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilerExecutionStrategy

val reflexVersion = project.property("reflexVersion").toString()

plugins {
    `maven-publish`
    java
    // Gradle 9.9.3 已移除旧 API；构建插件升级到 1.9.24，编译语言/元数据仍保持 1.8。
    id("org.jetbrains.kotlin.jvm") version "1.9.24" apply false
    // Shadow 9 起插件改由 com.gradleup.shadow 发布，并兼容 Gradle 9。
    id("com.gradleup.shadow") version "9.6.1" apply false
    id("top.wcpe.mc-testkit") version "0.28.0" apply false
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

// 摘要工具只参与根项目测试，不进入任何框架发布件。
repositories { mavenCentral() }
sourceSets["test"].java.srcDir(".github/scripts")
dependencies { testImplementation("org.ow2.asm:asm:9.9") }
apply(from = ".github/api/check.gradle")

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
    }

    java {
        withSourcesJar()
    }

    // 项目间依赖使用普通 jar，发布和 Provider 使用重定位后的 jar。两者不能写入同一路径。
    tasks.named<Jar>("jar") {
        destinationDirectory.set(layout.buildDirectory.dir("plain-libs"))
    }

    tasks.withType<ShadowJar>().configureEach {
        archiveClassifier.set("")
        // 让 Shadow 的 Kotlin 元数据转换器看到全部输入，其余资源沿用原来的重复策略。
        filesMatching("META-INF/*.kotlin_module") {
            duplicatesStrategy = DuplicatesStrategy.INCLUDE
        }
        // 测试插件本身不会再经 PrimitiveLoader 重定位，编译期引用要直接落在同版本共享空间。
        if (project.path == ":e2e:harness") {
            val key = "v" + reflexVersion.replace(Regex("[^0-9A-Za-z_]"), "_")
            relocate("org.tabooproject.reflex", "taboolib.library.reflex.$key")
        }
        relocate("org.tabooproject", "taboolib.library")
    }

    tasks.build {
        dependsOn("shadowJar")
    }

    tasks.withType<JavaCompile> {
        options.encoding = "UTF-8"
        // 用 JDK 21 构建兼容 Java 8 的字节码，仅豁免旧源版本与目标版本的选项提示。
        options.compilerArgs.add("-Xlint:-options")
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

    // 多个模块并行读取 nms-all 时，各自混用的版本映射不同，避免在同一编译进程中解析这些同名类。
    configurations.getByName("compileOnly").dependencies.all {
        if (group == "ink.ptms" && name == "nms-all") {
            tasks.named<KotlinCompile>("compileKotlin") {
                compilerExecutionStrategy.set(KotlinCompilerExecutionStrategy.OUT_OF_PROCESS)
            }
        }
    }

    extensions.configure<org.gradle.api.plugins.JavaPluginExtension> {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
}

allprojects {
    dependencies {
        testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:5.11.4")
        testImplementation("org.junit.jupiter:junit-jupiter-api:5.11.4")
        // Gradle 9 要求显式提供 JUnit Platform Launcher。
        testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") {
            // 简洁模式只输出失败用例，详细模式沿用 Gradle 的标准流输出。
            testLogging {
                warn.events("failed")
                listOf(warn, lifecycle, info).forEach {
                    it.exceptionFormat = TestExceptionFormat.FULL
                    it.stackTraceFilters.clear()
                }
            }
        }
    }
}

subprojects
    .filter { it.name != "module" && it.name != "platform" && it.name != "expansion" && !it.path.startsWith(":e2e:") && it.path != ":e2e" && it.name != "provider" && !it.name.startsWith("impl") }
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
            subProject.logger.info("> Apply \"$groupId:$artifactId:$version\"")
        }
    }
}

// 仅正式发布及其本地预演使用候选仓库，快照保持原有流程。
apply(from = "build-tools/release/release.gradle")
