plugins {
    `java-gradle-plugin`
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

gradlePlugin {
    plugins {
        create("abi") {
            id = "taboolib.abi"
            implementationClass = "taboolib.buildlogic.AbiPlugin"
        }
    }
}

repositories {
    mavenCentral()
}

// 检查器单独编译。Gradle 自带的 ASM 和项目测试依赖都不能进入检查进程。
val analyzer = sourceSets.create("analyzer")
dependencies {
    implementation(project(":conventions"))
    add(analyzer.implementationConfigurationName, project(":artifacts"))
    add(analyzer.implementationConfigurationName, "org.ow2.asm:asm:9.9")
    testImplementation(analyzer.runtimeClasspath)
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}

val analyzerJar = tasks.register<Jar>("analyzerJar") {
    archiveClassifier.set("analyzer")
    from(analyzer.output)
}

tasks.processResources {
    into("taboolib-abi") {
        from(analyzerJar) { rename { "analyzer.jar" } }
        from(configurations[analyzer.runtimeClasspathConfigurationName]) { rename("asm-.*[.]jar", "asm.jar") }
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

tasks.test {
    useJUnitPlatform()
    systemProperty("file.encoding", "UTF-8")
}
