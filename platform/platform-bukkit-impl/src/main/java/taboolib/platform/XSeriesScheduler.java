package taboolib.platform;

import kotlin.Unit;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import taboolib.common.platform.function.ExecutorKt;
import taboolib.common.platform.function.OwnedExecutionKt;
import taboolib.common.platform.service.PlatformExecutor;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * vendored XSeries 的 Folia 调度垫片。
 *
 * 非 Folia 一律委托原生 Bukkit 调度器，保持旧语义；Folia 下异步粒子任务使用
 * TabooLib 异步调度（粒子发送本身不读写世界状态），实体相关任务使用实体归属调度。
 */
public final class XSeriesScheduler {

    private static final AtomicInteger FOLIA_TASK_IDS = new AtomicInteger(-1);

    private XSeriesScheduler() {
    }

    private static int nextFoliaTaskId() {
        return FOLIA_TASK_IDS.getAndDecrement();
    }

    /** 替换 XSeries 中裸用的 runTaskTimerAsynchronously。 */
    public static BukkitTask runTaskTimerAsynchronously(Plugin plugin, Runnable runnable, long delay, long period) {
        if (!Folia.isFolia) {
            return Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, runnable, delay, period);
        }
        PlatformExecutor.PlatformTask task = ExecutorKt.submit(false, true, delay, period, platformTask -> {
            runnable.run();
            return Unit.INSTANCE;
        });
        return new DelegatingTask(plugin, task, nextFoliaTaskId());
    }

    /**
     * 与 BukkitRunnable 形状相近的最小实现，保留 XSeries 代码的自取消写法。
     */
    public abstract static class XSeriesRunnable implements Runnable {

        private final Object lock = new Object();
        private BukkitTask bukkitTask;
        private PlatformExecutor.PlatformTask platformTask;
        private boolean scheduled;
        private volatile boolean cancelled;

        public boolean isCancelled() {
            synchronized (lock) {
                return cancelled;
            }
        }

        public void cancel() {
            BukkitTask bukkit;
            PlatformExecutor.PlatformTask platform;
            synchronized (lock) {
                if (cancelled) {
                    return;
                }
                cancelled = true;
                bukkit = bukkitTask;
                platform = platformTask;
            }
            if (bukkit != null) {
                bukkit.cancel();
            }
            if (platform != null) {
                platform.cancel();
            }
        }

        public BukkitTask runTaskTimerAsynchronously(Plugin plugin, long delay, long period) {
            markScheduled();
            if (!Folia.isFolia) {
                BukkitTask handle = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::runSafely, delay, period);
                attachBukkitTask(handle);
                return new RunnableTaskHandle(plugin, this, handle.getTaskId());
            }
            PlatformExecutor.PlatformTask handle = ExecutorKt.submit(false, true, delay, period, task -> {
                runSafely();
                return Unit.INSTANCE;
            });
            attachPlatformTask(handle);
            return new RunnableTaskHandle(plugin, this, nextFoliaTaskId());
        }

        /**
         * 非 Folia 保持原异步语义；Folia 改到实体归属线程，允许读取实体位置。
         */
        public BukkitTask runTaskTimerOwnedBy(Plugin plugin, Entity entity, long delay, long period) {
            if (!Folia.isFolia) {
                return runTaskTimerAsynchronously(plugin, delay, period);
            }
            markScheduled();
            PlatformExecutor.PlatformTask handle = OwnedExecutionKt.submitEntityOwned(entity, delay, period, null, task -> {
                runSafely();
                return Unit.INSTANCE;
            });
            attachPlatformTask(handle);
            return new RunnableTaskHandle(plugin, this, nextFoliaTaskId());
        }

        private void runSafely() {
            if (!isCancelled()) {
                run();
            }
        }

        private void markScheduled() {
            synchronized (lock) {
                if (scheduled) {
                    throw new IllegalStateException("任务已经调度");
                }
                scheduled = true;
            }
        }

        private void attachBukkitTask(BukkitTask handle) {
            boolean cancelNow;
            synchronized (lock) {
                bukkitTask = handle;
                cancelNow = cancelled;
            }
            if (cancelNow) {
                handle.cancel();
            }
        }

        private void attachPlatformTask(PlatformExecutor.PlatformTask handle) {
            boolean cancelNow;
            synchronized (lock) {
                platformTask = handle;
                cancelNow = cancelled;
            }
            if (cancelNow) {
                handle.cancel();
            }
        }
    }

    private static class DelegatingTask implements BukkitTask {

        private final Plugin plugin;
        private final PlatformExecutor.PlatformTask task;
        private final int taskId;
        private volatile boolean cancelled;

        private DelegatingTask(Plugin plugin, PlatformExecutor.PlatformTask task, int taskId) {
            this.plugin = plugin;
            this.task = task;
            this.taskId = taskId;
        }

        @Override
        public int getTaskId() {
            return taskId;
        }

        @Override
        public Plugin getOwner() {
            return plugin;
        }

        @Override
        public boolean isSync() {
            return false;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public void cancel() {
            cancelled = true;
            task.cancel();
        }
    }

    private static class RunnableTaskHandle implements BukkitTask {

        private final Plugin plugin;
        private final XSeriesRunnable runnable;
        private final int taskId;

        private RunnableTaskHandle(Plugin plugin, XSeriesRunnable runnable, int taskId) {
            this.plugin = plugin;
            this.runnable = runnable;
            this.taskId = taskId;
        }

        @Override
        public int getTaskId() {
            return taskId;
        }

        @Override
        public Plugin getOwner() {
            return plugin;
        }

        @Override
        public boolean isSync() {
            return false;
        }

        @Override
        public boolean isCancelled() {
            return runnable.isCancelled();
        }

        @Override
        public void cancel() {
            runnable.cancel();
        }
    }
}
