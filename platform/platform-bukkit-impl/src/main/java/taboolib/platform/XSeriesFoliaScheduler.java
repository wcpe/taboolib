package taboolib.platform;

import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.TimeUnit;

/**
 * XSeries 垫片的 Folia 直调部分。
 *
 * 本类只在确认 Folia 后加载，避免旧 Bukkit/Spigot 因缺少 threadedregions 类型而受影响。
 */
final class XSeriesFoliaScheduler {

    private XSeriesFoliaScheduler() {
    }

    static XSeriesScheduler.FoliaTaskHandle runAsync(Plugin plugin, Runnable runnable, long delay, long period) {
        ScheduledTask task;
        if (period < 0) {
            // Bukkit 将负周期视为单次任务；周期 0 是错误值并会按每 tick 重复执行。
            if (delay <= 0) {
                task = asyncScheduler().runNow(plugin, scheduledTask -> runnable.run());
            } else {
                task = asyncScheduler().runDelayed(plugin, scheduledTask -> runnable.run(), ticksToMillis(delay), TimeUnit.MILLISECONDS);
            }
        } else {
            task = asyncScheduler().runAtFixedRate(
                    plugin,
                    scheduledTask -> runnable.run(),
                    ticksToMillis(Math.max(delay, 1)),
                    ticksToMillis(Math.max(period, 1)),
                    TimeUnit.MILLISECONDS
            );
        }
        return new ScheduledFoliaTask(task);
    }

    static XSeriesScheduler.FoliaTaskHandle runEntity(Plugin plugin, Entity entity, Runnable runnable, Runnable retiredCallback, long delay, long period) {
        ScheduledTask task;
        if (period < 0) {
            if (delay <= 0) {
                task = FoliaExecutor.getEntityScheduler(entity).run(plugin, scheduledTask -> runnable.run(), retiredCallback);
            } else {
                task = FoliaExecutor.getEntityScheduler(entity).runDelayed(plugin, scheduledTask -> runnable.run(), retiredCallback, delay);
            }
        } else {
            task = FoliaExecutor.getEntityScheduler(entity).runAtFixedRate(
                    plugin,
                    scheduledTask -> runnable.run(),
                    retiredCallback,
                    Math.max(delay, 1),
                    Math.max(period, 1)
            );
        }
        if (task == null) {
            retiredCallback.run();
            return CancelledFoliaTask.INSTANCE;
        }
        return new ScheduledFoliaTask(task);
    }

    private static AsyncScheduler asyncScheduler() {
        AsyncScheduler scheduler = FoliaExecutor.ASYNC_SCHEDULER;
        if (scheduler == null) {
            throw new IllegalStateException("Folia 异步调度器未初始化", FoliaExecutor.adapterError());
        }
        return scheduler;
    }

    private static long ticksToMillis(long ticks) {
        return Math.multiplyExact(ticks, 50L);
    }

    private static final class ScheduledFoliaTask implements XSeriesScheduler.FoliaTaskHandle {

        private final ScheduledTask task;

        private ScheduledFoliaTask(ScheduledTask task) {
            this.task = task;
        }

        @Override
        public boolean isCancelled() {
            return task.isCancelled();
        }

        @Override
        public void cancel() {
            task.cancel();
        }
    }

    private enum CancelledFoliaTask implements XSeriesScheduler.FoliaTaskHandle {
        INSTANCE;

        @Override
        public boolean isCancelled() {
            return true;
        }

        @Override
        public void cancel() {
        }
    }
}
