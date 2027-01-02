plugins {
    `groovy-gradle-plugin`
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

repositories {
    mavenCentral()
}

// 独立进程只加载验收工具、构件库和回执协议，不加载 Gradle、项目测试或发布插件。
val gate = sourceSets.create("gate")
dependencies {
    implementation(project(":conventions"))
    add(gate.implementationConfigurationName, project(":release-receipt"))
    add(gate.implementationConfigurationName, project(":artifacts"))
    testImplementation(gate.runtimeClasspath)
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}

tasks.named<ProcessResources>(gate.processResourcesTaskName) {
    from("servers.tsv")
}

val gateJar = tasks.register<Jar>("gateJar") {
    archiveClassifier.set("gate")
    from(gate.output)
}

tasks.processResources {
    into("taboolib-release") {
        from(gateJar) { rename { "gate.jar" } }
        from(configurations[gate.runtimeClasspathConfigurationName]) { rename("release-receipt-.*[.]jar", "receipt.jar") }
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

tasks.test {
    useJUnitPlatform()
    systemProperty("file.encoding", "UTF-8")
}

// 仅读取两个系统独立生成的对照数据，不需要配置主工程或访问发布仓库。
tasks.register<JavaExec>("compareCandidates") {
    group = "verification"
    description = "核对两个平台的候选集合并列出内容差异"
    classpath = gate.runtimeClasspath
    mainClass.set("taboolib.release.CandidateComparison")
    workingDir = file(providers.gradleProperty("comparisonDir").getOrElse("../../.tmp/comparison"))
    args("test-reports-Linux/build/reports/comparison.tsv", "test-reports-Windows/build/reports/comparison.tsv")
}
