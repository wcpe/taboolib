package taboolib.common;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/**
 * 重定位器只读源 JAR，但会先打开输出再校验输入。
 * 在缓存目录内写完再替换目标，失败时只清理本次写入的半成品。
 */
public final class RelocationOutput implements Closeable {

    private final File target;
    private final File pending;
    private boolean committed;

    public RelocationOutput(File target) throws IOException {
        this.target = target;
        this.pending = File.createTempFile(".relocate-", ".part", target.getAbsoluteFile().getParentFile());
    }

    public File file() {
        return pending;
    }

    public void commit() throws IOException {
        try {
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        committed = true;
    }

    @Override
    public void close() throws IOException {
        if (!committed) {
            Files.deleteIfExists(pending.toPath());
        }
    }
}
