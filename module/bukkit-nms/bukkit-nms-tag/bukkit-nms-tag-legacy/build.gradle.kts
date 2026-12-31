import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

dependencies {
    compileOnly(project(":module:bukkit-nms"))
    compileOnly(project(":module:bukkit-nms:bukkit-nms-tag"))
    // 服务端
    compileOnly("ink.ptms:nms-all:1.0.0")
    // 混淆版含有同名类，排在前面会遮蔽 ItemStack 的标签访问器和 MojangsonParser.parseTag。
    compileOnly("ink.ptms.core:v12002:12002-minimize:mapped")
}

tasks {
    withType<ShadowJar> {
        archiveClassifier.set("")
        relocate("org.tabooproject", "taboolib.library")
    }
    build {
        dependsOn(shadowJar)
    }
}