package edu.pbl.gitviz.ui;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2 的 300 毫秒延迟（§2.2.6(a)）：小仓库打开时不显示对话框，慢的才显示。
 *
 * <p>延迟与计时器都可注入，测试用几十毫秒代替 300 毫秒，不必真的等。
 */
class LoadDialogDelayTest {

    private ScheduledExecutorService timer;

    @BeforeEach
    void startTimer() {
        timer = Executors.newSingleThreadScheduledExecutor();
    }

    @AfterEach
    void stopTimer() {
        timer.shutdownNow();
    }

    @Test
    void theDesignedDelayIsThreeHundredMilliseconds() {
        assertEquals(300, LoadDialogDelay.DEFAULT_DELAY.toMillis());
    }

    @Test
    void showsTheDialogAfterTheDelay() throws InterruptedException {
        CountDownLatch shown = new CountDownLatch(1);
        LoadDialogDelay delay = new LoadDialogDelay(Duration.ofMillis(50), Runnable::run, timer);

        delay.schedule(shown::countDown);

        assertTrue(shown.await(5, TimeUnit.SECONDS), "延迟结束后应当显示 P2");
    }

    @Test
    void aLoadThatFinishesWithinTheDelayNeverShowsTheDialog() throws InterruptedException {
        AtomicInteger shown = new AtomicInteger();
        LoadDialogDelay delay = new LoadDialogDelay(Duration.ofMillis(150), Runnable::run, timer);

        delay.schedule(shown::incrementAndGet);
        delay.cancel();

        Thread.sleep(400);
        assertEquals(0, shown.get(), "300 毫秒内完成的加载不应让对话框闪一下");
    }

    @Test
    void onlyTheLastScheduledDialogIsShown() throws InterruptedException {
        AtomicInteger first = new AtomicInteger();
        AtomicInteger second = new AtomicInteger();
        LoadDialogDelay delay = new LoadDialogDelay(Duration.ofMillis(50), Runnable::run, timer);

        delay.schedule(first::incrementAndGet);
        delay.schedule(second::incrementAndGet);

        assertTrue(awaitCount(second, 1, 5, TimeUnit.SECONDS), "最后一次安排应当执行");
        assertEquals(0, first.get(), "同一时刻只会有一个 P2");
    }

    private static boolean awaitCount(AtomicInteger counter, int expected, long timeout, TimeUnit unit)
            throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (System.nanoTime() < deadline) {
            if (counter.get() >= expected) {
                return true;
            }
            Thread.sleep(10);
        }
        return counter.get() >= expected;
    }
}
