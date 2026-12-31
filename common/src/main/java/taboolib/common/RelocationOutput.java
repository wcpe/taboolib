package taboolib.common;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;

/**
 * 重定位器只读源 JAR，但会先打开输出再校验输入。
 * 在缓存目录内写完再替换目标，失败时只清理本次写入的半成品。
 */
public final class RelocationOutput implements Closeable {

    private final Path target;
    private final Path pending;
    private final PosixFileAttributeView targetAttributes;
    private boolean committed;

    public RelocationOutput(File target) throws IOException {
        this.target = target.toPath().toAbsolutePath();
        this.targetAttributes = Files.getFileAttributeView(this.target, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        // 半成品从创建起就只允许所有者读写，不能等写完后再收紧权限。
        Path directory = this.target.getParent();
        this.pending = targetAttributes == null
                ? Files.createTempFile(directory, ".relocate-", ".part")
                : Files.createTempFile(directory, ".relocate-", ".part",
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    }

    public File file() {
        return pending.toFile();
    }

    public void commit() throws IOException {
        preservePermissions();
        try {
            Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(pending, target, StandardCopyOption.REPLACE_EXISTING);
        }
        committed = true;
    }

    private void preservePermissions() throws IOException {
        if (targetAttributes == null) {
            return;
        }
        PosixFileAttributes previous;
        try {
            previous = targetAttributes.readAttributes();
        } catch (NoSuchFileException ignored) {
            // 首次生成缓存，沿用半成品的私有权限。
            return;
        }
        if (!previous.isRegularFile()) {
            return;
        }
        // 写完后再恢复只读或组共享权限，避免将原有组权限授予进程的默认组。
        PosixFileAttributeView output = Files.getFileAttributeView(pending, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (!previous.group().equals(output.readAttributes().group())) {
            output.setGroup(previous.group());
        }
        output.setPermissions(previous.permissions());
    }

    @Override
    public void close() throws IOException {
        if (!committed) {
            Files.deleteIfExists(pending);
        }
    }
}
