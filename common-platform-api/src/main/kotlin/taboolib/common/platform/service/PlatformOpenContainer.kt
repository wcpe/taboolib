package taboolib.common.platform.service

import taboolib.common.Inject
import taboolib.common.OpenContainer
import taboolib.common.platform.PlatformService

@Inject
@PlatformService
interface PlatformOpenContainer {

    /** 跨容器调用的回调地址。共享框架可以由提供者统一接收回调。 */
    val localContainerName: String
        get() = taboolib.common.platform.function.pluginId

    fun getOpenContainers(): List<OpenContainer>

    fun getOpenContainer(name: String): OpenContainer?
}