dependencies {
    compileOnly(project(":common"))
    compileOnly(project(":common-util"))
    compileOnly(project(":common-legacy-api"))
    compileOnly(project(":common-platform-api"))
    compileOnly(project(":module:database"))
    compileOnly(project(":module:basic:basic-configuration"))
    compileOnly("ink.ptms.core:v11701:11701-minimize:universal")
    testImplementation(project(":common"))
    testImplementation(project(":common-util"))
    testImplementation(project(":common-legacy-api"))
    testImplementation(project(":common-platform-api"))
    testImplementation(project(":module:database"))
    testImplementation(project(":module:basic:basic-configuration"))
    // 自定义类型往返使用精简 JSON，配置类型识别还会访问 TOML 格式。
    testRuntimeOnly("com.electronwill.night-config:json:3.6.7")
    testRuntimeOnly("com.electronwill.night-config:toml:3.6.7")
    testImplementation("com.zaxxer:HikariCP:4.0.3")
    testImplementation("org.xerial:sqlite-jdbc:3.42.0.0")
    // 仅为测试提供日志实现，让依赖的诊断信息随测试日志级别显示。
    testRuntimeOnly("org.slf4j:slf4j-simple:1.7.36")
}

tasks.test {
    // 每个用例都会新建连接池，仅保留连接池的警告和错误。
    systemProperty("org.slf4j.simpleLogger.log.com.zaxxer.hikari", "warn")
}
