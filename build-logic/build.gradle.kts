plugins {
    base
}

// 独立执行 check 与由主工程调用时，验收相同的插件模块。
tasks.check {
    dependsOn(":artifacts:check", ":conventions:check", ":abi:check", ":release:check", ":release-receipt:check")
}
