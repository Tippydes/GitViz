package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.service.LoadProgress;
import edu.pbl.gitviz.service.LoadStep;
import edu.pbl.gitviz.service.RepositoryLoader;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.service.git.CancellationToken;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.concurrent.Task;

import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 在后台线程打开仓库，并把进度推到界面（§2.2.6(a)、T02 / T22）。
 *
 * <p>进度分三路，都只在 JavaFX 应用线程上读写：
 * <ul>
 *   <li>{@link #updateMessage}：进行中步骤的一行文字，如"读取提交 1200 / 5800"；</li>
 *   <li>{@link #updateProgress}：进度条，总数未知时用不确定态；</li>
 *   <li>{@link #loadProgressProperty}：不可变快照，P2 据此判断哪一步已完成、哪一步进行中。</li>
 * </ul>
 */
final class LoadTask extends Task<RepositorySession> {

    private final RepositoryLoader loader;
    private final Path path;
    private final CancellationToken token;
    /** 是否算一次"打开"：刷新（T22）不增加仓库记录的打开次数。 */
    private final boolean countsAsOpen;

    /** 步骤清单的状态；只在应用线程写（见 {@link #publish}）。 */
    private final ReadOnlyObjectWrapper<LoadProgress> loadProgress =
            new ReadOnlyObjectWrapper<>(LoadProgress.starting(LoadStep.VALIDATE));
    /** 最新的一次进度：上百万条提交时不必每条都挤一次事件队列，见 {@link #publish}。 */
    private final AtomicReference<LoadProgress> latest = new AtomicReference<>();
    /** 是否已经往应用线程排了一次更新。 */
    private final AtomicBoolean updateQueued = new AtomicBoolean();

    LoadTask(RepositoryLoader loader, Path path, CancellationToken token, boolean countsAsOpen) {
        this.loader = Objects.requireNonNull(loader, "loader");
        this.path = Objects.requireNonNull(path, "path");
        this.token = Objects.requireNonNull(token, "token");
        this.countsAsOpen = countsAsOpen;
    }

    @Override
    protected RepositorySession call() throws Exception {
        return countsAsOpen
                ? loader.load(path, token, this::publish)
                : loader.loadForRefresh(path, token, this::publish);
    }

    /** 当前步骤与已完成数量；不可变，可安全地在界面线程读取。 */
    ReadOnlyObjectProperty<LoadProgress> loadProgressProperty() {
        return loadProgress.getReadOnlyProperty();
    }

    /**
     * 收到一次进度（在后台线程）。每读一条提交都会回调一次，因此这里把"待显示的快照"合并：
     * 应用线程上已经有一次更新在排队时，新的快照只覆盖数值、不再排队——几万条提交的仓库不会把
     * 事件队列塞满，界面看到的仍是当时最新的进度。
     */
    private void publish(LoadProgress update) {
        latest.set(update);
        if (!updateQueued.compareAndSet(false, true)) {
            return;
        }
        Platform.runLater(this::showLatest);
    }

    /** 把最新快照更新到三路进度上；只在应用线程执行。 */
    private void showLatest() {
        updateQueued.set(false);
        LoadProgress update = latest.get();
        updateMessage(describe(update));
        loadProgress.set(update);
        if (update.hasTotal()) {
            updateProgress(update.done(), Math.max(update.total(), 1));
        } else {
            // 还不知道总数：进度条显示不确定态，而不是假装 0%
            updateProgress(-1, 1);
        }
    }

    /** 步骤在清单里的名字（不含实时数字）。 */
    static String label(LoadStep step) {
        return switch (step) {
            case VALIDATE -> "校验路径与 Git 环境";
            case LOCATE_ROOT -> "确认 Git 仓库并定位根目录";
            case READ_COMMITS -> "读取提交";
        };
    }

    /** 进行中步骤的文字：读取提交时带上"已读 / 总数"（§2.2.6(a)）。 */
    static String describe(LoadProgress progress) {
        if (progress.step() != LoadStep.READ_COMMITS || !progress.hasTotal()) {
            return label(progress.step());
        }
        return label(progress.step()) + " " + progress.done() + " / " + progress.total();
    }
}
