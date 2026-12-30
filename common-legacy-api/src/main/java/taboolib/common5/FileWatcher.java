package taboolib.common5;

import org.apache.commons.lang3.concurrent.BasicThreadFactory;
import taboolib.common.LifeCycle;
import taboolib.common.PrimitiveIO;
import taboolib.common.TabooLib;
import taboolib.common.TabooLibContext;
import taboolib.common.platform.Ghost;

import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 文件改动监听工具
 *
 * @author lzzelAliz
 */
@Ghost
public class FileWatcher {

    /**
     * 文件监听器单例
     */
    public final static FileWatcher INSTANCE = createSharedWatcher();

    /** 首次启用监听的消费者可以先卸载，监听线程必须跟随框架入口。 */
    private static FileWatcher createSharedWatcher() {
        TabooLibContext previous = TabooLibContext.bind(TabooLibContext.framework());
        try {
            return new FileWatcher(500);
        } finally {
            TabooLibContext.unbind(previous);
        }
    }

    /**
     * 定时执行服务，用于定期检查文件变动
     */
    private final ScheduledExecutorService executorService = Executors.newScheduledThreadPool(
            1,
            new BasicThreadFactory.Builder()
                    .namingPattern("TConfigWatcherService-%d")
                    .uncaughtExceptionHandler((t, e) -> e.printStackTrace())
                    .build()
    );

    /**
     * 当前已注册的文件监听器列表
     */
    private final Map<TabooLibContext, Map<File, FileListener>> listeners = new ConcurrentHashMap<>();

    private static final class WatchScope implements AutoCloseable {
        final TabooLibContext context;
        final Set<FileWatcher> watchers = ConcurrentHashMap.newKeySet();

        WatchScope(TabooLibContext context) {
            this.context = context;
        }

        @Override
        public void close() {
            watchers.forEach(watcher -> watcher.clear(context));
        }
    }

    /**
     * 共享的 WatchService 实例
     */
    private final WatchService watchService;

    public FileWatcher(int interval) {
        WatchService ws;
        try {
            ws = FileSystems.getDefault().newWatchService();
        } catch (IOException e) {
            PrimitiveIO.warning(PrimitiveIO.t(
                "FileWatcher 初始化失败，文件自动重载功能不可用: " + e.getMessage(),
                "FileWatcher failed to initialize, auto-reload is unavailable: " + e.getMessage()
            ));
            ws = null;
        }
        this.watchService = ws;
        if (this.watchService != null) {
            this.executorService.scheduleAtFixedRate(() -> {
                WatchKey key;
                while ((key = watchService.poll()) != null) {
                    WatchKey finalKey = key;
                    key.pollEvents().forEach(event -> {
                        if (event.context() instanceof Path) {
                            Path changedPath = (Path) event.context();
                            // 通过 WatchKey 获取监听的目录，构建完整路径
                            Path watchedPath = (Path) finalKey.watchable();
                            Path fullChangedPath = watchedPath.resolve(changedPath);
                            listeners.forEach((context, files) -> {
                                TabooLibContext previous = TabooLibContext.bind(context);
                                try {
                                    files.forEach((file, listener) -> {
                                        try {
                                            listener.handleEvent(fullChangedPath);
                                        } catch (Throwable ex) {
                                            ex.printStackTrace();
                                        }
                                    });
                                } finally {
                                    TabooLibContext.unbind(previous);
                                }
                            });
                        }
                    });
                    key.reset();
                }
            }, 1000, interval, TimeUnit.MILLISECONDS);
            // 注册关闭回调
            TabooLibContext owner = TabooLibContext.current();
            TabooLib.registerLifeCycleTask(LifeCycle.DISABLE, 0, () -> {
                if (TabooLibContext.current() == owner) {
                    release();
                }
            });
        }
    }

