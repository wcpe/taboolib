dependencies {
    compileOnly(project(":common"))
    compileOnly(project(":common-util"))
    compileOnly(project(":common-platform-api"))
    compileOnly(project(":module:basic:basic-configuration"))

    testImplementation(project(":common"))
    testImplementation(project(":common-legacy-api"))
    testImplementation(project(":common-util"))
    testImplementation(project(":common-platform-api"))
    testImplementation(project(":module:basic:basic-configuration"))
    testRuntimeOnly("com.electronwill.night-config:core:3.6.7")
    testRuntimeOnly("org.yaml:snakeyaml:2.6")
}
