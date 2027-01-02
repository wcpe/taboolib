plugins {
    `java-library`
}

// 仅供组合构建内的插件和独立校验进程共用。
group = "taboolib.buildlogic"
version = "1"

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

tasks.jar {
    archiveFileName.set("artifacts.jar")
}
