package edu.pbl.gitviz.persistence;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 单线程写盘（§3.6）。
 *
 * <p>所有写操作都排队到同一条线程：界面不会被磁盘阻塞，也不会有两个线程同时写同一个文件。
 * 提交任务前，调用方（JavaFX 应用线程）已经把对象序列化成不可变的字符串快照，写线程只处理这个字符串，
 * 因此不存在并发修改。
 *
 * <p>同一个文件有多个写任务在排队时只保留最新的快照：例如连续快速删除多条书签，只需要最后写一次，
 * 结果却完全相同。
 */
public final class PersistenceExecutor implements AutoCloseable {

    /** 退出时等待排队写入完成的默认超时时间（T25）。 */
    public static final Duration DEFAULT_CLOSE_TIMEOUT = Duration.ofSeconds(3);

    private final AtomicFileWriter writer;
    private final Consumer<IOException> onFailure;
    private final ExecutorService worker;

    /** 待写入的快照，按提交顺序保存；同一个文件的旧快照会被新快照替换。 */
    private final Map<Path, String> pending = new LinkedHashMap<>();
    private final Object lock = new Object();

    private boolean draining;
    private boolean closed;

    public PersistenceExecutor() {
        this(new AtomicFileWriter(), failure -> { });
    }

    /**
     * @param onFailure 写盘失败时的回调（§3.7：失败不影响本次操作，界面在状态栏提示；日志由 #5 接入）
     */
    public PersistenceExecutor(AtomicFileWriter writer, Consumer<IOException> onFailure) {
        this.writer = Objects.requireNonNull(writer, "writer");
        this.onFailure = Objects.requireNonNull(onFailure, "onFailure");
        this.worker = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "gitviz-persistence");
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * 排队写入。同一个文件连续提交多次时，只有最后一次的内容会被写下。
     *
     * @param content 已经序列化好的完整文件内容
     * @throws IllegalStateException 已经 {@link #close}
     */
    public void submit(Path target, String content) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(content, "content");
        synchronized (lock) {
            if (closed) {
                throw new IllegalStateException("持久化线程已关闭，不能再写入: " + target);
            }
            pending.put(target, content);
            if (!draining) {
                draining = true;
                worker.execute(this::drain);
            }
        }
    }

    /** 是否还有排队的或正在进行的写入。 */
    public boolean isIdle() {
        synchronized (lock) {
            return !draining && pending.isEmpty();
        }
    }

    /**
     * 等待所有排队的写入完成。
     *
     * @return 在超时前完成时为 true
     */
    public boolean awaitIdle(Duration timeout) throws InterruptedException {
        return awaitIdleUntil(System.nanoTime() + timeout.toNanos());
    }

    /** 与 {@link #awaitIdle} 相同，但用绝对截止时间，便于多段等待共享同一个总预算。 */
    private boolean awaitIdleUntil(long deadlineNanos) throws InterruptedException {
        synchronized (lock) {
            while (draining || !pending.isEmpty()) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0) {
                    return false;
                }
                TimeUnit.NANOSECONDS.timedWait(lock, remainingNanos);
            }
            return true;
        }
    }

    @Override
    public void close() {
        close(DEFAULT_CLOSE_TIMEOUT);
    }

    /**
     * 停止接受新任务，等排队任务写完，然后结束写线程。两段等待共享同一个 {@code timeout} 预算，
     * 所以最坏情况下也只阻塞这么久（§3.6 ⑧、T25）：窗口不会因为磁盘异常而关不掉。
     */
    public void close(Duration timeout) {
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
        }
        long deadlineNanos = System.nanoTime() + timeout.toNanos();
        try {
            awaitIdleUntil(deadlineNanos);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        worker.shutdown();
        long remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        if (remainingMillis <= 0) {
            // 已经用完预算：不再等，直接结束线程，写了一半的临时文件由下次启动清理
            worker.shutdownNow();
            return;
        }
        try {
            if (!worker.awaitTermination(remainingMillis, TimeUnit.MILLISECONDS)) {
                worker.shutdownNow();
            }
        } catch (InterruptedException e) {
            worker.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private void drain() {
        while (true) {
            Map.Entry<Path, String> next = takeNext();
            if (next == null) {
                return;
            }
            try {
                writer.write(next.getKey(), next.getValue());
            } catch (IOException e) {
                onFailure.accept(e);
            }
        }
    }

    /** 取出下一个快照；没有时把线程状态标记为空闲并唤醒等待者。 */
    private Map.Entry<Path, String> takeNext() {
        synchronized (lock) {
            Iterator<Map.Entry<Path, String>> iterator = pending.entrySet().iterator();
            if (!iterator.hasNext()) {
                draining = false;
                lock.notifyAll();
                return null;
            }
            Map.Entry<Path, String> next = iterator.next();
            iterator.remove();
            return next;
        }
    }
}
