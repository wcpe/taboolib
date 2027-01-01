package top.wcpe.shared.taboolib.platform;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import taboolib.common.ProviderDiagnostics;

import java.util.List;

/**
 * 旧版 Bukkit 容器仅识别以 platform.BukkitPlugin 结尾的入口，
 * 并用 taboolib 前的非空包名前缀定位同一插件的 OpenAPI。
 */
public final class BukkitPlugin extends taboolib.platform.BukkitPlugin {

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equalsIgnoreCase("taboolib")) {
            return super.onCommand(sender, command, label, args);
        }
        for (String line : ProviderDiagnostics.execute(canDiagnose(sender), getServer().getName(), getServer().getBukkitVersion(), args)) {
            sender.sendMessage(line);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (command.getName().equalsIgnoreCase("taboolib")) {
            return ProviderDiagnostics.complete(canDiagnose(sender), args);
        }
        return super.onTabComplete(sender, command, alias, args);
    }

    private static boolean canDiagnose(CommandSender sender) {
        return sender instanceof ConsoleCommandSender
                || (sender instanceof Player && sender.hasPermission("taboolib.diagnostics"));
    }
}
