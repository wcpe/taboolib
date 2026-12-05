// Folia 直调源码集：独立于主源集编译，compileClasspath 只含 folia-api。
//
// 主源集里 org.bukkit.Bukkit / org.bukkit.entity.Entity 被 ink.ptms.core 内的旧版同名类
// 遮蔽（其中没有 Folia 调度方法），编译期无法直接调用。本源码集不把 ptms core 放进
// classpath，因此可以写出真正的直调代码；编译产物随主 jar 分发，运行时（真实 Folia
// 环境）由 IsolatedClassLoader 优先于父加载器加载，被主源集按服务接口实例化后，热路径
// 就是编译期类型安全的直接方法调用。
val foliaSourceSet = sourceSets.create("folia")

dependencies {
    compileOnly(project(":common"))
    compileOnly(project(":common-platform-api"))
    compileOnly("ink.ptms.core:v12104:12104:universal")
    compileOnly("io.paper:folia-api:1.20.4")

    // folia 源码集只需要 folia-api 与主源集里的 SPI 接口类型，故意不引入 ptms core
    "foliaCompileOnly"("io.paper:folia-api:1.20.4")
    "foliaCompileOnly"(project(":common"))
    "foliaCompileOnly"(project(":common-platform-api"))
    // folia-api 的 Bukkit/Entity 继承 adventure 类型，编译时需要传递依赖
    "foliaCompileOnly"("net.kyori:adventure-api:4.14.0")
    "foliaCompileOnly"("net.kyori:adventure-key:4.14.0")
    "foliaCompileOnly"("net.kyori:examination-api:1.3.0")
}

// folia 源码集能看到主源集的输出（SPI 接口 FoliaAdapter 定义在主源集）
sourceSets["folia"].compileClasspath += sourceSets["main"].output
sourceSets["folia"].runtimeClasspath += sourceSets["main"].output

// 把 folia 源码集的编译产物并入分发产物，随平台模块一起分发。
// compileFoliaJava 的输出目录固定为 build/classes/java/folia。
// 项目的真实分发产物是 shadowJar（根构建把 archiveClassifier 置空并做 relocate，
// 发布时 artifact(shadowJar)），因此 folia 产物必须并入 shadowJar 而非普通 jar。
val compileFoliaJavaTask = tasks.named("compileFoliaJava")
compileFoliaJavaTask {
    dependsOn(tasks.named("compileJava"))
}

// shadowJar 是发布构件：显式依赖编译并并入 folia 类目录
tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar") {
    dependsOn(compileFoliaJavaTask)
    from(layout.buildDirectory.dir("classes/java/folia")) {
        into("")
    }
}

// 普通 jar 同步并入，保证本地非 shadow 消费路径也一致
tasks.named<Jar>("jar") {
    dependsOn(compileFoliaJavaTask)
    from(layout.buildDirectory.dir("classes/java/folia")) {
        into("")
    }
}
