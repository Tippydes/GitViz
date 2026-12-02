package edu.pbl.gitviz.persistence;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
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
    /** 待执行的任务，按提交顺序执行（例如流式写缓存 CSV，见 {@link #submitJob}）。 */
    private final Deque<Job> jobs = new ArrayDeque<>();
    private final Object lock = new Object();

    /** 写线程是否已收到 drain 调度且尚未退出循环（防重复投递）。 */
    private boolean scheduled;
    /** 写线程当前是否正在执行某一项工作体（工作结束后立即清零，早于通知 future 完成）。 */
    private boolean busy;
    private boolean closed;
    /** 退出时已放弃排队的工作：写线程此后不会再从队列里取任何东西。 */
    private boolean aborted;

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
            if (!scheduled) {
                scheduled = true;
                worker.execute(this::drain);
            }
        }
    }

    /**
     * 排队执行一个任务，并在写线程上按提交顺序运行。
     *
     * <p>用于数据量大、不适合先在内存里拼成整份字符串再交给写线程的写入——分析缓存的两个 CSV
     * 由写线程流式遍历不可变的提交列表写出（§3.6）。调用方可以等返回的 future 完成，
     * 以此保证"缓存写完才写 repositories.json"的顺序（§2.3.2②）。
     *
     * @return 任务执行完成后完成；任务抛出异常时以该异常异常完成
     * @throws IllegalStateException 已经 {@link #close}
     */
    public CompletableFuture<Void> submitJob(Runnable job) {
        Objects.requireNonNull(job, "job");
        CompletableFuture<Void> completion = new CompletableFuture<>();
        synchronized (lock) {
            if (closed) {
                throw new IllegalStateException("持久化线程已关闭，不能再写入");
            }
            jobs.addLast(new Job(job, completion));
            if (!scheduled) {
                scheduled = true;
                worker.execute(this::drain);
            }
        }
        return completion;
    }

    /** 是否还有排队的或正在进行的写入。 */
    public boolean isIdle() {
        synchronized (lock) {
            return !busy && pending.isEmpty() && jobs.isEmpty();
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
            while (busy || !pending.isEmpty() || !jobs.isEmpty()) {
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
            abortQueuedAndShutdown();
            return;
        }
        try {
            if (!worker.awaitTermination(remainingMillis, TimeUnit.MILLISECONDS)) {
                abortQueuedAndShutdown();
            }
        } catch (InterruptedException e) {
            abortQueuedAndShutdown();
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 放弃还没开始的工作，然后强停写线程。
     *
     * <p>顺序是关键：先在锁内清空队列并置位 {@code aborted}，再 {@code shutdownNow()}。反过来的话，
     * 正在执行的任务一旦响应中断返回，{@code drain()} 会抢在清理之前进 {@link #takeNext()} 把本该作废的
     * 任务取走、在已经置了中断标志的写线程上继续跑完，随后作废时队列已空，等 future 的调用方就永远
     * 等不到结果（§3.6 ⑧、T25）。{@code aborted} 也让 {@code drain()} 不再取到任何新工作。
     */
    private void abortQueuedAndShutdown() {
        Deque<Job> leftover;
        synchronized (lock) {
            aborted = true;
            leftover = new ArrayDeque<>(jobs);
            jobs.clear();
            pending.clear();
            busy = false;
            scheduled = false;
            lock.notifyAll();
        }
        worker.shutdownNow();
        // 没有这一步，等待 submitJob 返回值的调用方（例如打开仓库的后台线程在等缓存写完）
        // 会永远等下去——工作线程已经被关掉，再也没有人会去完成这些 future
        for (Job job : leftover) {
            job.completion().completeExceptionally(
                    new CancellationException("持久化线程已关闭，排队中的写入被丢弃"));
        }
    }

    private void drain() {
        while (true) {
            Work next = takeNext();
            if (next == null) {
                return;
            }
            if (next instanceof PendingSnapshot snapshot) {
                try {
                    writer.write(snapshot.target(), snapshot.content());
                } catch (IOException e) {
                    onFailure.accept(e);
                } finally {
                    finishWork();
                }
            } else if (next instanceof Job job) {
                Throwable failure = null;
                try {
                    job.body().run();
                } catch (RuntimeException | Error e) {
                    // 任务自己的失败只报告给等待它的调用方，写线程继续处理后面的任务
                    failure = e;
                } finally {
                    finishWork();
                }
                if (failure == null) {
                    job.completion().complete(null);
                } else {
                    job.completion().completeExceptionally(failure);
                }
            }
        }
    }

    /** 一项工作完成后先置空闲再唤醒等待方：done.join() 返回时 isIdle() 必须立即为 true。 */
    private void finishWork() {
        synchronized (lock) {
            busy = false;
            if (pending.isEmpty() && jobs.isEmpty()) {
                lock.notifyAll();
            }
        }
    }

    /**
     * 取出下一个待办：字符串快照优先（它们都很小，排队等大文件不合适），任务按提交顺序执行；
     * 两者都空时把线程状态标记为空闲并唤醒等待者。
     */
    private Work takeNext() {
        synchronized (lock) {
            if (aborted) {
                // 已经放弃队列：正在执行的任务收尾后直接退出，不再碰剩下的工作
                busy = false;
                scheduled = false;
                lock.notifyAll();
                return null;
            }
            Iterator<Map.Entry<Path, String>> iterator = pending.entrySet().iterator();
            if (iterator.hasNext()) {
                Map.Entry<Path, String> next = iterator.next();
                iterator.remove();
                busy = true;
                return new PendingSnapshot(next.getKey(), next.getValue());
            }
            Work job = jobs.pollFirst();
            if (job == null) {
                busy = false;
                scheduled = false;
                lock.notifyAll();
                return null;
            }
            busy = true;
            return job;
        }
    }

    /** 排队的一项工作：整文件字符串快照，或一个要按顺序执行的流式写入任务。 */
    private sealed interface Work permits PendingSnapshot, Job {
    }

    /** 一次排队的整文件写入。 */
    private record PendingSnapshot(Path target, String content) implements Work {
    }

    /** 一次排队的任务，以及等待它完成的调用方。 */
    private record Job(Runnable body, CompletableFuture<Void> completion) implements Work {
    }
}
