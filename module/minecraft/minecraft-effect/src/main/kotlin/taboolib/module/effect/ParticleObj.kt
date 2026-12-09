package taboolib.module.effect

import taboolib.common.platform.function.schedulerService
import taboolib.common.platform.function.submit
import taboolib.common.platform.function.submitLocationOwned
import taboolib.common.platform.service.PlatformExecutor.PlatformTask
import taboolib.common.util.Location
import taboolib.module.effect.math.Matrix

/**
 * 表示一个特效对象
 *
 * @author Zoyn
 */
abstract class ParticleObj(var spawner: ParticleSpawner) {

    open lateinit var origin: Location
    open var period = 0L

    var showType = ShowType.NONE

    private var running = false
    private var matrix: Matrix? = null
    private var task: PlatformTask? = null

    private var incrementX = 0.0
    private var incrementY = 0.0
    private var incrementZ = 0.0

    open fun getIncrementX(): Double {
        return incrementX
    }

    open fun getIncrementY(): Double {
        return incrementY
    }

    open fun getIncrementZ(): Double {
        return incrementZ
    }

    open fun setIncrementX(incrementX: Double): ParticleObj {
        this.incrementX = incrementX
        return this
    }

    open fun setIncrementY(incrementY: Double): ParticleObj {
        this.incrementY = incrementY
        return this
    }

    open fun setIncrementZ(incrementZ: Double): ParticleObj {
        this.incrementZ = incrementZ
        return this
    }

    /**
     * 得到该特效对象的矩阵
     *
     * @return [Matrix]
     */
    open fun getMatrix(): Matrix? {
        return matrix
    }

    /**
     * 给该特效对象叠加一个矩阵
     *
     * @param matrix 给定的矩阵
     * @return [ParticleObj]
     */
    open fun addMatrix(matrix: Matrix): ParticleObj {
        if (this.matrix == null) {
            setMatrix(matrix)
            return this
        }
        this.matrix = matrix.multiply(this.matrix)
        return this
    }

    /**
     * 给该特效对象设置一个矩阵
     * 该方法将会直接覆盖之前所有已经变换好的矩阵
     *
     * @param matrix 给定的矩阵
     * @return [ParticleObj]
     */
    open fun setMatrix(matrix: Matrix?): ParticleObj {
        this.matrix = matrix
        return this
    }
    /**
     * 移除该特效对象的矩阵
     * @return [ParticleObj]
     */
    open fun removeMatrix(): ParticleObj {
        matrix = null
        return this
    }

    fun hasMatrix(): Boolean {
        return matrix != null
    }

    abstract fun show()

    abstract fun calculateLocations(): List<Location>


    /**
     * 未显式设置原点的自定义特效以首个计算点作为调度锚点，避免新增归属调度破坏既有子类。
     */
    protected fun ownedAnchor(): Location {
        if (::origin.isInitialized) {
            return origin
        }
        return calculateLocations().firstOrNull() ?: error("特效没有任何可调度位置")
    }

    /**
     * 在特效锚点所属位置线程执行周期任务。
     *
     * Java 形状类经本方法复用统一的归属调度入口，避免散落直接调用顶层函数。
     */
    protected fun submitAtLocation(location: Location, period: Long, executor: PlatformTask.() -> Unit): PlatformTask {
        // period=0 是一次性任务。归属 API 的零延迟内联路径会让它在启动调用返回前执行，
        // 使调用方失去取消机会；推迟到下一 tick 才与普通 submit 的历史调度语义一致。
        val delay = if (period <= 0) 1L else 0L
        return submitLocationOwned(location, delay = delay, period = period, executor = executor)
    }

    /**
     * 区域化平台按位置归属执行，非区域化平台保留调用点原有的异步调度语义。
     */
    protected fun submitAtLocationOrLegacyAsync(location: Location, period: Long, executor: PlatformTask.() -> Unit): PlatformTask {
        return if (schedulerService?.isRegionized() == true) {
            submitAtLocation(location, period, executor)
        } else {
            submit(async = true, period = period, executor = executor)
        }
    }

    open fun alwaysShow() {
        fun start() {
            running = true
            task = submitAtLocation(ownedAnchor(), period) {
                if (running) {
                    show()
                }
            }
            showType = ShowType.ALWAYS_SHOW
        }

        if (running) {
            turnOffTask()
            // 此处的延迟 2tick 是为了防止turnOffTask还没把特效给关闭时的缓冲
            submit(delay = 2) {
                start()
            }
        } else {
            start()
        }
    }

    open fun alwaysShowAsync() {
        fun start() {
            running = true
            task = submit(period = period, async = true) {
                if (running) {
                    show()
                }
            }
            showType = ShowType.ALWAYS_SHOW_ASYNC
        }

        if (running) {
            turnOffTask()
            // 此处的延迟 2tick 是为了防止turnOffTask还没把特效给关闭时的缓冲
            submit(delay = 2) {
                start()
            }
        } else {
            start()
        }
    }

    open fun alwaysPlay() {
        if (this !is Playable) {
            try {
                throw NoSuchMethodException("The effect object is unplayable")
            } catch (e: NoSuchMethodException) {
                e.printStackTrace()
            }
        }
        val playable = this as Playable

        fun start() {
            running = true
            task = submitAtLocation(ownedAnchor(), period) {
                if (running) {
                    playable.playNextPoint()
                }
            }
            showType = ShowType.ALWAYS_PLAY
        }

        if (running) {
            turnOffTask()
            // 此处的延迟 2tick 是为了防止turnOffTask还没把特效给关闭时的缓冲
            submit(delay = 2) {
                start()
            }
        } else {
            start()
        }
    }

    open fun alwaysPlayAsync() {
        if (this !is Playable) {
            try {
                throw NoSuchMethodException("The effect object is unplayable")
            } catch (e: NoSuchMethodException) {
                e.printStackTrace()
            }
        }
        val playable = this as Playable

        fun start() {
            running = true
            task = submit(period = period, async = true) {
                if (running) {
                    playable.playNextPoint()
                }
            }
            showType = ShowType.ALWAYS_PLAY_ASYNC
        }

        if (running) {
            turnOffTask()
            // 此处的延迟 2tick 是为了防止turnOffTask还没把特效给关闭时的缓冲
            submit(delay = 2) {
                start()
            }
        } else {
            start()
        }
    }

    open fun turnOffTask() {
        if (task != null) {
            running = false
            task!!.cancel()
            task = null
            showType = ShowType.NONE
        }
    }

    /**
     * 通过给定一个坐标就可以使用已经指定的参数来播放粒子
     * @param location 坐标
     */
    fun spawnParticle(location: Location) {
        var showLocation = location
        if (hasMatrix()) {
            val vector = location.clone().subtract(origin).toVector()
            val changed = matrix!!.applyVector(vector)
            showLocation = origin.clone().add(changed)
        }

        // 在这里可以设置一个XYZ的变化量
        showLocation.add(incrementX, incrementY, incrementZ)

        spawner.spawn(showLocation)
    }
}