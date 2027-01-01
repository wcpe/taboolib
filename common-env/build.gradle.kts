dependencies {
    compileOnly(project(":common"))
    compileOnly("org.ow2.asm:asm:9.8")
    compileOnly("org.ow2.asm:asm-util:9.8")
    compileOnly("org.ow2.asm:asm-commons:9.8")
    compileOnly("me.lucko:jar-relocator:1.7")
    // 自 1.17 开始使用服务端提供的 Aether 下载依赖
    compileOnly("org.apache.maven.resolver:maven-resolver-api:1.9.18")
    compileOnly("org.apache.maven.resolver:maven-resolver-util:1.9.18")
    compileOnly("org.apache.maven.resolver:maven-resolver-impl:1.9.18")
    compileOnly("org.apache.maven.resolver:maven-resolver-connector-basic:1.9.18")
    compileOnly("org.apache.maven.resolver:maven-resolver-transport-wagon:1.9.18")
    compileOnly("org.apache.maven.resolver:maven-resolver-transport-http:1.9.18")
    compileOnly("org.apache.maven:maven-resolver-provider:3.9.6")
    testImplementation("org.apache.maven.resolver:maven-resolver-api:1.9.18")
    testRuntimeOnly("org.apache.maven:maven-resolver-provider:3.9.6")
    testRuntimeOnly("org.apache.maven.resolver:maven-resolver-connector-basic:1.9.18")
    testRuntimeOnly("org.apache.maven.resolver:maven-resolver-transport-http:1.9.18")
    testImplementation(project(":common"))
    testImplementation("org.ow2.asm:asm:9.8")
    testRuntimeOnly("org.ow2.asm:asm-commons:9.8")
    testRuntimeOnly("me.lucko:jar-relocator:1.7")
    // 仅为测试提供日志实现，让依赖的诊断信息随测试日志级别显示。
    testRuntimeOnly("org.slf4j:slf4j-simple:1.7.36")
}

tasks.test {
    systemProperty("test.runtime.classpath", classpath.asPath)
    systemProperty("taboolib.cache.mode", "shared")
    systemProperty("taboolib.cache.root", temporaryDir.resolve("runtime").absolutePath)
    systemProperty("maven.repo.local", temporaryDir.resolve("maven").absolutePath)
    systemProperty("gradle.user.home", temporaryDir.resolve("gradle").absolutePath)
    // 将运行期缓存和 JVM 临时目录限制在本次测试的工作目录。
    workingDir = temporaryDir
    systemProperty("java.io.tmpdir", temporaryDir.absolutePath)
}
