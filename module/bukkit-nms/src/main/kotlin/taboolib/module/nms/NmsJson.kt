package taboolib.module.nms

import com.google.gson.JsonElement
import com.google.gson.JsonParser

// 旧版服务端提供的 Gson 没有静态 parseString，映射、语言文件和物品标签统一使用兼容入口。
@JvmSynthetic
@Suppress("DEPRECATION")
fun parseNmsJson(text: String): JsonElement = JsonParser().parse(text)
