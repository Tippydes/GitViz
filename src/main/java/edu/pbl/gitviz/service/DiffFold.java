package edu.pbl.gitviz.service;

/**
 * 大差异的折叠判断（§2.2.4 ④）。
 *
 * <p>差异行数超过阈值时界面先只显示一行"差异较大（共 N 行），点击展开"，避免一次渲染上万行。
 * 阈值来自设置（§3.4.2 {@code largeDiffThreshold}，1000～50000，默认 5000）；
 * 设置页（#19）接入之前用 {@link #DEFAULT_THRESHOLD_LINES}。
 *
 * <p>判断与文案放在服务层而不是界面里，是为了让阈值边界（等于阈值、阈值 + 1）能脱离界面单测。
 */
public final class DiffFold {

    /** §3.4.2 的默认值。 */
    public static final int DEFAULT_THRESHOLD_LINES = 5000;

    private DiffFold() {
    }

    /** 恰好等于阈值时不算"超过"，仍然直接显示。 */
    public static boolean shouldCollapse(int lineCount, int thresholdLines) {
        if (lineCount < 0) {
            throw new IllegalArgumentException("差异行数不能为负: " + lineCount);
        }
        if (thresholdLines < 0) {
            throw new IllegalArgumentException("阈值不能为负: " + thresholdLines);
        }
        return lineCount > thresholdLines;
    }

    /** 折叠时显示的一句话。 */
    public static String collapsedNotice(int lineCount) {
        return "差异较大（共 " + lineCount + " 行），点击展开";
    }
}
