package taboolib.module.nms;

import org.bukkit.event.Event;
import org.jetbrains.annotations.Nullable;

/** Resolves optional Bukkit events without linking old server APIs during class loading. */
final class MeteorInjectorEventSupport {

    private MeteorInjectorEventSupport() {
    }

    @SuppressWarnings("unchecked")
    static @Nullable Class<? extends Event> findServerLoadEventClass(ClassLoader loader) {
        try {
            Class<?> eventClass = Class.forName("org.bukkit.event.server.ServerLoadEvent", false, loader);
            return Event.class.isAssignableFrom(eventClass)
                    ? (Class<? extends Event>) eventClass
                    : null;
        } catch (ClassNotFoundException ignored) {
            return null;
        }
    }
}
