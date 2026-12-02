package edu.pbl.gitviz.persistence;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PersistenceExecutorTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @TempDir
    Path temp;

    private PersistenceExecutor executor;

    @AfterEach
    void closeExecutor() {
        if (executor != null) {
            executor.close(Duration.ofSeconds(5));
        }
    }

    @Test
    void writingHappensOnABackgroundThreadAndWaitsArePossible() throws Exception {
        executor = new PersistenceExecutor();
        Path target = temp.resolve("repositories.json");

        executor.submit(target, "内容");
        assertTrue(executor.awaitIdle(TIMEOUT));
        assertTrue(executor.isIdle());

        assertEquals("内容", Files.readString(target, StandardCharsets.UTF_8));
    }

    @Test
    void queuedWritesForTheSameFileCollapseToTheLatestSnapshot() throws Exception {
        executor = new PersistenceExecutor();
        Path target = temp.resolve("repositories.json");

        executor.submit(target, "第一版");
        executor.submit(target, "第二版");
        executor.submit(target, "第三版");
        assertTrue(executor.awaitIdle(TIMEOUT));

        assertEquals("第三版", Files.readString(target, StandardCharsets.UTF_8),
                "同一个文件排队的多个写任务只保留最新的快照");
    }

    @Test
    void differentFilesAreAllWritten() throws Exception {
        executor = new PersistenceExecutor();
        Path first = temp.resolve("a.json");
        Path second = temp.resolve("b.json");

        executor.submit(first, "A");
        executor.submit(second, "B");
        assertTrue(executor.awaitIdle(TIMEOUT));

        assertEquals("A", Files.readString(first, StandardCharsets.UTF_8));
        assertEquals("B", Files.readString(second, StandardCharsets.UTF_8));
    }

    @Test
    void aFailingWriteDoesNotStopLaterWrites() throws Exception {
        executor = new PersistenceExecutor(new AtomicFileWriter(), failure -> { });
        Path blocked = temp.resolve("blocked.json");
        // 目标路径上是一个目录：写入必然失败
        Files.createDirectories(blocked);
        Path target = temp.resolve("repositories.json");

        executor.submit(blocked, "写不进去");
        executor.submit(target, "后面的写入仍然要成功");
        assertTrue(executor.awaitIdle(TIMEOUT));

        assertEquals("后面的写入仍然要成功", Files.readString(target, StandardCharsets.UTF_8));
        assertTrue(Files.isDirectory(blocked));
    }

    @Test
    void closingWaitsForQueuedWrites() throws IOException {
        executor = new PersistenceExecutor();
        Path target = temp.resolve("repositories.json");

        executor.submit(target, "退出前排队的内容");
        executor.close(Duration.ofSeconds(5));
        executor = null;

        assertEquals("退出前排队的内容", Files.readString(target, StandardCharsets.UTF_8));
    }

    @Test
    void aJobRunsOnTheWriteThreadAndItsFutureCompletesAfterwards() throws Exception {
        executor = new PersistenceExecutor();
        Path target = temp.resolve("cache/commits.csv");

        CompletableFuture<Void> done = executor.submitJob(() -> {
            try {
                Files.createDirectories(target.getParent());
                Files.writeString(target, "hash\n", StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        done.join();

        // 缓存的 CSV 由写线程流式写出（§3.6），调用方等 future 完成就能保证"缓存写完才写仓库记录"
        assertEquals("hash\n", Files.readString(target, StandardCharsets.UTF_8));
        assertTrue(executor.isIdle());
    }

    @Test
    void aFailingJobIsReportedToItsCallerAndDoesNotStopLaterWrites() throws Exception {
        executor = new PersistenceExecutor();
        Path target = temp.resolve("repositories.json");

        CompletableFuture<Void> failed = executor.submitJob(() -> {
            throw new IllegalStateException("写缓存失败");
        });

        ExecutionException error = assertThrows(ExecutionException.class, failed::get);
        assertEquals("写缓存失败", error.getCause().getMessage());

        executor.submit(target, "后面的写入仍然要成功");
        assertTrue(executor.awaitIdle(TIMEOUT));
        assertEquals("后面的写入仍然要成功", Files.readString(target, StandardCharsets.UTF_8));
    }

    @Test
    void closingWithAJobStillQueuedFailsItsFutureInsteadOfLeavingTheCallerWaiting() throws Exception {
        executor = new PersistenceExecutor();
        CountDownLatch running = new CountDownLatch(1);
        AtomicBoolean queuedRan = new AtomicBoolean();
        // 一个"卡住"的任务：它占住写线程，让后面那个任务无论如何都还没开始
        CompletableFuture<Void> blocking = executor.submitJob(() -> {
            running.countDown();
            try {
                Thread.sleep(3_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(running.await(5, TimeUnit.SECONDS));
        CompletableFuture<Void> queued = executor.submitJob(() -> queuedRan.set(true));

        // 超时强停：排队中的任务永远不会被执行，等待它的调用方必须立刻拿到失败，而不是死等
        executor.close(Duration.ofMillis(50));

        // CompletableFuture 对"被取消"的 future 直接抛 CancellationException（不包 ExecutionException）
        CancellationException error = assertThrows(CancellationException.class,
                () -> queued.get(2, TimeUnit.SECONDS));
        assertEquals("持久化线程已关闭，排队中的写入被丢弃", error.getMessage());
        blocking.get(5, TimeUnit.SECONDS);
        // 队列要先于 shutdownNow 清空：否则中断后的写线程可能抢在作废之前把这一项取走并跑完
        assertFalse(queuedRan.get(), "已经作废的排队任务不能再在写线程上跑起来");
    }
}
