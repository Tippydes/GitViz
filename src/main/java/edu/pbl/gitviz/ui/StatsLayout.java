package edu.pbl.gitviz.ui;

/**
 * P4 贡献统计的紧凑断点判据（{@code ui-design-spec.md} §7.2）。
 *
 * <p>判据是**视口宽度扣掉页面内边距**后的内容宽度，与 P3 判控件自身宽度不是同一把尺子：
 * 960×640 窗口的内容区约 790、视口约 776，减去左右各 16 后只剩 744，KPI 必须转 2×2、
 * 图表必须单列；默认 1280 窗口则是 4 列 KPI 加两列图表。
 *
 * <p>放在纯 Java 类里而不是 {@code StatsView} 的静态方法里，是因为 {@code StatsView} 继承
 * {@code ScrollPane}（即 {@code Control}）：在无图形环境的测试里加载它就会触发 Toolkit
 * 初始化，断点逻辑也跟着变得没法单测。
 */
final class StatsLayout {

    /** 页面根节点的左右内边距（{@code ui-design-spec.md} §4.2 的 16px 档）。 */
    static final double PAGE_PADDING = 16;

    /** KPI 卡片从 4 列改 2×2 的内容宽度阈值。 */
    static final double CARDS_WIDE_MIN_WIDTH = 760;

    /** 图表网格从两列改单列的内容宽度阈值。 */
    static final double CHARTS_WIDE_MIN_WIDTH = 860;

    private StatsLayout() {
    }

    /** 视口宽度扣掉左右内边距后，卡片网格真正可用的宽度；尚未布局时返回 0。 */
    static double contentWidth(double viewportWidth) {
        if (viewportWidth <= 0) {
            return 0;
        }
        return Math.max(0, viewportWidth - 2 * PAGE_PADDING);
    }

    /** KPI 卡片是否需要转 2×2。 */
    static boolean compactCards(double contentWidth) {
        return contentWidth > 0 && contentWidth < CARDS_WIDE_MIN_WIDTH;
    }

    /** 图表网格是否需要转单列。 */
    static boolean compactCharts(double contentWidth) {
        return contentWidth > 0 && contentWidth < CHARTS_WIDE_MIN_WIDTH;
    }
}
