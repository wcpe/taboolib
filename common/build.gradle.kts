dependencies {
    compileOnly("me.lucko:jar-relocator:1.7")
    testImplementation(project(":common-util"))
    // 仅测试期使用：动态生成 class 文件以验证 ABI 指纹逻辑（生产代码不依赖 ASM）
    testImplementation("org.ow2.asm:asm:9.8")
}

val reflexVersion = project.property("reflexVersion").toString()
val generatedReflexVersion = layout.buildDirectory.dir("generated/sources/reflex-version/java")

val generateReflexVersion = tasks.register("generateReflexVersion") {
    inputs.property("reflexVersion", reflexVersion)
    outputs.dir(generatedReflexVersion)
    doLast {
        val source = generatedReflexVersion.get().file("taboolib/common/ReflexVersion.java").asFile
        source.parentFile.mkdirs()
        source.writeText(
            """
            package taboolib.common;

            final class ReflexVersion {

                static final String VERSION = "$reflexVersion";

                private ReflexVersion() {
                }
            }
            """.trimIndent()
        )
    }
}

sourceSets.main {
    java.srcDir(generatedReflexVersion)
}

tasks.named("compileJava") {
    dependsOn(generateReflexVersion)
}

tasks.named("compileKotlin") {
    dependsOn(generateReflexVersion)
}

tasks.named("kotlinSourcesJar") {
    dependsOn(generateReflexVersion)
}

tasks.named("sourcesJar") {
    dependsOn(generateReflexVersion)
}

tasks.test {
    systemProperty("taboolib.cache.mode", "shared")
    systemProperty("taboolib.cache.root", temporaryDir.resolve("runtime").absolutePath)
    systemProperty("maven.repo.local", temporaryDir.resolve("maven").absolutePath)
    systemProperty("gradle.user.home", temporaryDir.resolve("gradle").absolutePath)
    systemProperty("reflexVersion", reflexVersion)
}
