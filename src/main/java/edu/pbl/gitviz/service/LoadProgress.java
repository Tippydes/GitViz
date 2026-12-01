package edu.pbl.gitviz.service;

import java.util.Objects;

/**
 * 打开仓库的一次进度快照（§2.2.6(a)）：现在做到第几步、这一步已经完成多少。
 *
 * <p>不可变，可以从后台线程安全地传给界面线程。只描述事实（哪一步、多少条），
 * 文字由界面层负责组织——"读取提交 1200 / 5800"这类文案属于 P2。
 *
 * @param step  正在进行的步骤；它之前的步骤都已经完成，之后的步骤还没开始
 * @param done  当前步骤已完成的数量，例如已读取的提交数
 * @param total 当前步骤的总数，例如 {@code rev-list --count} 得到的提交数；{@code -1} 表示还不知道
 */
public record LoadProgress(LoadStep step, long done, long total) {

    public LoadProgress {
        Objects.requireNonNull(step, "step");
        if (done < 0) {
            throw new IllegalArgumentException("done 不能为负: " + done);
        }
        if (total < -1) {
            throw new IllegalArgumentException("total 只能是 -1（未知）或非负数: " + total);
        }
    }

    /** 刚开始某一步，总数未知。 */
    public static LoadProgress starting(LoadStep step) {
        return new LoadProgress(step, 0, -1);
    }

    /** 总数已知，还没开始计数。 */
    public static LoadProgress counting(LoadStep step, long total) {
        return new LoadProgress(step, 0, total);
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
