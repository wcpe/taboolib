package taboolib.common.platform.event

import org.tabooproject.reflex.ClassAnnotation
import org.tabooproject.reflex.ClassMethod
import org.tabooproject.reflex.ReflexClass
import taboolib.common.Inject
import taboolib.common.LifeCycle
import taboolib.common.event.InternalEvent
import taboolib.common.event.InternalEventBus
import taboolib.common.inject.ClassVisitor
import taboolib.common.platform.Awake
import taboolib.common.platform.Ghost
import taboolib.common.platform.Platform
import taboolib.common.platform.function.*
import taboolib.common.util.optional
import taboolib.common.util.t
import java.util.concurrent.CompletableFuture
import java.util.function.Function

@Suppress("DuplicatedCode")
@Awake
@Inject
class EventBus : ClassVisitor(-1) {

    companion object {
        /**
         * 已注册的框架级监听器（类名#方法名#事件类）。
         * <p>
         * 共享框架模式下每个插件上下文都会扫描到提供者 jar 内的框架模块类，若不做去重，
         * 同一个 `@SubscribeEvent`（例如 UI 的点击监听、虚拟库存包监听）会被注册 N 份，
         * 一次事件触发 N 次回调（实测一次商店点击触发 5 次购买流程）。
         * 框架模块的监听器是进程级全局监听，只注册一次即可；插件业务类仍按各自上下文注册。
         * <p>
         * 必须放在伴生对象/静态域：EventBus 实例本身按插件上下文分别创建。
         */
        private val registeredFrameworkListeners = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    }

    @Suppress("UNCHECKED_CAST")
    override fun visit(method: ClassMethod, owner: ReflexClass) {
        if (method.isAnnotationPresent(SubscribeEvent::class.java) && method.parameter.isNotEmpty()) {
            val ownerName = owner.name ?: ""
            if (taboolib.common.TabooLibContext.isFrameworkClass(ownerName)) {
                val key = "$ownerName#${method.name ?: ""}#${method.parameter[0].name}"
                if (!registeredFrameworkListeners.add(key)) {
                    return
                }
            }
            val anno = method.getAnnotation(SubscribeEvent::class.java)
            val bind = anno.property("bind", "")
            val optionalEvent = if (bind.isNotEmpty()) {
                try {
                    Class.forName(bind)
                } catch (ex: ClassNotFoundException) {
                    null
                }
            } else {
                null
            }
            val listenType = try {
                method.parameter[0].instance
            } catch (_: ClassNotFoundException) {
                null
            }
            // 未找到事件类
            if (listenType == null) {
                // 忽略警告
                if (!method.isAnnotationPresent(Ghost::class.java)) {
                    warning(
                        """
                            事件 ${method.parameter[0].name} 未能找到，可使用 @Ghost 关闭此警告。
                            ${method.parameter[0].name} not found, use @Ghost to turn off this warning.
                        """.t()
                    )
                }
                return
            }
            optional(anno) {
                val obj = findInstance(owner)
                // 内部事件处理
                if (InternalEvent::class.java.isAssignableFrom(listenType)) {
                    val priority = anno.enum("priority", EventPriority.NORMAL)
                    val ignoreCancelled = anno.property("ignoreCancelled", false)
                    InternalEventBus.listen(listenType as Class<InternalEvent>, priority.level, ignoreCancelled) { invoke(obj, method, it) }
                    return
                }
                // 判定运行平台
                when (runningPlatform) {
                    Platform.BUKKIT -> registerBukkit(method, optionalEvent, anno, obj)
                    Platform.BUNGEE -> registerBungee(method, optionalEvent, anno, obj)
                    Platform.VELOCITY -> registerVelocity(method, optionalEvent, anno, obj)
                    Platform.AFYBROKER -> registerAfyBroker(method, optionalEvent, anno, obj)
                    Platform.HYTALE -> registerHytale(method, optionalEvent, anno, obj)
                    else -> {}
                }
            }
        }
    }

    private fun registerBukkit(method: ClassMethod, optionalBind: Class<*>?, event: ClassAnnotation, obj: Any?) {
        val priority = event.enum("priority", EventPriority.NORMAL)
        val ignoreCancelled = event.property("ignoreCancelled", false)
        val listenType = method.parameterTypes[0]
        if (listenType == OptionalEvent::class.java) {
            if (optionalBind != null) {
                registerBukkitListener(optionalBind, priority, ignoreCancelled) { invoke(obj, method, it, true) }
            }
        } else {
            registerBukkitListener(listenType, priority, ignoreCancelled) { invoke(obj, method, it) }
        }
    }

