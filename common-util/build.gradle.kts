dependencies {
    compileOnly(project(":common"))
    testImplementation(project(":common"))
    testImplementation("org.ow2.asm:asm:9.8")
}
