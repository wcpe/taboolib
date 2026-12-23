package taboolib.module.configuration

import taboolib.common.Inject
import taboolib.common.LifeCycle
import taboolib.common.TabooLibContext
import taboolib.common.io.newFile
import taboolib.common.platform.Awake
import taboolib.common.platform.function.getDataFolder
import taboolib.common.platform.function.submitAsync
import java.io.File
import java.util.concurrent.ConcurrentHashMap

private const val LOCAL_DATA_STATE_KEY = "taboolib.module.configuration.LocalData.state"

private class LocalDataState(val dataFolder: File) {

    val fileMap = ConcurrentHashMap<String, Configuration>()

    @Volatile
    var saveTaskRegistered = false
}

private fun localDataState(context: TabooLibContext): LocalDataState {
    return context.extensions.computeIfAbsent(LOCAL_DATA_STATE_KEY) {
        LocalDataState(getDataFolder())
    } as LocalDataState
}

/**
 * 创建一个临时的本地数据文件
 *
 * @param path 文件路径
 * @param saveTime 自动保存时间
 * @param type 文件类型
 * @return [Configuration]
 */
fun createTempData(path: String, saveTime: Long = 1200, type: Type? = null): Configuration {
    val context = TabooLibContext.current()
    val state = localDataState(context)
    state.fileMap[path]?.let { return it }
    if (!state.saveTaskRegistered) {
        synchronized(state) {
            if (!state.saveTaskRegistered) {
                submitAsync(period = saveTime) { saveLocalData(context) }
                // 只有调度器确认注册成功后才记账，注册失败时允许后续调用重试。
                state.saveTaskRegistered = true
            }
        }
    }
    return state.fileMap.computeIfAbsent(path) {
        Configuration.loadFromFile(newFile(state.dataFolder, path, create = true), type)
    }
}

@Deprecated("Use createTempData instead.", ReplaceWith("createTempData(path, saveTime, type)"))
fun createLocal(path: String, saveTime: Long = 1200, type: Type? = null): Configuration {
    return createTempData(path, saveTime, type)
}

private fun saveLocalData(context: TabooLibContext) {
    val state = context.extensions[LOCAL_DATA_STATE_KEY] as? LocalDataState ?: return
    state.fileMap.forEach { (path, configuration) ->
        configuration.saveToFile(File(state.dataFolder, path))
    }
}

@Inject
object LocalData {

    @Awake(LifeCycle.DISABLE)
    fun saveAll() {
        saveLocalData(TabooLibContext.current())
    }
}
