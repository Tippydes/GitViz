package edu.pbl.gitviz.persistence;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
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

    /**
     * 内容的来源：由调用方逐行写到给定的 writer 上。用来避免把大文件整份拼进内存——
     * 分析缓存的两个 CSV 在大型仓库里可能有几十万行（§3.6"缓存的 CSV 数据量大"）。
     */
    @FunctionalInterface
    public interface ContentWriter {
        void writeTo(Writer writer) throws IOException;
    }

    /**
     * 流式写入：先写 {@code 名字.tmp} 并落盘，再原子替换目标，不生成 {@code .bak}。
     *
     * <p>与 {@link #write(Path, String)} 的区别有两点：内容不经过内存里的整份字符串；
     * 不保留上一个版本的备份——{@code .bak} 只属于用户数据（§3.2 表 7），缓存随时可以从 Git 重建。
     */
    public void writeStreaming(Path target, ContentWriter content) throws IOException {
        Path temp = writeTemp(target, content);
        moveIntoPlace(temp, target);
    }

    /**
     * 只写临时文件、不替换目标：调用方需要一次替换多个文件时（缓存的 meta.json 必须是最后一步），
     * 可以先把几个临时文件都写好，再逐个 {@link #moveIntoPlace}。
     *
     * @return 临时文件路径，位于目标文件的同一目录
     */
    public Path writeTemp(Path target, ContentWriter content) throws IOException {
        Path directory = target.getParent();
        if (directory != null) {
            Files.createDirectories(directory);
        }
        Path temp = tempFileFor(target);
        try {
            writeAndForce(temp, content);
            return temp;
        } catch (IOException | RuntimeException e) {
            deleteQuietly(temp);
            throw e;
        }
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

    /** 流式写临时文件：先 flush 再 force，最后关闭时才真正落盘。 */
    private static void writeAndForce(Path temp, ContentWriter content) throws IOException {
        try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            Writer writer = new BufferedWriter(new OutputStreamWriter(
                    Channels.newOutputStream(channel), StandardCharsets.UTF_8));
            content.writeTo(writer);
            writer.flush();
            // force 必须在关闭写入器之前：关闭会把 channel 一起关掉
            channel.force(true);
        }
    }

    private static void copyToBackup(Path target) throws IOException {
        if (Files.exists(target)) {
            Files.copy(target, backupFileFor(target), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * 把临时文件原子替换到目标位置。Windows 上文件可能被杀毒软件短暂占用，
     * 失败时间隔 100 毫秒重试，最多 3 次（§3.6）。
     */
    public static void moveIntoPlace(Path temp, Path target) throws IOException {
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

    /**
     * 删除一个临时文件，删不掉就算了（目标文件完好，残留的 {@code .tmp} 由下次启动清理）。
     *
     * <p>包级可见：分析缓存的写入收尾也要清理 {@code meta.json} 的临时文件，不该再抄一份。
     */
    static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // 删不掉也无妨：目标文件完好，残留的 .tmp 由下次启动清理
        }
    }
}
