package taboolib.platform;

import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * vendored XSeries 的 Folia 调度垫片。
 *
 * 非 Folia 一律委托原生 Bukkit 调度器，保持旧语义；Folia 下使用公开调度 API
 * 按传入插件登记任务：粒子走异步调度（粒子发送本身不读写世界状态），实体相关任务走实体调度。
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
        // Folia 没有 Bukkit 调度器；直接使用传入插件登记异步任务，
        // 插件禁用与 cancelTasks 的生命周期语义才不会错误落到 TabooLib 宿主上。
        return new DelegatingTask(plugin, XSeriesFoliaScheduler.runAsync(plugin, runnable, delay, period), nextFoliaTaskId());
    }

    interface FoliaTaskHandle {

        boolean isCancelled();

        void cancel();
    }

    /**
     * 与 BukkitRunnable 形状相近的最小实现，保留 XSeries 代码的自取消写法。
     */
    public abstract static class XSeriesRunnable implements Runnable {

        private final Object lock = new Object();
        private BukkitTask bukkitTask;
        private FoliaTaskHandle foliaTask;
        private boolean scheduled;
        private volatile boolean cancelled;

        public boolean isCancelled() {
            BukkitTask bukkit;
            FoliaTaskHandle folia;
            synchronized (lock) {
                if (cancelled) {
                    return true;
                }
                bukkit = bukkitTask;
                folia = foliaTask;
            }
            // 外部按 BukkitTask/实体退役取消任务时不会回调本对象，必须跟随底层句柄状态。
            return bukkit != null && bukkit.isCancelled() || folia != null && folia.isCancelled();
        }

        public void cancel() {
            BukkitTask bukkit;
            FoliaTaskHandle folia;
            synchronized (lock) {
                if (cancelled) {
                    return;
                }
                cancelled = true;
                bukkit = bukkitTask;
                folia = foliaTask;
            }
            if (bukkit != null) {
                bukkit.cancel();
            }
            if (folia != null) {
                folia.cancel();
            }
        }

        public BukkitTask runTaskTimerAsynchronously(Plugin plugin, long delay, long period) {
            markScheduled();
            if (!Folia.isFolia) {
                BukkitTask handle = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::runSafely, delay, period);
                attachBukkitTask(handle);
                return new RunnableTaskHandle(plugin, this, handle.getTaskId());
            }
            attachFoliaTask(XSeriesFoliaScheduler.runAsync(plugin, this::runSafely, delay, period));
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
            attachFoliaTask(XSeriesFoliaScheduler.runEntity(plugin, entity, this::runSafely, this::markCancelled, delay, period));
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

        private void markCancelled() {
            synchronized (lock) {
                cancelled = true;
            }
        }

        private void attachFoliaTask(FoliaTaskHandle handle) {
            boolean cancelNow;
            synchronized (lock) {
                foliaTask = handle;
                cancelNow = cancelled;
            }
            if (cancelNow) {
                handle.cancel();
            }
        }
    }

    private static class DelegatingTask implements BukkitTask {

        private final Plugin plugin;
        private final FoliaTaskHandle task;
        private final int taskId;
        private volatile boolean cancelled;

        private DelegatingTask(Plugin plugin, FoliaTaskHandle task, int taskId) {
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
            return cancelled || task.isCancelled();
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
