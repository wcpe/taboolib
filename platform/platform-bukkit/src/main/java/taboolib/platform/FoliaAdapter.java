package taboolib.platform;

import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.RegionScheduler;
import org.bukkit.entity.Entity;
import org.bukkit.Location;

/**
 * Folia 直调适配接口。
 *
 * 由 `folia` 源码集（编译 classpath 仅 folia-api、不含 ink.ptms.core）提供实现
 * {@code taboolib.platform.folia.FoliaAdapterImpl}，其中全部是对公开 API 的编译期
 * 类型安全直接调用。主源集因 org.bukkit.Bukkit 被 ptms core 旧版遮蔽而无法直调，
 * 故通过本接口在运行时（真实 Folia 环境）获取直调实现，热路径不再经过反射。
 *
 * 方法签名可以使用 io.papermc.paper.threadedregions 下的类型：这些类型不被
 * ptms core 遮蔽，主源集编译期可见。只有 Bukkit/Entity 上的 Folia 方法不可见，
 * 它们被收敛到实现类内部。
 */
public interface FoliaAdapter {

    AsyncScheduler asyncScheduler();

    RegionScheduler regionScheduler();

    GlobalRegionScheduler globalRegionScheduler();

    EntityScheduler entityScheduler(Entity entity);

    /** 对应 Bukkit.isOwnedByCurrentRegion(Location)。 */
    boolean isOwnedByCurrentRegion(Location location);

    /** 对应 Bukkit.isOwnedByCurrentRegion(Entity)。 */
    boolean isOwnedByCurrentRegion(Entity entity);

    /** 对应 Bukkit.isGlobalTickThread()。 */
    boolean isGlobalTickThread();
}
