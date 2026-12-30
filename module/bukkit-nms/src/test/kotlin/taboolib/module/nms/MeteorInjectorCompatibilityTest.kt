package taboolib.module.nms

import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class MeteorInjectorCompatibilityTest {

    @Test
    fun missingServerLoadEventFallsBackWithoutLinkingTheClass() {
        val loader = object : ClassLoader(MeteorInjectorEventSupport::class.java.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == "org.bukkit.event.server.ServerLoadEvent") {
                    throw ClassNotFoundException(name)
                }
                return super.loadClass(name, resolve)
            }
        }

        assertNull(MeteorInjectorEventSupport.findServerLoadEventClass(loader))
    }
}
