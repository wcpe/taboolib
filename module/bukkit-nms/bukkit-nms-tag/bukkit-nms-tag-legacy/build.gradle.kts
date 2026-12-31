import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilerExecutionStrategy

dependencies {
    compileOnly(project(":module:bukkit-nms"))
    compileOnly(project(":module:bukkit-nms:bukkit-nms-tag"))
    // 服务端
    compileOnly("ink.ptms:nms-all:1.0.0")
    // 混淆版含有同名类，排在前面会遮蔽 ItemStack 的标签访问器和 MojangsonParser.parseTag。
    compileOnly("ink.ptms.core:v12002:12002-minimize:mapped")
}

tasks {
    // 该模块同时解析 1.12、1.15 与映射版 1.20 类型，独立编译以隔离并行任务的同名类。
    named<KotlinCompile>("compileKotlin") {
        compilerExecutionStrategy.set(KotlinCompilerExecutionStrategy.OUT_OF_PROCESS)
    }
    withType<ShadowJar> {
        archiveClassifier.set("")
        relocate("org.tabooproject", "taboolib.library")
    }
    build {
        dependsOn(shadowJar)
    }
}