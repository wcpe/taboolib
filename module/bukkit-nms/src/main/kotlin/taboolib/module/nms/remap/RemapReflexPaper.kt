package taboolib.module.nms.remap

/**
 * TabooLib
 * taboolib.module.nms.remap.RefRemapper
 *
 * 只有 Paper 1.20.6+ 才会启用该类
 *
 * @author sky
 * @since 2021/6/18 5:43 下午
 */
@Suppress("DuplicatedCode")
class RemapReflexPaper : RemapReflex() {

    override fun field(name: String, field: String): String {
        val namespace = "$name#$field"
        return if (fieldRemapCacheMap.containsKey(namespace)) {
            fieldRemapCacheMap[namespace]!!
        } else {
            val (spigotName, mojangName) = matchName(name)
            if (spigotName == null || mojangName == null) {
                saveField(namespace, field, field)
                return field
            }
            // 还原
            val obf = spigotMapping.fieldsByPath(spigotName).firstOrNull { it.translateName == field || it.mojangName == field }?.mojangName
            // 重映射
            val deobf = paperMapping.fieldsByPath(mojangName).firstOrNull { it.mojangName == obf }?.translateName ?: field
            saveField(namespace, field, deobf)
            deobf
        }
    }

    override fun method(name: String, method: String, vararg parameter: Any?): String {
        val namespace = "$name#$method(${parameter.joinToString(",") { it?.javaClass?.name.toString() }})"
        return if (methodRemapCacheMap.containsKey(namespace)) {
            methodRemapCacheMap[namespace]!!
        } else {
            val (spigotName, mojangName) = matchName(name)
            if (spigotName == null || mojangName == null) {
                saveMethod(namespace, method, method, null)
                return method
            }
            val pArray: Array<Any?> = arrayOf(*parameter)
            // 还原
            val findObf = spigotMapping.methodsByPath(spigotName).firstOrNull {
                // 判断方法描述符获取准确方法
                (it.translateName == method || it.mojangName == method) && RemapHelper.checkParameterType(pArray, it.descriptor)
            }
            val obf = findObf?.mojangName ?: method
            // 重映射
            val findDeobf = paperMapping.methodsByPath(mojangName).firstOrNull {
                it.mojangName == obf && RemapHelper.checkParameterType(pArray, it.descriptor)
            }
            val deobf = findDeobf?.translateName ?: method
            saveMethod(namespace, method, deobf, "${findObf?.descriptor}->${findDeobf?.descriptor} (${parameter.joinToString(",") { p -> p?.javaClass?.name.toString() }})")
            deobf
        }
    }
}