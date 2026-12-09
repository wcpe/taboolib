package taboolib.module.porticus.bukkitside;

import kotlin.Unit;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.jetbrains.annotations.NotNull;
import taboolib.common.platform.function.ExecutorKt;
import taboolib.common.platform.function.OwnedExecutionKt;
import taboolib.module.porticus.Porticus;
import taboolib.module.porticus.PorticusMission;
import taboolib.module.porticus.common.Message;
import taboolib.module.porticus.common.MessageReader;

import java.io.IOException;

/**
 * @author 坏黑
 * @since 2020-10-15
 */
@SuppressWarnings("DuplicatedCode")
public class PorticusListener implements Listener, PluginMessageListener {

    public PorticusListener() {
        Plugin plugin = JavaPlugin.getProvidingPlugin(Porticus.class);
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getMessenger().registerIncomingPluginChannel(plugin, Porticus.INSTANCE.getChannelId(), this);
        Bukkit.getMessenger().registerOutgoingPluginChannel(plugin, Porticus.INSTANCE.getChannelId());
        ExecutorKt.submit(false, false, 0, 20, task -> {
            for (PorticusMission mission : Porticus.INSTANCE.getMissions()) {
                if (mission.isTimeout()) {
                    Porticus.INSTANCE.getMissions().remove(mission);
                    Runnable timeoutRunnable = mission.getTimeoutRunnable();
                    if (timeoutRunnable != null) {
                        Object target = mission.getTarget();
                        if (target instanceof Entity) {
                            OwnedExecutionKt.submitEntityOwned(target, 0, 0, () -> {
                                runTimeoutOnGlobal(timeoutRunnable);
                                return Unit.INSTANCE;
                            }, entityTask -> {
                                runTimeout(timeoutRunnable);
                                return Unit.INSTANCE;
                            });
                        } else {
                            runTimeout(timeoutRunnable);
                        }
                    }
                }
            }
            return Unit.INSTANCE;
        });
    }

    private void runTimeoutOnGlobal(Runnable timeoutRunnable) {
        ExecutorKt.submit(false, false, 0, 0, task -> {
            runTimeout(timeoutRunnable);
            return Unit.INSTANCE;
        });
    }

    private void runTimeout(Runnable timeoutRunnable) {
        try {
            timeoutRunnable.run();
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void e(PorticusBukkitEvent e) {
        for (PorticusMission mission : Porticus.INSTANCE.getMissions()) {
            if (mission.getUID().equals(e.getUID())) {
                if (mission.getResponseConsumer() != null) {
                    try {
                        mission.getResponseConsumer().accept(e.getArgs());
                    } catch (Throwable t) {
                        t.printStackTrace();
                    }
                }
                Porticus.INSTANCE.getMissions().remove(mission);
            }
        }
    }

    @Override
    public void onPluginMessageReceived(@NotNull String channel, @NotNull Player player, @NotNull byte[] bytes) {
        if (channel.equalsIgnoreCase(Porticus.INSTANCE.getChannelId())) {
            try {
                Message message = MessageReader.read(bytes);
                if (message.isCompleted()) {
                    PorticusBukkitEvent.call(player, message.getMessages().get(0).getUID(), message.build());
                }
            } catch (IOException ex) {
                ex.printStackTrace();
            }
        }
    }
}
