package top.wcpe.shared.taboolib.platform;

/**
 * 旧版 Bukkit 容器仅识别以 platform.BukkitPlugin 结尾的入口，
 * 并用 taboolib 前的非空包名前缀定位同一插件的 OpenAPI。
 */
public final class BukkitPlugin extends taboolib.platform.BukkitPlugin {
}
