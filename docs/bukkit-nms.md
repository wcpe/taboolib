# Bukkit NMS、ItemTag 与数据包

本文对应构建插件 3.1.0 的 `BukkitNMS` 及扩展模块：`bukkit-nms`、`bukkit-nms-stable`、`bukkit-nms-legacy`、`bukkit-nms-tag`、`bukkit-nms-tag-modern`、`bukkit-nms-tag-legacy`、`bukkit-nms-data-serializer`、对应 1.20.5/26 版本实现和 `BukkitUtil`。模块组合以[模块索引](modules.md)为准，项目配置见[入门](getting-started.md)。

## 1. 依赖与版本边界

```kotlin
import io.izzel.taboolib.gradle.Bukkit
import io.izzel.taboolib.gradle.BukkitNMSItemTag
import io.izzel.taboolib.gradle.BukkitNMSDataSerializer
import io.izzel.taboolib.gradle.Basic

taboolib {
    env {
        install(Basic, Bukkit, BukkitNMSItemTag, BukkitNMSDataSerializer)
        sharedTabooLib = true
    }
    version { taboolib = "6.5.1"; coroutines = "1.8.1" }
}
```

`BukkitNMSItemTag` 的模块链含 `bukkit-nms`、三个 ItemTag 实现和 `minecraft-chat`；数据序列化组合含 `bukkit-nms-data-serializer`、`nms-data-serializer-12005`、`nms-data-serializer-legacy`、`nms-data-serializer-26`。不要只安装上层 API 而漏掉版本实现。

`MinecraftVersion.versionId` 是 TabooLib 数字版本，例如 1.20.5 为 12005、1.21.1 为 12101、26.1.2 为 260102。当前支持表明确跳过若干版本；生产入口应在启动时检查 `MinecraftVersion.isSupported`，对 `isSkipped` 或不支持版本给出明确禁用信息。

## 2. NMS 代理和版本分发

NMS 接口只声明稳定业务方法，具体实现用同名后缀类配合 `nmsProxy` 生成。框架会按当前运行版本转译并缓存实例；高版本实现可能在低版本被反射探测到时，使用 `versionAdaptor` 的 `guard`，避免“能加载但语义错误”。

```kotlin
import org.bukkit.entity.Player
import taboolib.module.nms.MinecraftVersion
import taboolib.module.nms.nmsProxy
import taboolib.module.nms.versionAdaptor
import taboolib.module.nms.versionStrategy

abstract class PlayerTitleNms {
    abstract fun send(player: Player, text: String)
}

private val titleImpl = versionAdaptor(
    versionStrategy("modern", { MinecraftVersion.versionId >= 12005 }) {
        nmsProxy<PlayerTitleNms>("{name}Modern")
    },
    versionStrategy("legacy", { MinecraftVersion.versionId < 12005 }) {
        nmsProxy<PlayerTitleNms>("{name}Legacy")
    },
)

fun sendTitle(player: Player, text: String) {
    titleImpl().send(player, text)
}
```

工厂失败时，`VersionAdaptor` 会继续尝试兼容失败（如缺类、缺方法、反射失败）并在全部失败后抛出带策略名的异常；初始化错误不应被吞掉。自定义实现必须按实际映射类编译，并在每个目标版本启动时观察 `selectedName`。

## 3. ItemTag：读取、深层写入和复制

`ItemStack.getItemTag(onlyCustom = true)` 读取标签；`setItemTag` 返回新物品，不修改原物品；`ItemTag.saveTo` 则会修改传入物品。1.20.5 以后 `onlyCustom` 区分自定义数据和原版组件，1.20.4 及以下该参数无效。

```kotlin
import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import taboolib.module.nms.ItemTag
import taboolib.module.nms.getItemTag
import taboolib.module.nms.setItemTag

fun taggedStone(): ItemStack {
    val source = ItemStack(Material.STONE)
    val tag = ItemTag()
    tag.putDeep("myplugin.owner", "example")
    tag.putDeep("myplugin.level", 3)
    return source.setItemTag(tag)
}

fun readLevel(item: ItemStack): Int? {
    return item.getItemTag().getDeep("myplugin.level")?.asInt()
}
```

