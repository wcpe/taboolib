plugins {
    `groovy-gradle-plugin`
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

repositories {
    mavenCentral()
}

// 独立进程只加载验收工具和回执协议，不加载 Gradle、项目测试或发布插件。
val gate = sourceSets.create("gate")
dependencies {
    implementation(project(":conventions"))
    add(gate.implementationConfigurationName, project(":release-receipt"))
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
        from(configurations[gate.runtimeClasspathConfigurationName]) { rename { "receipt.jar" } }
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

tasks.test {
    useJUnitPlatform()
    systemProperty("file.encoding", "UTF-8")
}
