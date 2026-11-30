package edu.pbl.gitviz.persistence;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * 原子写入一个文件（§3.6）。
 *
 * <p>按三步进行，保证任何时刻崩溃，目标文件要么是完整的旧版本，要么是完整的新版本：
 * <ol>
 *   <li>写入同目录的 {@code 名字.tmp}，并调用 {@link FileChannel#force(boolean)} 确保落盘；</li>
 *   <li>目标文件已存在时，把它复制为 {@code 名字.bak}；</li>
 *   <li>{@code Files.move(tmp, target, ATOMIC_MOVE, REPLACE_EXISTING)}。</li>
 * </ol>
 *
 * <p>临时文件必须与目标文件在同一目录，因为原子移动只能在同一文件系统内进行。
 * 文本一律 UTF-8、不带 BOM。非线程安全：只由 {@link PersistenceExecutor} 的单线程调用。
 */
public final class AtomicFileWriter {

    /** Windows 上文件可能被杀毒软件短暂占用，移动失败时的重试次数与间隔（§3.6）。 */
    private static final int MOVE_ATTEMPTS = 3;
    private static final long RETRY_DELAY_MILLIS = 100;

    /** 写入文本（UTF-8，无 BOM）。 */
    public void write(Path target, String content) throws IOException {
        write(target, content.getBytes(StandardCharsets.UTF_8));
    }

    public void write(Path target, byte[] content) throws IOException {
        Path directory = target.getParent();
        if (directory != null) {
            Files.createDirectories(directory);
        }
        Path temp = tempFileFor(target);
        try {
            writeAndForce(temp, content);
            copyToBackup(target);
            moveIntoPlace(temp, target);
        } catch (IOException e) {
            deleteQuietly(temp);
            throw e;
        }
    }

    /** 目标文件对应的临时文件路径。启动时按后缀清理它们（{@link DataDirectory#deleteStaleTempFiles()}）。 */
    public static Path tempFileFor(Path target) {
        return target.resolveSibling(target.getFileName() + DataDirectory.TEMP_SUFFIX);
    }

    /** 上一个版本的备份文件路径。 */
    public static Path backupFileFor(Path target) {
        return target.resolveSibling(target.getFileName() + DataDirectory.BACKUP_SUFFIX);
    }

    private static void writeAndForce(Path temp, byte[] content) throws IOException {
        try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            ByteBuffer buffer = ByteBuffer.wrap(content);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
    }

    private static void copyToBackup(Path target) throws IOException {
        if (Files.exists(target)) {
            Files.copy(target, backupFileFor(target), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void moveIntoPlace(Path temp, Path target) throws IOException {
        IOException lastFailure = null;
        for (int attempt = 1; attempt <= MOVE_ATTEMPTS; attempt++) {
            try {
                moveOnce(temp, target);
                return;
            } catch (IOException e) {
                lastFailure = e;
                if (attempt < MOVE_ATTEMPTS) {
                    try {
                        Thread.sleep(RETRY_DELAY_MILLIS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw e;
                    }
                }
            }
        }
        throw lastFailure;
    }

    private static void moveOnce(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            // 文件系统不支持原子移动时退回到普通替换：至少保证不会读到写了一半的文件
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // 删不掉也无妨：目标文件完好，残留的 .tmp 由下次启动清理
        }
    }
}
