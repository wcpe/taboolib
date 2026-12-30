package taboolib.module.kether

import taboolib.common.OpenResult

/**
 * TabooLib
 * taboolib.module.kether.ScriptProperty
 *
 * @author sky
 * @since 2021/8/9 12:24 上午
 */
abstract class ScriptProperty<T>(val id: String) {

    /** 注册表保留原对象身份，派发入口在共享消费时切换到注册方。 */
    internal var dispatcher: ScriptProperty<T> = this
        private set

    internal fun bindTo(owner: SharedKetherRegistrations) {
        dispatcher = object : ScriptProperty<T>(id) {
            override fun read(instance: T, key: String) = owner.invokeOwned {
                this@ScriptProperty.read(instance, key)
            }

            override fun write(instance: T, key: String, value: Any?) = owner.invokeOwned {
                this@ScriptProperty.write(instance, key, value)
            }
        }
    }

    abstract fun read(instance: T, key: String): OpenResult

    abstract fun write(instance: T, key: String, value: Any?): OpenResult
}