    /**
     * 添加简单的文件监听器
     *
     * @param file     要监听的文件
     * @param runnable 文件变动时执行的操作
     */
    public void addSimpleListener(File file, Consumer<File> runnable) {
        addSimpleListener(file, runnable, false);
    }

    /**
     * 添加简单的文件监听器
     *
     * @param file           要监听的文件
     * @param runnable       文件变动时执行的操作
     * @param runImmediately 是否在添加监听器时立即执行一次
     */
    public void addSimpleListener(File file, Consumer<File> runnable, boolean runImmediately) {
        if (watchService == null) {
            return;
        }
        if (runImmediately) {
            runnable.accept(file);
        }
        try {
            TabooLibContext context = TabooLibContext.current();
            synchronized (context) {
                if (context.isSharedConsumer()) {
                    context.resource(WatchScope.class, () -> new WatchScope(context)).watchers.add(this);
                }
                synchronized (this) {
                    listeners.computeIfAbsent(context, ignored -> new ConcurrentHashMap<>())
                            .put(file, new FileListener(file, runnable, this));
                }
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * 移除文件的监听器
     *
     * @param file 要移除监听的文件
     */
    public synchronized void removeListener(File file) {
        Map<File, FileListener> files = listeners.get(TabooLibContext.current());
        FileListener listener = files == null ? null : files.remove(file);
        if (listener != null) {
            cancelIfUnused(listener);
        }
    }

    private synchronized void clear(TabooLibContext context) {
        Map<File, FileListener> removed = listeners.remove(context);
        if (removed != null) {
            removed.values().forEach(this::cancelIfUnused);
        }
    }

    /** 同一目录的多个配置文件复用同一个系统监听键。 */
    private void cancelIfUnused(FileListener removed) {
        for (Map<File, FileListener> files : listeners.values()) {
            for (FileListener listener : files.values()) {
                if (listener.watchKey == removed.watchKey) return;
            }
        }
        removed.cancel();
    }

    /**
     * 释放资源
     */
    public synchronized void release() {
        if (this == INSTANCE && TabooLibContext.current().isSharedConsumer()) {
            clear(TabooLibContext.current());
            return;
        }
        executorService.shutdown();
        listeners.values().forEach(files -> files.values().forEach(FileListener::cancel));
        listeners.clear();
        if (watchService != null) {
            try {
                watchService.close();
            } catch (IOException ex) {
                throw new IllegalStateException("关闭文件监听失败", ex);
            }
        }
    }

    /**
     * 监听器对象
     */
    static class FileListener {

        final File file;
        final Consumer<File> callback;
        final FileWatcher fileWatcher;
        final WatchKey watchKey;

        FileListener(File file, Consumer<File> callback, FileWatcher fileWatcher) throws IOException {
            this.file = file.getCanonicalFile();
            this.callback = callback;
            this.fileWatcher = fileWatcher;
            Path path;
            if (this.file.isDirectory()) {
                path = this.file.toPath();
            } else {
                path = this.file.getParentFile().toPath();
            }
            watchKey = path.register(
                    fileWatcher.watchService,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_DELETE,
                    StandardWatchEventKinds.ENTRY_MODIFY
            );
        }

        public void handleEvent(Path fullChangedPath) {
            // 监听目录
            if (file.isDirectory()) {
                if (fullChangedPath.startsWith(file.toPath())) {
                    callback.accept(fullChangedPath.toFile());
                }
            }
            // 监听文件
            else if (isSameFile(fullChangedPath, file.toPath())) {
                callback.accept(fullChangedPath.toFile());
            }
        }

        public boolean isSameFile(Path path1, Path path2) {
            try {
                // 使用 Files.isSameFile() 判断两个路径是否指向同一个文件
                // 该方法会考虑符号链接等情况
                return Files.isSameFile(path1, path2);
            } catch (IOException e) {
                // 如果出现 IO 异常则返回 false
                return false;
            }
        }

        public void cancel() {
            watchKey.cancel();
        }
    }
}