`ItemTag` 支持 `put`、`putDeep`、`getDeep`、`removeDeep`、列表、复合值和 JSON 往返。需要修改现有物品时可以 `item.getItemTag().apply { putDeep(...) }.saveTo(item)`；需要保持原物品不变则使用 `setItemTag` 的返回值。业务读取应检查空物品，不要把原版组件全部当作自定义字段。

## 4. ItemTagReader 与可破坏/放置组件

`ItemTagReader` 适合带默认值的读取；修改后必须调用 `write(item)` 或 `saveToItem(item)`，只改 reader 内存对象不会写回物品。

```kotlin
import org.bukkit.inventory.ItemStack
import taboolib.module.nms.itemTagReader
import taboolib.module.nms.setItemCanBreak
import taboolib.module.nms.hasItemCanBreak

fun markTool(item: ItemStack): ItemStack {
    val result = item.setItemCanBreak(listOf("minecraft:stone"))
    check(result.hasItemCanBreak())
    result.itemTagReader {
        this["myplugin.uses"] = 1
        write(result)
    }
    return result
}
```

`setItemCanBreak`、`setItemCanPlaceOn` 返回新物品；`remove…` 同样返回副本。无效方块键由服务端实现处理，调用方应以 `hasItemCanBreak`/`hasItemCanPlaceOn` 的结果做可观察验证。

## 5. 数据序列化

`createDataSerializer` 和 `dataSerializerBuilder` 返回版本适配的序列化器。写入类型后调用 `build()` 得到底层缓冲对象；如果返回的是 Netty `ByteBuf`，使用完必须 `release()`。

```kotlin
import io.netty.buffer.ByteBuf
import taboolib.module.nms.createDataSerializer

fun encodeExample(): Int {
    val buffer = createDataSerializer {
        writeInt(0x13572468)
        writeString("hello")
        writeNullable("可选值") { writeString(it) }
    }.build() as ByteBuf
    return try {
        buffer.readInt()
    } finally {
        buffer.release()
    }
}
```

还可写入 UUID、方块坐标、VarInt 数组、可空值、EnumSet、固定 BitSet、UTF 字符串和组件。`writeMetadataLegacy` 仅用于 1.19.3 以前版本；超长字符串和超大 BitSet 会抛 `EncoderException`，不要用捕获异常代替长度校验。

## 6. 数据包、实体 AI 与线程

`PacketSendEvent`/`PacketReceiveEvent` 提供 `player` 和 `Packet`，可读写字段或 `overwrite` 原始包。自 6.2 起，被取消的数据包不能通过重新设置 `isCancelled = false` 放行；只在明确需要拦截时取消。注册包监听会触发 Channel 注入，按需启用，避免无业务地给所有玩家增加开销。

实体 AI 的 `SimpleAi` 生命周期是 `shouldExecute`、`continueExecute`、`startTask`、`updateTask`、`resetTask`；可用 `addGoalAi`、`replaceGoalAi`、`removeGoalAi` 管理目标。AI、导航、实体属性和玩家操作都必须在实体归属线程执行；Folia 使用[调度指南](scheduling.md)中的 `submitEntityOwned`，实体退役后停止任务。

## 7. 可观察验收

1. 在每个目标服务端启动并检查 `MinecraftVersion.runningVersion`、`versionId`、`isSupported` 和版本策略 `selectedName`。
2. ItemTag 测试确认 `setItemTag` 不改变 source，返回物品能读回 `myplugin.*`；JSON 往返后深层字段仍存在。
3. `ItemTagReader` 修改后调用 `write`，重新 `getItemTag` 能读到计数；不调用 write 时应明确视为未持久化。
4. 数据序列化读取到 `0x13572468`，并在 finally 释放 `ByteBuf`；检查 UUID、VarInt 和可空值边界。
5. E2E 的 NMS 包、ItemTag、DataSerializer 和 AI 用例分别验证连接、发包/收包、标签回写、缓冲读取和 AI 生命周期。

常见错误：漏装版本实现导致代理初始化失败；把 1.20.5+ 组件当旧 NBT 直接改；误以为 `setItemTag` 会原地修改；reader 改动未 write；跨版本类名硬编码；在异步线程访问实体或区块；取消数据包后试图重新放行。