package suite.collision

/** 两个测试包使用相同的类名和不同的自引用字段。 */
internal class Twin {
    var @suffix@: Twin? = null
}
