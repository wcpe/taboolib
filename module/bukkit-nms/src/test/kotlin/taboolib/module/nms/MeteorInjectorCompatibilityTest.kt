package taboolib.module.nms

import org.junit.jupiter.api.Assertions.assertEquals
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

    @Test
    fun availableServerLoadEventIsResolved() {
        val loader = MeteorInjectorEventSupport::class.java.classLoader
        val expected = Class.forName("org.bukkit.event.server.ServerLoadEvent", false, loader)

        assertEquals(expected, MeteorInjectorEventSupport.findServerLoadEventClass(loader))
    }
}
