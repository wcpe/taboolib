package taboolib.module.nms;

import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.atomic.AtomicReference;

/** 在服务端加载完成后补扫一次通道，避免在旧版 Paper 上链接缺失的事件类。 */
final class MeteorInjectorEventSupport implements AutoCloseable {

    private final AtomicReference<Runnable> pending;
    private final @Nullable Listener listener;

    MeteorInjectorEventSupport(ClassLoader loader, Plugin plugin, Runnable rescan) {
        pending = new AtomicReference<>(rescan);
        Class<? extends Event> eventClass = findServerLoadEventClass(loader);
        if (eventClass == null) {
            listener = null;
            plugin.getServer().getScheduler().runTask(plugin, this::runOnce);
        } else {
            listener = new Listener() {};
            plugin.getServer().getPluginManager().registerEvent(
                    eventClass, listener, EventPriority.MONITOR, (ignored, event) -> runOnce(), plugin
            );
        }
    }

    private void runOnce() {
        Runnable rescan = detach();
        if (rescan != null) {
            rescan.run();
        }
    }

    // 关闭和触发共用同一个出口，已经排队的回调不能重新注入通道。
    private @Nullable Runnable detach() {
        Runnable rescan = pending.getAndSet(null);
        if (rescan != null && listener != null) {
            HandlerList.unregisterAll(listener);
        }
        return rescan;
    }

    @Override
    public void close() {
        detach();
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
