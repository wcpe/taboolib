package taboolib.common.env;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

/** 按插件实际引用的命名空间选择需要加载的运行库。 */
final class KotlinRuntime {

    private KotlinRuntime() {
    }

    static List<String> dependencies(String kotlin, String coroutines, boolean skipDownload, boolean isolated,
                                     BooleanSupplier hasKotlin, BooleanSupplier hasCoroutines) {
        // 兼容旧包使用字符串 null 关闭整个 Kotlin 环境的约定。
        if (skipDownload || "null".equals(kotlin)) {
            return Collections.emptyList();
        }
        List<String> dependencies = new ArrayList<>(3);
        if (isolated || !hasKotlin.getAsBoolean()) {
            dependencies.add("org.jetbrains.kotlin:kotlin-stdlib:" + kotlin);
            dependencies.add("org.jetbrains.kotlin:kotlin-stdlib-jdk8:" + kotlin);
        }
        // 标准库包名只含 Kotlin 版本，协程包名还含协程版本，两者的可见性相互独立。
        if (!"null".equals(coroutines) && (isolated || !hasCoroutines.getAsBoolean())) {
            dependencies.add("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:" + coroutines);
        }
        return dependencies;
    }
}
