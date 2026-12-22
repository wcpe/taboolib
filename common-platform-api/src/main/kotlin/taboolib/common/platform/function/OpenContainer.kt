package taboolib.common.platform.function

import taboolib.common.OpenContainer
import taboolib.common.platform.PlatformFactory
import taboolib.common.platform.service.PlatformOpenContainer

/**
 * 当前插件的开放接口服务。
 *
 * 不做进程级记忆化：共享框架模式下服务实例按插件上下文隔离，必须每次解析。
 */
val openContainerService: PlatformOpenContainer
    get() = PlatformFactory.getService()

/**
 * 获取当前服务端中运行的所有开放接口
 */
fun getOpenContainers(): List<OpenContainer> {
    return openContainerService.getOpenContainers()
}

/**
 * 获取特定名称的开放接口
 *
 * @param name 接口名称
 */
fun getOpenContainer(name: String): OpenContainer? {
    return openContainerService.getOpenContainer(name)
}