package taboolib.module.metrics;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import taboolib.common.TabooLibContext;
import taboolib.module.metrics.charts.SimplePie;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RunnableScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

@Isolated
class MetricsLifecycleTest {

    private final TabooLibContext bootstrap = TabooLibContext.framework();
    private final TabooLibContext a = TabooLibContext.of("统计甲");
    private final TabooLibContext b = TabooLibContext.of("统计乙");

    @AfterEach
    void cleanup() throws Exception {
        a.releaseResources();
        b.releaseResources();
    }

    private static ScheduledThreadPoolExecutor scheduler() throws ReflectiveOperationException {
        Field field = MetricsTasks.class.getDeclaredField("scheduler");
        field.setAccessible(true);
        return (ScheduledThreadPoolExecutor) field.get(null);
    }

    private static Set<?> charts(MetricsBase base) throws ReflectiveOperationException {
        Field field = MetricsBase.class.getDeclaredField("customCharts");
        field.setAccessible(true);
        return (Set<?>) field.get(base);
    }

    private static MetricsBase create(TabooLibContext owner, boolean enabled, boolean valid, Consumer<Runnable> submit) {
        return create(owner, enabled, () -> valid, submit);
    }

    private static MetricsBase create(TabooLibContext owner, boolean enabled, Supplier<Boolean> valid, Consumer<Runnable> submit) {
        TabooLibContext previous = TabooLibContext.bind(owner);
        try {
            // 只向内存队列投递。测试中若意外进入采集路径，在组包前就终止。
            return new MetricsBase("bukkit", "测试", 1, enabled, json -> fail("不应采集数据"),
                    json -> {}, submit, valid, (msg, ex) -> {}, msg -> {}, false, false, false);
        } finally {
            TabooLibContext.unbind(previous);
        }
    }

    // 手动推进一次性任务，不修改实际调度延时，也不等待计时器。
    private static boolean tick(ScheduledThreadPoolExecutor pool) throws Exception {
        for (Runnable job : pool.getQueue()) {
            RunnableScheduledFuture<?> future = (RunnableScheduledFuture<?>) job;
            if (!future.isPeriodic() && pool.remove(job)) {
                future.run();
                if (future.isCancelled()) return false;
                future.get(5, TimeUnit.SECONDS);
                return true;
            }
        }
        return fail("缺少首次调度任务");
    }

    @Test
    void 停用只释放自己的计时和图表且已投递回调失效() throws Exception {
        List<Runnable> queue = new ArrayList<>();
        MetricsBase first = create(a, true, true, job -> {
            assertSame(a, TabooLibContext.current());
            queue.add(job);
        });
        first.addCustomChart(new SimplePie("test", () -> "value"));
        assertEquals(1, charts(first).size());
        ScheduledThreadPoolExecutor pool = scheduler();
        assertEquals(2, pool.getQueue().size());
        assertTrue(tick(pool));
        assertSame(bootstrap, TabooLibContext.current());
        assertEquals(1, queue.size());

        MetricsBase second = create(b, true, true, job -> {
            assertSame(b, TabooLibContext.current());
            queue.add(job);
        });
        assertEquals(3, pool.getQueue().size());
        a.releaseResources();
        assertTrue(charts(first).isEmpty());
        assertEquals(2, pool.getQueue().size());
        first.close();
        first.addCustomChart(new SimplePie("late", () -> "late"));
        assertTrue(charts(first).isEmpty());
        assertEquals(2, pool.getQueue().size());
        queue.get(0).run();
        assertFalse(pool.isShutdown());
        assertTrue(tick(pool));
        assertEquals(2, queue.size());
        second.close();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        assertTrue(pool.getQueue().isEmpty());
        assertNull(scheduler());
    }

    @Test
    void 同一插件多个实例单独关闭且最后退出后可以重新接入() throws Exception {
        MetricsBase first = create(a, true, true, job -> {});
        MetricsBase second = create(a, true, true, job -> {});
        ScheduledThreadPoolExecutor pool = scheduler();
        assertEquals(4, pool.getQueue().size());
        first.close();
        first.close();
        assertEquals(2, pool.getQueue().size());
        a.releaseResources();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        second.close();
        AtomicInteger posted = new AtomicInteger();
        create(b, true, true, job -> posted.incrementAndGet());
        assertNotSame(pool, scheduler());
        assertTrue(tick(scheduler()));
        assertEquals(1, posted.get());
    }

    @Test
    void 无效服务不关闭其他实例的线程池() throws Exception {
        AtomicInteger posted = new AtomicInteger();
        create(a, true, false, job -> fail("无效实例不能投递"));
        ScheduledThreadPoolExecutor pool = scheduler();
        MetricsBase other = create(b, true, true, job -> posted.incrementAndGet());
        // 首次延迟含随机量，两个任务的执行顺序不固定。
        boolean one = tick(pool);
        boolean two = tick(pool);
        assertNotEquals(one, two, "只有失效实例应取消自身任务");
        assertEquals(1, posted.get());
        assertFalse(pool.isShutdown());
        assertEquals(1, pool.getQueue().size());
        other.close();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
    }

    @Test
    void 检查有效性期间停用不能再向平台投递() throws Exception {
        AtomicInteger posted = new AtomicInteger();
        create(a, true, () -> {
            try {
                a.releaseResources();
            } catch (Exception ex) {
                throw new AssertionError(ex);
            }
            return true;
        }, job -> posted.incrementAndGet());
        ScheduledThreadPoolExecutor pool = scheduler();
        assertFalse(tick(pool));
        assertEquals(0, posted.get());
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        assertNull(scheduler());
    }

    @Test
    void 未启用不创建调度器() throws Exception {
        MetricsBase disabled = create(a, false, true, job -> fail("关闭时不能投递"));
        disabled.close();
        assertNull(scheduler());
    }

    @Test
    void 关闭时移除尚未开始的异步发送() throws Exception {
        TabooLibContext previous = TabooLibContext.bind(a);
        MetricsTasks tasks;
        try {
            tasks = new MetricsTasks(() -> {});
        } finally {
            TabooLibContext.unbind(previous);
        }
        tasks.start(() -> {}, 60000, 60000, 60000);
        ScheduledThreadPoolExecutor pool = scheduler();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        AtomicInteger sent = new AtomicInteger();
        try {
            pool.submit(() -> {
                entered.countDown();
                return resume.await(10, TimeUnit.SECONDS);
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            create(b, true, true, job -> {});
            tasks.execute(sent::incrementAndGet);
            assertEquals(5, pool.getQueue().size());
            a.releaseResources();
            assertEquals(2, pool.getQueue().size());
        } finally {
            resume.countDown();
        }
        pool.submit(() -> {}).get(5, TimeUnit.SECONDS);
        assertEquals(0, sent.get());
    }
}
