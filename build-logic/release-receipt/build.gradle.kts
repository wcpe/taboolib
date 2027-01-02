plugins {
    `java-library`
}

// 组合构建只在本地替换这一内部坐标。
group = "taboolib.buildlogic"
version = "1"

dependencies {
    implementation(project(":artifacts"))
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}
