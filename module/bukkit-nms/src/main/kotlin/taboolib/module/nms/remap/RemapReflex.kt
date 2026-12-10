package taboolib.module.nms.remap

import org.tabooproject.reflex.ReflexRemapper
import taboolib.common.io.isDevelopmentMode
import taboolib.common.io.newFile
import taboolib.common.platform.function.getDataFolder
import taboolib.module.nms.MinecraftVersion
import taboolib.platform.bukkit.Exchanges
import java.util.concurrent.ConcurrentHashMap

/**
 * TabooLib
 * taboolib.module.nms.remap.RemapReflex
 *
 * @author 坏黑
 * @since 2024/7/21 17:56
 */
abstract class RemapReflex : ReflexRemapper {

    // 环境信息
    val isUniversal = MinecraftVersion.isUniversal
    val major = MinecraftVersion.major

    // 缓存信息
    val fieldRemapCacheMap = Exchanges.getOrPut("reflex_remap_field_cache") { ConcurrentHashMap<String, String>() }
    val methodRemapCacheMap = Exchanges.getOrPut("reflex_remap_method_cache") { ConcurrentHashMap<String, String>() }
    val descriptorTypeCacheMap = Exchanges.getOrPut("reflex_remap_descriptor_type_cache") { ConcurrentHashMap<String, List<Class<*>>>() }

    // 映射信息（懒加载：映射表全量构建约十万对象，仅在真实发生 NMS 成员查找时才解析，
    // 不使用 NMS 的插件不为映射表付出内存。委托本身线程安全，反射查找并发下只构建一次。）
    val spigotMapping by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { MinecraftVersion.spigotMapping }
    val paperMapping by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { MinecraftVersion.paperMapping }

    init {
        if (isDevelopmentMode) {
            newFile(getDataFolder(), ".dev/remap.txt").delete()
        }
    }

    fun saveField(namespace: String, old: String, new: String) {
        fieldRemapCacheMap[namespace] = new
        // 开发者模式下保存映射信息
        if (isDevelopmentMode) {
            newFile(getDataFolder(), ".dev/remap.txt").appendText("f\t$namespace\t$old\t$new\n")
        }
    }

    fun saveMethod(namespace: String, old: String, new: String, descriptor: String?) {
        methodRemapCacheMap[namespace] = new
        // 开发者模式下保存映射信息
        if (isDevelopmentMode) {
            newFile(getDataFolder(), ".dev/remap.txt").appendText("m\t$namespace\t$old\t$new\t$descriptor\n")
        }
    }

    /**
     * 这里存在一个潜在问题，与 NMSProxy 不同的是无法确认它来自何种对照表
     * 因此要从两边猜
     */
    fun matchName(name: String): Pair<String?, String?> {
        val className = name.replace('/', '.')
        // 非 NMS 类不可能命中映射表（表内仅 net.minecraft 条目），提前返回避免为无关反射触发映射表构建。
        // 未加守卫前，框架对任意类的首次 reflex 调用都会经此加载全量映射（十万余对象），与是否使用 NMS 无关。
        if (!className.startsWith("net.minecraft.")) {
            return null to null
        }
        var spigotName = paperMapping.classMapMojangToSpigot[className]
        val mojangName: String?
        // 不为空说明 name 是 Mojang 名
        if (spigotName != null) {
            mojangName = className
        } else {
            spigotName = className
            mojangName = paperMapping.classMapSpigotToMojang[className]
        }
        return spigotName to mojangName
    }

    fun translate(key: String): String {
        return MinecraftVersion.paperMapping.classMapSpigotToMojang[key.replace('/', '.')] ?: key
    }
}