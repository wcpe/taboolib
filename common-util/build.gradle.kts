dependencies {
    compileOnly(project(":common"))
    testImplementation(project(":common"))
    testImplementation("org.ow2.asm:asm:9.8")
}

// 显式提供两份候选主包，保持编译期与日常测试使用仓库默认依赖。
tasks.register<JavaExec>("verifyReflexCompatibility") {
    group = "verification"
    description = "在独立 JVM 中验证扫描缓存的升级、重复构建与回滚"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("taboolib.common.io.ReflexCompatibility")
    val analyser = providers.gradleProperty("candidateAnalyser")
    val reflex = providers.gradleProperty("candidateReflex")
    val root = rootDir
    doFirst {
        args(temporaryDir, root.resolve(analyser.get()), root.resolve(reflex.get()))
    }
}
