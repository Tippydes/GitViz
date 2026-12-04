package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.service.ErrorType;
import edu.pbl.gitviz.service.LoadProgress;
import edu.pbl.gitviz.service.LoadStep;
import edu.pbl.gitviz.service.OpenFailure;
import edu.pbl.gitviz.service.RepositoryLoader;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.service.git.CancellationToken;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.concurrent.Task;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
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
    /**
     * 后台预查“这个路径是不是某条最近仓库记录”。查的是真实路径，会访问磁盘；
     * 只有打开失败且提示需要“重新定位…”时才执行，结果交给界面线程显示 P9。
     */
    private final Supplier<Optional<RepositoryRecord>> knownRecordLookup;
    /** 预查结果；在后台线程写、界面线程读，因此用 volatile。 */
    private volatile Optional<RepositoryRecord> knownRecord = Optional.empty();

    /** 步骤清单的状态；只在应用线程写（见 {@link #publish}）。 */
    private final ReadOnlyObjectWrapper<LoadProgress> loadProgress =
            new ReadOnlyObjectWrapper<>(LoadProgress.starting(LoadStep.VALIDATE));
    /** 最新的一次进度：上百万条提交时不必每条都挤一次事件队列，见 {@link #publish}。 */
    private final AtomicReference<LoadProgress> latest = new AtomicReference<>();
    /** 每一步最近一次带结论的文字：对话框 300 毫秒后才出现，结论不能只存在它自己的数组里。 */
    private final StepDetails details = new StepDetails();
    /** 是否已经往应用线程排了一次更新。 */
    private final AtomicBoolean updateQueued = new AtomicBoolean();

    LoadTask(RepositoryLoader loader, Path path, CancellationToken token, boolean countsAsOpen,
             Supplier<Optional<RepositoryRecord>> knownRecordLookup) {
        this.loader = Objects.requireNonNull(loader, "loader");
        this.path = Objects.requireNonNull(path, "path");
        this.token = Objects.requireNonNull(token, "token");
        this.countsAsOpen = countsAsOpen;
        this.knownRecordLookup = Objects.requireNonNull(knownRecordLookup, "knownRecordLookup");
    }

    @Override
    protected RepositorySession call() throws Exception {
        try {
            return countsAsOpen
                    ? loader.load(path, token, this::publish)
                    : loader.loadForRefresh(path, token, this::publish);
        } catch (OpenFailure failure) {
            // 只有“路径不存在”才需要 P9 的“重新定位…”，这时才做一次真实路径预查。
            // 正常打开新仓库不做全表扫描：记录里可能有断开的网络盘，逐条 toRealPath() 会拖慢打开，
            // 而且这段解析无法被 CancellationToken 打断（#31 复审）。
            if (!token.isCancelled() && !failure.isCancellation()
                    && failure.info().type() == ErrorType.PATH_MISSING) {
                knownRecord = lookupKnownRecord();
            }
            throw failure;
        }
    }

    /**
     * 失败时不抛异常：预查只是为了让 P9 多一个“重新定位…”，它自己出问题不该顶掉真正的打开结果。
     */
    private Optional<RepositoryRecord> lookupKnownRecord() {
        try {
            return knownRecordLookup.get();
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** 失败处理用：这个路径是不是某条最近仓库记录（后台查好，界面线程直接读）。 */
    Optional<RepositoryRecord> knownRecord() {
        return knownRecord;
    }

    /** 当前步骤与已完成数量；不可变，可安全地在界面线程读取。 */
    ReadOnlyObjectProperty<LoadProgress> loadProgressProperty() {
        return loadProgress.getReadOnlyProperty();
    }

    /**
     * 收到一次进度（在后台线程）。每读一条提交都会回调一次，因此这里把"待显示的快照"合并：
     * 应用线程上已经有一次更新在排队时，新的快照只覆盖数值、不再排队——几万条提交的仓库不会把
     * 事件队列塞满，界面看到的仍是当时最新的进度。
     *
     * <p>合并只影响"当前进行到哪一步"，带结论的文字另外记进 {@link #details}：否则"检查缓存"的结论
     * 会被紧接着的"读取提交"覆盖，延迟出现的 P2 就什么也看不到了。
     */
    private void publish(LoadProgress update) {
        details.record(update);
        latest.set(update);
        if (!updateQueued.compareAndSet(false, true)) {
            return;
        }
        Platform.runLater(this::showLatest);
    }

    /** 某一步最近一次带结论的文字（如"检查缓存（缓存命中）"）；没有结论时为 null。 */
    String detailOf(LoadStep step) {
        return details.of(step);
    }

    /** 把最新快照更新到三路进度上；只在应用线程执行。 */
    private void showLatest() {
        updateQueued.set(false);
        LoadProgress update = latest.get();
        updateMessage(describe(update));
        loadProgress.set(update);
        // 总数未知时 fraction() 返回 -1，JavaFX 把进度条显示成不确定态，而不是假装 0%；
        // 归一化到 0～1 也就统一了"总数 0"（空仓库）与"已完成"的处理
        updateProgress(update.fraction(), 1);
    }

    /** 步骤在清单里的名字（不含实时数字）。 */
    static String label(LoadStep step) {
        return switch (step) {
            case VALIDATE -> "校验路径与 Git 环境";
            case LOCATE_ROOT -> "确认 Git 仓库并定位根目录";
            case CACHE_CHECK -> "检查缓存";
            case READ_COMMITS -> "读取提交";
            case WRITE_CACHE -> "写入缓存与仓库记录";
        };
    }

    /**
     * 进行中（或刚完成）的步骤那一行：读取提交时带上"已读 / 总数"（增量更新时显示"读取新增提交 N / M"），
     * 有结论的步骤（检查缓存）把结论写在括号里——用户要能看出这次为什么快或慢（§2.2.6(a)）。
     */
    static String describe(LoadProgress progress) {
        String text = progress.step() == LoadStep.READ_COMMITS && progress.incremental()
                ? "读取新增提交"
                : label(progress.step());
        if (progress.step() == LoadStep.READ_COMMITS && progress.hasTotal()) {
            text += " " + progress.done() + " / " + progress.total();
        }
        return progress.detail().isEmpty() ? text : text + "（" + progress.detail() + "）";
    }
}
