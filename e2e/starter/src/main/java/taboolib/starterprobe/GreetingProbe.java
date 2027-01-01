package taboolib.starterprobe;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** 只在临时 Paper 实例检查命令、框架归属和真实注入，不记录玩家或服务端信息。 */
public final class GreetingProbe extends JavaPlugin {
    private final Set<Object> instances = Collections.newSetFromMap(new IdentityHashMap<>());

    @Override
    public void onEnable() {
        Bukkit.getScheduler().runTaskLater(this, this::verify, 20L);
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("验收条件未满足");
    }

    private static void save(String name, String value) {
        try {
            Files.writeString(Path.of(name), value);
        } catch (Exception ex) {
            throw new IllegalStateException("无法写入验收回执");
        }
    }

    @Override
    public void onDisable() {
        save("stopped", "PASS");
    }

    private void verify() {
        String stage = "环境";
        try {
            require(Bukkit.isPrimaryThread() && Bukkit.getVersion().equals("git-Paper-196 (MC: 1.20.1)"));
            require(Bukkit.getIp().equals("127.0.0.1") && Bukkit.getPort() == Integer.getInteger("starter.port"));
            boolean shared = Boolean.getBoolean("starter.shared");
            Plugin provider = Bukkit.getPluginManager().getPlugin("TabooLib");
            if (shared) {
                require(provider != null && provider.isEnabled());
                require(provider.getDescription().getVersion().equals(System.getProperty("starter.version")));
            } else {
                require(provider == null);
            }
            var type = shared ? "Shared" : "Embedded";
            for (String suffix : List.of(type, type + "Ioc")) {
                stage = "Greeting" + suffix;
                checkPlugin(suffix, provider);
            }
            save("verified", "PASS");
        } catch (Throwable failure) {
            save("verified", stage);
        }
    }

    private void checkPlugin(String suffix, Plugin provider) throws ReflectiveOperationException {
        String name = "Greeting" + suffix;
        String pkg = "dev.example." + name.toLowerCase(Locale.ROOT);
        boolean shared = provider != null;
        Plugin plugin = Bukkit.getPluginManager().getPlugin(name);
        require(plugin != null && plugin.isEnabled());
        require(plugin.getDescription().getDepend().contains("TabooLib") == shared);
        require(!plugin.getDescription().getSoftDepend().contains("TabooLib"));
        var loader = plugin.getClass().getClassLoader();
        var framework = shared ? plugin.getClass().getSuperclass() : plugin.getClass();
        require(instances.add(loader));
        require(framework.getClassLoader() == (shared ? provider.getClass().getClassLoader() : loader));
        require(framework.getName().equals((shared ? "" : pkg + ".") + "taboolib.platform.BukkitPlugin"));
        var contextField = framework.getDeclaredField("pluginContext");
        contextField.setAccessible(true);
        Object context = contextField.get(plugin);
        require(instances.add(context) && context.getClass().getMethod("getOwner").invoke(context) == plugin);
        require(context.getClass().getField("currentLifeCycle").get(context).toString().equals("ACTIVE"));

        String label = "hello" + suffix.toLowerCase(Locale.ROOT);
        var command = Bukkit.getPluginCommand(label);
        require(command != null && command.isRegistered() && command.getPlugin() == plugin);
        List<String> messages = new ArrayList<>();
        var sender = (CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(),
                new Class<?>[]{CommandSender.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getName", "toString" -> suffix;
                    case "isOp", "hasPermission", "isPermissionSet" -> true;
                    case "getServer" -> Bukkit.getServer();
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "sendMessage" -> {
                        Object value = args[args.length - 1];
                        if (value instanceof String[] lines) messages.addAll(List.of(lines));
                        else messages.add(String.valueOf(value));
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException();
                });
        require(command.execute(sender, label, new String[0]));
        require(messages.equals(List.of("你好，" + suffix + "！")));

        var handler = loader.loadClass(pkg + ".GreetingCommand");
        var serviceType = loader.loadClass(pkg + ".GreetingService");
        var serviceField = handler.getDeclaredField("service");
        serviceField.setAccessible(true);
        var service = serviceField.get(handler.getField("INSTANCE").get(null));
        require(serviceType.isInstance(service) && instances.add(service));
        if (suffix.endsWith("Ioc")) {
            var containerType = loader.loadClass(pkg + ".ioc.bean.BeanContainer");
            Object container = containerType.getField("INSTANCE").get(null);
            require(containerType.getClassLoader() == loader && instances.add(container));
            require(Boolean.TRUE.equals(containerType.getMethod("getInitialized").invoke(container)));
            Object bean = containerType.getMethod("getBean", Class.class, String.class).invoke(container, serviceType, null);
            require(bean == service);
        }
    }
}
