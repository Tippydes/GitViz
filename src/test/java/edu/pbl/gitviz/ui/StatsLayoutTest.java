package edu.pbl.gitviz.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P4 紧凑断点（{@code ui-design-spec.md} §7.2）。
 *
 * <p>判据是视口宽度扣掉页面内边距后的内容宽度：960×640 窗口的内容区约 790、视口约 776，
 * 减去左右各 16 后只剩 744，必须落进"KPI 2×2 + 图表单列"；默认 1280 窗口下则是 4 列 KPI
 * 加两列图表。
 */
class StatsLayoutTest {

    @Test
    void contentWidthRemovesThePagePaddingOnBothSides() {
        assertEquals(0, StatsLayout.contentWidth(0), 0.001, "尚未布局时不给宽度");
        assertEquals(0, StatsLayout.contentWidth(10), 0.001, "比内边距还窄时不能返回负数");
        assertEquals(758, StatsLayout.contentWidth(790), 0.001);
    }

    @Test
    void defaultWindowKeepsFourKpiColumnsAndTwoChartColumns() {
        double contentWidth = StatsLayout.contentWidth(1280 - 170);
        assertFalse(StatsLayout.compactCards(contentWidth), "1280×800 下 KPI 保持 4 列");
        assertFalse(StatsLayout.compactCharts(contentWidth), "1280×800 下图表保持两列");
    }

    @Test
    void minimumWindowFallsBackToTwoByTwoKpiAndSingleColumnCharts() {
        double contentWidth = StatsLayout.contentWidth(960 - 170);
        assertTrue(StatsLayout.compactCards(contentWidth), "960×640 下 KPI 必须转 2×2");
        assertTrue(StatsLayout.compactCharts(contentWidth), "960×640 下图表必须单列堆叠");
    }

    @Test
    void thresholdsIncludeTheirOwnBoundary() {
        assertFalse(StatsLayout.compactCards(760), "760 本身仍属 4 列档");
        assertTrue(StatsLayout.compactCards(759.9));
        assertFalse(StatsLayout.compactCharts(860), "860 本身仍属两列档");
        assertTrue(StatsLayout.compactCharts(859.9));
    }
}
