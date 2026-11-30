package edu.pbl.gitviz.ui;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 推迟显示 P2：加载开始 300 毫秒后才显示对话框（§2.2.6(a)）。小型仓库打开得快，
 * 否则对话框会一闪而过；300 毫秒内完成时 {@link #cancel()} 直接把它取消，界面完全不动。
 *
 * <p>本类不接触 JavaFX 对象：切回界面线程由构造时传入的 {@code uiThread} 完成，延迟与计时器都可注入，
 * 因此可以脱离 JavaFX 单测。
 */
final class LoadDialogDelay {

    /** 设计规定的延迟（§2.2.6(a)）。 */
    static final Duration DEFAULT_DELAY = Duration.ofMillis(300);

    private static final ScheduledExecutorService TIMER = createTimer();

    private final Duration delay;
    private final Consumer<Runnable> uiThread;
    private final ScheduledExecutorService timer;
    /** 尚未执行的显示动作；只在调用方线程（应用线程或测试线程）读写。 */
    private ScheduledFuture<?> pending;

    LoadDialogDelay(Duration delay, Consumer<Runnable> uiThread) {
        this(delay, uiThread, TIMER);
    }

    LoadDialogDelay(Duration delay, Consumer<Runnable> uiThread, ScheduledExecutorService timer) {
        this.delay = Objects.requireNonNull(delay, "delay");
        this.uiThread = Objects.requireNonNull(uiThread, "uiThread");
        this.timer = Objects.requireNonNull(timer, "timer");
        if (delay.isNegative()) {
            throw new IllegalArgumentException("delay 不能为负: " + delay);
        }
    }

    /** 延迟后在界面线程执行 {@code show}。重复调用只保留最后一次：同一时刻只会有一个 P2。 */
    void schedule(Runnable show) {
        Objects.requireNonNull(show, "show");
        cancel();
        pending = timer.schedule(() -> uiThread.accept(show), delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** 取消尚未执行的显示。会话已经结束（成功、失败、取消）时调用。 */
    void cancel() {
        if (pending != null) {
            pending.cancel(false);
            pending = null;
        }
    }

    private static ScheduledExecutorService createTimer() {
        return Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "gitviz-load-dialog-timer");
            thread.setDaemon(true);
            return thread;
        });
    }
}