    private fun registerBungee(method: ClassMethod, optionalBind: Class<*>?, event: ClassAnnotation, obj: Any?) {
        val annoLevel = event.property("level", -1)
        val level = if (annoLevel != 0) annoLevel else event.enum("priority", EventPriority.NORMAL).level
        val ignoreCancelled = event.property("ignoreCancelled", false)
        val listenType = method.parameterTypes[0]
        if (listenType == OptionalEvent::class.java) {
            if (optionalBind != null) {
                registerBungeeListener(optionalBind, level, ignoreCancelled) { invoke(obj, method, it, true) }
            }
        } else {
            registerBungeeListener(listenType, level, ignoreCancelled) { invoke(obj, method, it) }
        }
    }

    private fun registerAfyBroker(method: ClassMethod, optionalBind: Class<*>?, event: ClassAnnotation, obj: Any?) {
        val annoLevel = event.property("level", -1)
        val level = if (annoLevel != 0) annoLevel else event.enum("priority", EventPriority.NORMAL).level
        val ignoreCancelled = event.property("ignoreCancelled", false)
        val listenType = method.parameterTypes[0]
        if (listenType == OptionalEvent::class.java) {
            if (optionalBind != null) {
                registerAfyBrokerListener(optionalBind, level, ignoreCancelled) { invoke(obj, method, it, true) }
            }
        } else {
            registerAfyBrokerListener(listenType, level, ignoreCancelled) { invoke(obj, method, it) }
        }
    }

    private fun registerVelocity(method: ClassMethod, optionalBind: Class<*>?, event: ClassAnnotation, obj: Any?) {
        val postOrder = event.enum("postOrder", PostOrder.NORMAL)
        val listenType = method.parameterTypes[0]
        if (listenType == OptionalEvent::class.java) {
            if (optionalBind != null) {
                registerVelocityListener(optionalBind, postOrder) { invoke(obj, method, it, true) }
            }
        } else {
            registerVelocityListener(listenType, postOrder) { invoke(obj, method, it) }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun registerHytale(method: ClassMethod, optionalBind: Class<*>?, event: ClassAnnotation, obj: Any?) {
        val priority = event.property("level", 0).toShort()
        val hytaleType = event.enum("eventType", HytaleEventType.NORMAL)
        val hytaleKey = event.property("eventKey", "").ifEmpty { null }
        val listenType = method.parameterTypes[0]
        val eventClass = if (listenType == OptionalEvent::class.java) optionalBind ?: return else listenType
        val optional = listenType == OptionalEvent::class.java
        val handler = when (hytaleType) {
            HytaleEventType.NORMAL -> HytaleEventHandler.Normal(priority, hytaleKey) { invoke(obj, method, it, optional) }
            HytaleEventType.GLOBAL -> HytaleEventHandler.Global(priority) { invoke(obj, method, it, optional) }
            HytaleEventType.UNHANDLED -> HytaleEventHandler.Unhandled(priority) { invoke(obj, method, it, optional) }
            HytaleEventType.ASYNC -> HytaleEventHandler.Async(priority, hytaleKey, invokeAsync(obj, method, optional))
            HytaleEventType.ASYNC_GLOBAL -> HytaleEventHandler.AsyncGlobal(priority, invokeAsync(obj, method, optional))
            HytaleEventType.ASYNC_UNHANDLED -> HytaleEventHandler.AsyncUnhandled(priority, invokeAsync(obj, method, optional))
            HytaleEventType.ECS -> {
                // ECS 事件支持第二个参数接收 context
                if (method.parameter.size >= 2) {
                    HytaleEventHandler.EcsEntity<Any, Any> { ctx, e -> invokeEcs(obj, method, e, ctx, optional) }
                } else {
                    HytaleEventHandler.EcsEntity<Any, Any> { _, e -> invoke(obj, method, e, optional) }
                }
            }
        }
        registerHytaleListener(eventClass as Class<Any>, handler)
    }

    private fun invoke(obj: Any?, method: ClassMethod, it: Any, optional: Boolean = false) {
        if (obj != null) {
            method.invoke(obj, if (optional) OptionalEvent(it) else it)
        } else {
            method.invokeStatic(if (optional) OptionalEvent(it) else it)
        }
    }

    private fun invokeEcs(obj: Any?, method: ClassMethod, event: Any, ctx: Any, optional: Boolean = false) {
        if (obj != null) {
            method.invoke(obj, if (optional) OptionalEvent(event) else event, ctx)
        } else {
            method.invokeStatic(if (optional) OptionalEvent(event) else event, ctx)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun invokeAsync(obj: Any?, method: ClassMethod, optional: Boolean): Function<CompletableFuture<Any>, CompletableFuture<Any>> {
        return Function { future ->
            val result = if (obj != null) {
                method.invoke(obj, if (optional) OptionalEvent(future) else future)
            } else {
                method.invokeStatic(if (optional) OptionalEvent(future) else future)
            }
            result as CompletableFuture<Any>
        }
    }

    override fun getLifeCycle(): LifeCycle {
        return LifeCycle.ENABLE
    }
}