package taboolib.common;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import taboolib.common.classloader.IsolatedClassLoader;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeCacheLockTest {

    @Test
    void 中断其他加载器的等待者时外部进程仍需等待原持有者释放锁(@TempDir Path work) throws Exception {
        File target = new File(PrimitiveSettings.CACHE_ROOT, "interrupted.jar");
        Path lock = PrimitiveSettings.CACHE_ROOT.toPath().resolve("locks").resolve(PrimitiveIO.getHash(target.getName()) + ".lock");
        URL[] urls = {location(RuntimeCache.class), location(Waiter.class)};
        try (IsolatedClassLoader loader = new IsolatedClassLoader(urls, getClass().getClassLoader())) {
            assertNotSame(RuntimeCache.class, loader.loadClass(RuntimeCache.class.getName()));
            AtomicReference<IOException> interruption = new AtomicReference<>();
            Thread waiter = (Thread) loader.loadClass(Waiter.class.getName())
                    .getConstructor(File.class, AtomicReference.class).newInstance(target, interruption);
            try {
                RuntimeCache.withLock(target, () -> {
                    waiter.start();
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    while (waiter.getState() != Thread.State.BLOCKED && waiter.getState() != Thread.State.TIMED_WAITING) {
                        assertTrue(waiter.isAlive() && System.nanoTime() < deadline, "第二个加载器没有等待同一把锁");
                        Thread.sleep(1);
                    }
                    waiter.interrupt();
                    // 轮询式等待会在中断后关闭通道，等待监视器的线程则在持有者退出后才能结束。
                    if (waiter.getState() != Thread.State.BLOCKED) {
                        waiter.join(5000);
                        assertFalse(waiter.isAlive());
                    }
                    assertFalse(canLock(work, lock), "等待者退出不应释放原持有者的进程锁");
                    return null;
                });
            } finally {
                waiter.join(5000);
            }
            assertFalse(waiter.isAlive());
            assertInstanceOf(InterruptedIOException.class, interruption.get());
            assertTrue(canLock(work, lock), "原持有者退出后应释放锁");
        }
    }

    private static URL location(Class<?> type) {
        return type.getProtectionDomain().getCodeSource().getLocation();
    }

    public static class Waiter extends Thread {
        private final File target;
        private final AtomicReference<IOException> interruption;

        public Waiter(File target, AtomicReference<IOException> interruption) {
            this.target = target;
            this.interruption = interruption;
        }

        @Override
        public void run() {
            try {
                RuntimeCache.withLock(target, () -> null);
            } catch (IOException ex) {
                interruption.set(ex);
            }
        }
    }

    private static boolean canLock(Path work, Path lock) throws Exception {
        Process child = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/java").getPath(),
                "-Djava.io.tmpdir=" + work.toAbsolutePath(), "-cp", new File(location(Probe.class).toURI()).getPath(),
                Probe.class.getName(), lock.toString()).directory(work.toFile()).inheritIO().start();
        try {
            assertTrue(child.waitFor(15, TimeUnit.SECONDS));
            assertTrue(child.exitValue() == 0 || child.exitValue() == 2, "子进程无法检查文件锁");
            return child.exitValue() == 0;
        } finally {
            child.destroyForcibly();
        }
    }

    public static class Probe {
        public static void main(String[] args) throws IOException {
            try (FileChannel channel = FileChannel.open(Paths.get(args[0]), StandardOpenOption.WRITE);
                 FileLock lock = channel.tryLock()) {
                if (lock == null) System.exit(2);
            }
        }
    }
}
