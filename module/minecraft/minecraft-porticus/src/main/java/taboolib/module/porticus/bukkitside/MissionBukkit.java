package taboolib.module.porticus.bukkitside;

import kotlin.Unit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;
import taboolib.common.platform.function.ExecutorKt;
import taboolib.module.porticus.Porticus;
import taboolib.module.porticus.PorticusMission;
import taboolib.module.porticus.common.MessageBuilder;

import java.io.IOException;
import java.util.UUID;

/**
 * Porticus
 * taboolib.module.porticus.bukkitside.MissionBukkit
 *
 * @author bkm016
 * @since 2020/10/15 10:03 下午
 */
public class MissionBukkit extends PorticusMission {

    private final Plugin plugin = JavaPlugin.getProvidingPlugin(Porticus.class);

    public MissionBukkit() {
    }

    public MissionBukkit(UUID uid) {
        super(uid);
    }

    @Override
    public void run(@NotNull Object target) {
        super.run(target);
        if (target instanceof Player) {
            sendBukkitMessage((Player) target, command);
        } else {
            throw new IllegalStateException("target must be Player");
        }
    }

    public void sendBukkitMessage(Player player, String[] command) {
        ExecutorKt.submit(false, true, 0, 0, task -> {
            try {
                for (byte[] bytes : MessageBuilder.create(command)) {
                    player.sendPluginMessage(plugin, Porticus.INSTANCE.getChannelId(), bytes);
                }
            } catch (IOException e) {
                e.printStackTrace();
            }
            return Unit.INSTANCE;
        });
    }
}
