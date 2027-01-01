package taboolib.module.metrics;

import taboolib.common.TabooLibContext;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 每个统计实例持有自己的任务，只有计时和发送线程由同一份模块共享。 */
final class MetricsTasks implements AutoCloseable {

    private static ScheduledThreadPoolExecutor scheduler;
    private static int active;

    private final TabooLibContext owner;
    private final Group group;
    private final Runnable onClose;
    private ScheduledFuture<?> first;
    private ScheduledFuture<?> periodic;
    private final Set<ScheduledFuture<?>> sends = new HashSet<>();
    private volatile boolean closed;

    MetricsTasks(Runnable onClose) {
        this.owner = TabooLibContext.current();
        this.group = owner.resource(Group.class, Group::new);
        this.onClose = onClose;
    }

    void start(Runnable task, long initialDelay, long secondDelay, long period) {
        synchronized (MetricsTasks.class) {
            if (group.closed || closed) {
                throw new IllegalStateException("统计任务所属的插件已关闭");
            }
            if (first != null) {
                return;
            }
            if (scheduler == null) {
                scheduler = new ScheduledThreadPoolExecutor(1, action -> {
                    Thread thread = new Thread(action, "bStats-Metrics");
                    thread.setDaemon(true);
                    // 共享工作线程不能继承首个消费者的类加载器。
                    thread.setContextClassLoader(MetricsTasks.class.getClassLoader());
                    return thread;
                });
                scheduler.setRemoveOnCancelPolicy(true);
                scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
            }
            group.tasks.add(this);
            active++;
            Runnable tick = () -> runIfOpen(task);
            try {
                first = scheduler.schedule(tick, initialDelay, TimeUnit.MILLISECONDS);
                periodic = scheduler.scheduleAtFixedRate(tick, initialDelay + secondDelay, period, TimeUnit.MILLISECONDS);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }
    }

    boolean isClosed() {
        return closed;
    }

    /** 定时任务、平台回调及异步发送分别检查，避免关闭后继续执行排队中的工作。 */
    void runIfOpen(Runnable task) {
        if (closed) {
            return;
        }
        TabooLibContext previous = TabooLibContext.bind(owner);
        try {
            task.run();
        } finally {
            TabooLibContext.unbind(previous);
        }
    }

    void execute(Runnable task) {
        synchronized (MetricsTasks.class) {
            if (!closed) {
                sends.removeIf(ScheduledFuture::isDone);
                sends.add(scheduler.schedule(() -> runIfOpen(task), 0, TimeUnit.MILLISECONDS));
            }
        }
    }

    @Override
    public void close() {
        synchronized (MetricsTasks.class) {
            if (closed) {
                return;
            }
            closed = true;
            if (first != null) first.cancel(false);
            if (periodic != null) periodic.cancel(false);
            for (ScheduledFuture<?> send : sends) send.cancel(false);
            sends.clear();
            if (group.tasks.remove(this) && --active == 0) {
                scheduler.shutdown();
                scheduler = null;
            }
        }
        onClose.run();
    }

    /** 上下文按类型持有资源，同一插件可有多个独立的统计实例。 */
    private static final class Group implements AutoCloseable {
        final Set<MetricsTasks> tasks = new HashSet<>();
        boolean closed;

        @Override
        public void close() {
            MetricsTasks[] pending;
            synchronized (MetricsTasks.class) {
                closed = true;
                pending = tasks.toArray(new MetricsTasks[0]);
            }
            for (MetricsTasks task : pending) task.close();
        }
    }
}
