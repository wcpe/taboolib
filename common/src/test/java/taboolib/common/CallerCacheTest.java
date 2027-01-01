package taboolib.common;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

@Isolated
class CallerCacheTest {

    // 代理类由消费者自己的加载器定义，处理器属于框架包，推断时跳过处理器栈帧。
    @SuppressWarnings("unchecked")
    private static Supplier<TabooLibContext> caller(TabooLibContext owner) {
        ClassLoader loader = new ClassLoader(CallerCacheTest.class.getClassLoader()) {};
        owner.setPluginClassLoader(loader);
        return (Supplier<TabooLibContext>) Proxy.newProxyInstance(loader, new Class<?>[]{Supplier.class},
                (proxy, method, args) -> TabooLibContext.current());
    }

    private static Map<?, ?> cache() throws ReflectiveOperationException {
        Field field = TabooLibContext.class.getDeclaredField("CALLER_CACHE");
        field.setAccessible(true);
        return (Map<?, ?>) field.get(null);
    }

    @Test
    void 释放期间命中和未命中的回调都不能取得失效上下文() throws Exception {
        TabooLibContext bootstrap = TabooLibContext.framework();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            for (boolean warm : new boolean[]{false, true}) {
                TabooLibContext owner = TabooLibContext.of("释放期间回调");
                Supplier<TabooLibContext> call = caller(owner);
                if (warm) {
                    assertSame(owner, pool.submit(call::get).get(5, TimeUnit.SECONDS));
                    assertSame(owner, cache().get(call.getClass()));
                }
                owner.resource(AutoCloseable.class, () -> () -> {
                    // 此时已开始释放，但注册表尚未摘除。
                    assertSame(bootstrap, pool.submit(call::get).get(5, TimeUnit.SECONDS));
                });
                owner.releaseResources();
                assertFalse(cache().containsKey(call.getClass()));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 先选中再释放后回填也不能留下旧引用() throws Exception {
        TabooLibContext bootstrap = TabooLibContext.framework();
        TabooLibContext owner = TabooLibContext.of("延迟写入");
        Object instance = new Object();
        owner.setOwner(instance);
        Supplier<TabooLibContext> call = caller(owner);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch selected = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        try {
            Class<?> frame = call.getClass();
            CompletableFuture<TabooLibContext> pending = CompletableFuture.supplyAsync(() -> {
                TabooLibContext candidate = TabooLibContext.findByOwner(instance);
                assertSame(owner, candidate);
                assertSame(frame.getClassLoader(), candidate.getPluginClassLoader());
                selected.countDown();
                try {
                    assertTrue(resume.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(ex);
                }
                return candidate.cacheCaller(frame);
            }, pool);
            assertTrue(selected.await(10, TimeUnit.SECONDS));
            owner.releaseResources();
            assertNull(TabooLibContext.findByOwner(instance));
            resume.countDown();
            assertNull(pending.get(10, TimeUnit.SECONDS));
            assertFalse(cache().containsKey(frame));
            assertSame(bootstrap, pool.submit(call::get).get(5, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, () -> owner.resource(AutoCloseable.class, () -> () -> {}));
        } finally {
            resume.countDown();
            pool.shutdownNow();
            owner.releaseResources();
        }
    }

    @Test
    void 资源工厂等待异步回调时首次推断不争用资源锁() throws Exception {
        TabooLibContext.framework();
        TabooLibContext owner = TabooLibContext.of("异步初始化");
        Supplier<TabooLibContext> call = caller(owner);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            owner.resource(AutoCloseable.class, () -> {
                try {
                    assertSame(owner, pool.submit(call::get).get(5, TimeUnit.SECONDS));
                } catch (Exception ex) {
                    throw new AssertionError("异步推断无法完成", ex);
                }
                return () -> {};
            });
        } finally {
            pool.shutdownNow();
            owner.releaseResources();
        }
    }

    @Test
    void 异步回调跨越同名重载时不串用实例() throws Exception {
        TabooLibContext bootstrap = TabooLibContext.framework();
        TabooLibContext old = TabooLibContext.of("重载消费者");
        TabooLibContext peer = TabooLibContext.of("相邻消费者");
        Supplier<TabooLibContext> oldCall = caller(old);
        Supplier<TabooLibContext> peerCall = caller(peer);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        CompletableFuture<Void> gate = new CompletableFuture<>();
        try {
            assertSame(old, pool.submit(oldCall::get).get(5, TimeUnit.SECONDS));
            assertSame(peer, pool.submit(peerCall::get).get(5, TimeUnit.SECONDS));
            CompletableFuture<TabooLibContext> delayed = gate.thenApplyAsync(ignored -> oldCall.get(), pool);
            old.releaseResources();
            TabooLibContext fresh = TabooLibContext.of(old.getName());
            try {
                assertNotSame(old, fresh);
                Supplier<TabooLibContext> newCall = caller(fresh);
                gate.complete(null);
                assertSame(bootstrap, delayed.get(5, TimeUnit.SECONDS));
                assertSame(fresh, pool.submit(newCall::get).get(5, TimeUnit.SECONDS));
                assertSame(peer, pool.submit(peerCall::get).get(5, TimeUnit.SECONDS));
                assertFalse(cache().containsKey(oldCall.getClass()));
            } finally {
                fresh.releaseResources();
            }
        } finally {
            pool.shutdownNow();
            old.releaseResources();
            peer.releaseResources();
        }
    }
}
