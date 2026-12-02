package edu.pbl.gitviz.service;

import java.util.Objects;

/**
 * 打开仓库的一次进度快照（§2.2.6(a)）：现在做到第几步、这一步已经完成多少。
 *
 * <p>不可变，可以从后台线程安全地传给界面线程。只描述事实（哪一步、多少条）和一句结论，
 * 文字由界面层负责组织——"读取提交 1200 / 5800"这类文案属于 P2。
 *
 * @param step        正在进行的步骤；它之前的步骤都已经完成，之后的步骤还没开始
 * @param done        当前步骤已完成的数量，例如已读取的提交数
 * @param total       当前步骤的总数，例如 {@code rev-list --count} 得到的提交数；{@code -1} 表示还不知道
 * @param detail      这一步的结论，例如"检查缓存（缓存命中）"里的"缓存命中"；没有结论时为空串
 * @param incremental 是否处于增量读取（仅读取 {@code 旧head..HEAD} 的新增提交），供 P2 渲染为"读取新增提交 N / M"
 */
public record LoadProgress(LoadStep step, long done, long total, String detail, boolean incremental) {

    public LoadProgress {
        Objects.requireNonNull(step, "step");
        if (done < 0) {
            throw new IllegalArgumentException("done 不能为负: " + done);
        }
        if (total < -1) {
            throw new IllegalArgumentException("total 只能是 -1（未知）或非负数: " + total);
        }
        detail = detail == null ? "" : detail;
    }

    /** 非增量的带结论进度。 */
    public LoadProgress(LoadStep step, long done, long total, String detail) {
        this(step, done, total, detail, false);
    }

    /** 只有数量的进度，没有结论。 */
    public LoadProgress(LoadStep step, long done, long total) {
        this(step, done, total, "", false);
    }

    /** 刚开始某一步，总数未知。 */
    public static LoadProgress starting(LoadStep step) {
        return new LoadProgress(step, 0, -1);
    }

    /** 刚开始增量读取步骤，新增总数尚未算出。 */
    public static LoadProgress startingIncremental() {
        return new LoadProgress(LoadStep.READ_COMMITS, 0, -1, "", true);
    }

    /** 总数已知，还没开始计数。 */
    public static LoadProgress counting(LoadStep step, long total) {
        return new LoadProgress(step, 0, total);
    }

    /** 增量读取的新增总数已知，还没开始计数。 */
    public static LoadProgress countingIncremental(long total) {
        return new LoadProgress(LoadStep.READ_COMMITS, 0, total, "", true);
    }

    /** 增量读取中，已读 {@code done} / {@code total} 条新增提交。 */
    public static LoadProgress readingIncremental(long done, long total) {
        return new LoadProgress(LoadStep.READ_COMMITS, done, total, "", true);
    }

    /** 某一步的结论（"检查缓存"用它说明命中、增量还是需要重建），已带上这句结论。 */
    public static LoadProgress conclusion(LoadStep step, String detail) {
        return new LoadProgress(step, 0, -1, detail, false);
    }

    /** 总数是否已经知道。未知时进度条显示不确定态，而不是 0%。 */
    public boolean hasTotal() {
        return total >= 0;
    }

    /** 当前步骤的完成比例（0～1）；总数未知时为 {@code -1}，对应 JavaFX 的不确定态。 */
    public double fraction() {
        if (!hasTotal()) {
            return -1;
        }
        return total == 0 ? 1 : Math.min(1, (double) done / total);
    }
}
