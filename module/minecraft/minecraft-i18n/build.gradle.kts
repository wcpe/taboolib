dependencies {
    compileOnly(project(":common"))
    compileOnly(project(":common-legacy-api"))
    compileOnly(project(":common-env"))
    compileOnly(project(":common-platform-api"))
    compileOnly(project(":common-util"))
    compileOnly(project(":module:minecraft:minecraft-chat"))
    compileOnly(project(":module:basic:basic-configuration"))

    testImplementation(project(":common"))
    testImplementation(project(":common-legacy-api"))
    testImplementation(project(":common-env"))
    testImplementation(project(":common-platform-api"))
    testImplementation(project(":common-util"))
    testImplementation(project(":module:minecraft:minecraft-chat"))
    // 直接测试配置模块的源码集输出，避免引入发布包重定位后的 YAML 依赖。
    testImplementation(rootProject.project(":module:basic:basic-configuration").sourceSets["main"].output)
    testImplementation("org.yaml:snakeyaml:2.6")
    testImplementation("com.electronwill.night-config:core:3.6.7")
}
