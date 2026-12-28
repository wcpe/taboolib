val hytaleVersion = "1.0.0"

dependencies {
    compileOnly(project(":common"))
    compileOnly(project(":common-util"))
    compileOnly(project(":common-platform-api"))
    compileOnly("com.hypixel:hytale-server:$hytaleVersion")
}

// 仅在测试工作流中准备本地候选，仍由 Gradle 核对仓库摘要并解析原始依赖。
if (providers.gradleProperty("ciHytaleRanges").orNull == "true" && !gradle.startParameter.isOffline) {
    val prepareHytale = tasks.register<Exec>("prepareHytale") {
        commandLine(
            "python3", rootProject.file(".github/scripts/prefetch_hytale.py"), hytaleVersion,
            gradle.gradleUserHomeDir, providers.systemProperty("maven.repo.local").get()
        )
    }
    tasks.named("ciPrefetchServerJars") {
        dependsOn(prepareHytale)
    }
}
