dependencies {
    compileOnly(project(":common"))
    compileOnly(project(":common-env"))
    compileOnly(project(":common-util"))
    compileOnly(project(":common-platform-api"))
    compileOnly(project(":platform:platform-bukkit"))
    compileOnly(project(":platform:platform-bukkit-impl"))
    testImplementation("ink.ptms.core:v12104:12104:universal")
    // 服务端
    compileOnly("ink.ptms.core:v12104:12104:mapped")
    compileOnly("ink.ptms.core:v11604:11604")
    // 数据包
    compileOnly("io.netty:netty-all:5.0.0.Alpha2")
    // Reflex Remapper
    compileOnly("org.ow2.asm:asm:9.8")
    compileOnly("org.ow2.asm:asm-util:9.8")
    compileOnly("org.ow2.asm:asm-commons:9.8")

    // 单测：dispatchPacket 只依赖 OpenContainer/OpenResult（无 netty/Bukkit 类型）
    testImplementation(project(":common"))
    testImplementation(project(":common-util"))
    testImplementation("org.ow2.asm:asm:9.8")
    testImplementation("org.ow2.asm:asm-commons:9.8")
}
