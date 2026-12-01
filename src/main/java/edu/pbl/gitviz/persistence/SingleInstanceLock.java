package edu.pbl.gitviz.persistence;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.Optional;

/**
 * 单实例文件锁（§3.2 表 7、§3.7 表 18、T01、T25）：通过对 {@code app.lock} 加 {@link FileLock}，
 * 防止两个实例同时写入同一份用户数据。
 *
 * <p>锁文件本身保持为空（0 字节）。返回值区分“锁已被占用（{@link Optional#empty()}）”与
 * “文件/目录不可写（抛出 {@link IOException}）”，后者由上层引导进入只读模式，而不是误报“程序已在运行”。
 */
public final class SingleInstanceLock implements AutoCloseable {

    private final FileChannel channel;
    private final FileLock lock;
    private boolean closed;

    private SingleInstanceLock(FileChannel channel, FileLock lock) {
        this.channel = channel;
        this.lock = lock;
    }

    /**
     * 尝试获取独占文件锁。
     *
     * @return 获取成功返回锁对象；已被同一机器上另一实例（或同进程已有实例）占用返回空
     * @throws IOException 锁文件无法打开或目录不可写
     */
    public static Optional<SingleInstanceLock> tryAcquire(Path lockFile) throws IOException {
        Objects.requireNonNull(lockFile, "lockFile");
        FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            FileLock lock = channel.tryLock();
            if (lock == null) {
                closeQuietly(channel);
                return Optional.empty();
            }
            // §3.2 表 7 规定锁文件内容为空，若外部曾写入残留内容则清空
            if (channel.size() > 0) {
                channel.truncate(0);
            }
            return Optional.of(new SingleInstanceLock(channel, lock));
        } catch (OverlappingFileLockException e) {
            closeQuietly(channel);
            return Optional.empty();
        } catch (IOException | RuntimeException e) {
            closeQuietly(channel);
            throw e;
        }
    }

    public synchronized boolean isHeld() {
        return !closed && lock.isValid();
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            if (lock.isValid()) {
                lock.release();
            }
        } catch (IOException ignored) {
            // 释放异常不阻塞程序退出
        } finally {
            closeQuietly(channel);
        }
    }

    private static void closeQuietly(FileChannel channel) {
        try {
            channel.close();
        } catch (IOException ignored) {
            // 关闭通道异常不阻塞上层分支
        }
    }
}
