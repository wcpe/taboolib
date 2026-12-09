package taboolib.platform.folia;

import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.RegionScheduler;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import taboolib.platform.FoliaAdapter;

/**
 * Folia 直调实现。
 *
 * 本类在 folia 源码集中编译，compileClasspath 仅含 folia-api（不含 ink.ptms.core），
 * 因此 org.bukkit.Bukkit / org.bukkit.entity.Entity 解析到真实完整版，全部方法都是
 * 编译期类型安全的直接调用，无任何反射。运行时（真实 Folia 环境）由主源集按
 * {@link FoliaAdapter} 实例化使用。
 *
 * 本类只在 Folia 环境被加载与实例化；在非 Folia 环境，Bukkit 上不存在这些 Folia 方法，
 * 加载/实例化会失败，调用方须先判 taboolib.platform.Folia#isFolia。
 */
public class FoliaAdapterImpl implements FoliaAdapter {

    @Override
    public AsyncScheduler asyncScheduler() {
        return Bukkit.getAsyncScheduler();
    }

    @Override
    public RegionScheduler regionScheduler() {
        return Bukkit.getRegionScheduler();
    }

    @Override
    public GlobalRegionScheduler globalRegionScheduler() {
        return Bukkit.getGlobalRegionScheduler();
    }

    @Override
    public EntityScheduler entityScheduler(Entity entity) {
        return entity.getScheduler();
    }

    @Override
    public boolean isOwnedByCurrentRegion(Location location) {
        return Bukkit.isOwnedByCurrentRegion(location);
    }

    @Override
    public boolean isOwnedByCurrentRegion(Entity entity) {
        return Bukkit.isOwnedByCurrentRegion(entity);
    }

    @Override
    public boolean isGlobalTickThread() {
        return Bukkit.isGlobalTickThread();
    }
}
