package taboolib.platform;

import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.RegionScheduler;
import org.bukkit.entity.Entity;

/**
 * TabooLib
 * taboolib.platform.FoliaExecutor
 *
 * @author 坏黑
 * @since 2024/3/9 02:24
 * <p>
 * 调度器实例在类初始化时一次性获取。实际的调度方法调用由 {@link FoliaAdapter} 的
 * 实现（folia 源码集的 {@code taboolib.platform.folia.FoliaAdapterImpl}）承载——
 * 该实现独立于主源集编译，compileClasspath 不含 ink.ptms.core，全部是编译期类型安全
 * 的直接调用。因此本类的热路径不再经过反射。
 * <p>
 * 适配器实现按名加载一次（这一步跨编译单元，反射不可避免，但只在初始化时发生一次）。
 * 在非 Folia 服务端上本类不应被初始化（调用方须先判 {@link Folia#isFolia}）；
 * 若被意外初始化，静态块捕获 Throwable 后字段保持为 null。
 */
public class FoliaExecutor {

    public static AsyncScheduler ASYNC_SCHEDULER;

    public static RegionScheduler REGION_SCHEDULER;

    public static GlobalRegionScheduler GLOBAL_REGION_SCHEDULER;

    private static FoliaAdapter ADAPTER;

    private static Throwable ADAPTER_ERROR;

    static {
        try {
            FoliaAdapter adapter = loadAdapter();
            AsyncScheduler asyncScheduler = adapter.asyncScheduler();
            RegionScheduler regionScheduler = adapter.regionScheduler();
            GlobalRegionScheduler globalRegionScheduler = adapter.globalRegionScheduler();
            ASYNC_SCHEDULER = asyncScheduler;
            REGION_SCHEDULER = regionScheduler;
            GLOBAL_REGION_SCHEDULER = globalRegionScheduler;
            // 全部调度器获取成功后才发布适配器，避免半初始化状态被误判为可用。
            ADAPTER = adapter;
        } catch (Throwable ex) {
            ADAPTER_ERROR = ex;
        }
    }

    /**
     * 按名加载 folia 源码集的直调实现。
     *
     * 用当前类的类加载器加载，确保命中与平台模块一致的隔离类加载器——其加载顺序是
     * 先自身 jar 后父加载器，因此能拿到随 jar 分发的 FoliaAdapterImpl 而非父加载器里
     * 可能存在的同名类。
     */
    private static FoliaAdapter loadAdapter() throws Exception {
        Class<?> implClass = Class.forName("taboolib.platform.folia.FoliaAdapterImpl", true, FoliaExecutor.class.getClassLoader());
        return (FoliaAdapter) implClass.getConstructor().newInstance();
    }

    /**
     * 获取实体调度器。底层是适配器实现里的编译期类型安全直接调用，
     * 开销等同一次普通接口方法调用。
     *
     * 适配器未就绪（非 Folia 环境误用，或初始化失败）时抛出带明确信息的异常，
     * 而非裸 NullPointerException，便于定位真正的误用点。
     */
    public static EntityScheduler getEntityScheduler(final Entity entity) {
        final FoliaAdapter adapter = ADAPTER;
        if (adapter == null) {
            throw new IllegalStateException("Folia 适配器未就绪：当前不是 Folia 环境，或适配器初始化失败（不应在非 Folia 服务端调用）", ADAPTER_ERROR);
        }
        return adapter.entityScheduler(entity);
    }

    /** 适配器访问入口，供 util 扩展做区域归属判断。 */
    public static FoliaAdapter adapter() {
        return ADAPTER;
    }

    /** 适配器初始化失败原因；未失败时为 null。 */
    public static Throwable adapterError() {
        return ADAPTER_ERROR;
    }
}
