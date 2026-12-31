package taboolib.common;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.function.Supplier;

/** 运行期依赖仓库。构建工具的本地仓库只作为读取来源，写入和锁都放在自己的目录。 */
public final class RuntimeCache {

    private RuntimeCache() {
    }

    private static String option(String key, String env) {
        String value = System.getProperty(PrimitiveSettings.ID + ".cache." + key);
        if (value == null || value.trim().isEmpty()) {
            value = System.getenv(env);
        }
        return value == null ? "" : value.trim();
    }

    static File selectRoot(String library) {
        String mode = option("mode", "TABOOLIB_CACHE_MODE");
        // 保留旧插件明确配置的本地依赖目录，显式指定共享模式时才覆盖。
        if ("instance".equalsIgnoreCase(mode) || (mode.isEmpty() && !"libraries".equals(library))) {
            return null;
        }
        if (!mode.isEmpty() && !"shared".equalsIgnoreCase(mode)) {
            throw new IllegalArgumentException("缓存模式仅支持 shared 或 instance");
        }
        String root = option("root", "TABOOLIB_CACHE_ROOT");
        String home = System.getProperty("user.home");
        if (root.isEmpty() && (home == null || home.isEmpty())) {
            return null;
        }
        File directory = root.isEmpty() ? new File(home, ".taboolib") : new File(root);
        try {
            Path path = directory.toPath().toAbsolutePath().normalize();
            // JDK 8 对已指向目录的符号链接调用 createDirectories 会报告文件已存在。
            if (!Files.isDirectory(path)) {
                if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                    Files.createDirectories(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
                } else {
                    Files.createDirectories(path);
                }
            }
            if (Files.isWritable(path)) {
                // 无论哪个进程先建目录，都使用同一真实路径生成缓存键和锁。
                return path.toRealPath().toFile();
            }
        } catch (IOException | SecurityException ignored) {
            // 无用户目录的容器仍能使用服务端自己的可写目录。
        }
        PrimitiveIO.warning("用户级缓存目录不可写，已回退到实例缓存");
        return null;
    }

    public static boolean isShared() {
        return PrimitiveSettings.CACHE_ROOT != null;
    }

    public static boolean isDefaultLibrary(File directory) {
        return directory != null && directory.getAbsoluteFile().equals(new File(PrimitiveSettings.FILE_LIBS).getAbsoluteFile());
    }

    /** 同坐标的私服构件可以不同，缓存目录名也不应包含仓库凭据。 */
    public static File repository(String repo) {
        return new File(PrimitiveSettings.FILE_LIBS, PrimitiveIO.getHash(repo));
    }

    public static File resolve(File directory, String path) {
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..") || part.indexOf('\\') >= 0 || part.indexOf(':') >= 0) {
                throw new IllegalArgumentException("依赖相对路径无效");
            }
        }
        return new File(directory, path);
    }

    @FunctionalInterface
    public interface Relocator {
        void write(File output) throws IOException;
    }

    /** 锁仅覆盖产物和标记的发布。等待期间开发者可能重新发布了同一坐标的 JAR。 */
    public static File relocate(String prefix, Supplier<String> fingerprint, boolean force, Relocator relocator) throws IOException {
        for (int attempt = 0; attempt < 2; attempt++) {
            String hash = fingerprint.get();
            File jar = PrimitiveLoader.relocationFile(prefix, hash);
            if (!force && PrimitiveLoader.isCacheUsable(jar, hash)) {
                CacheStatistics.relocated(jar, true);
                return jar;
            }
            boolean published = withLock(jar, () -> {
                if (isShared() && !force && PrimitiveLoader.isCacheUsable(jar, hash)) {
                    CacheStatistics.relocated(jar, true);
                    return true;
                }
                Files.createDirectories(jar.getParentFile().toPath());
                try (RelocationOutput output = new RelocationOutput(jar)) {
                    relocator.write(output.file());
                    // 原文件由外部构建工具管理，不参与本框架的锁。不能用旧指纹发布新字节。
                    if (isShared() && !hash.equals(fingerprint.get())) {
                        return false;
                    }
                    output.commit();
                }
                CacheStatistics.relocated(jar, false);
                PrimitiveLoader.writeCacheMarker(jar, hash);
                return true;
            });
            if (published) return jar;
        }
        throw new IOException("重定位期间源文件连续发生变化，请在构件发布完成后重试");
    }

    @FunctionalInterface
    public interface Operation<T, E extends Exception> {
        T run() throws E;
    }

    /**
     * 同一进程关闭指向同一文件的其他通道时，系统可能连带释放当前锁。
     * 用规范路径对应的同一监视器跨插件类加载器串行打开和关闭通道，再由文件锁协调不同进程。
     * 不能随解锁删除锁文件，否则等待者与新进程可能锁住两个不同的文件。
     */
    public static <T, E extends Exception> T withLock(File target, Operation<T, E> operation) throws IOException, E {
        if (!isShared()) return operation.run();
        Path root = PrimitiveSettings.CACHE_ROOT.toPath();
        Path file = target.toPath().toAbsolutePath().normalize();
        String key = (file.startsWith(root) ? root.relativize(file) : file).toString();
        Path locks = Files.createDirectories(root.resolve("locks")).toRealPath();
        Path path = locks.resolve(PrimitiveIO.getHash(key) + ".lock");
        String monitor = ("TabooLib.lock:" + path).intern();
        if (Thread.holdsLock(monitor)) {
            throw new IllegalStateException("不允许嵌套获取同一缓存锁");
        }
        synchronized (monitor) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("等待缓存锁时被中断");
            }
            try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock ignored = channel.lock()) {
                return operation.run();
            }
        }
    }
}
