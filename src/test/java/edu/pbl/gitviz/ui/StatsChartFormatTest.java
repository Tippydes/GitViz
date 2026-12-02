package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.service.StatsService;
import edu.pbl.gitviz.service.TimeGranularity;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatsChartFormatTest {

    @Test
    void formatsNumbersPercentagesAndFileChangeSummary() {
        assertEquals("0", StatsChartFormat.formatInteger(0));
        assertEquals("3,412", StatsChartFormat.formatInteger(3412));
        assertEquals("35.7%", StatsChartFormat.formatPercent(35.74));
        assertEquals("涉及 12 个变更文件", StatsChartFormat.formatFileChanges(12, 0));
        assertEquals("涉及 12 个变更文件（含 3 个二进制）", StatsChartFormat.formatFileChanges(12, 3));
    }

    @Test
    void computesIntegerYAxisScaleWithHeadroomForBarLabels() {
        StatsChartFormat.AxisScale zero = StatsChartFormat.niceYAxis(0);
        assertEquals(4.0, zero.upperBound());
        assertEquals(1.0, zero.tickUnit());

        StatsChartFormat.AxisScale fifteen = StatsChartFormat.niceYAxis(15);
        assertTrue(fifteen.upperBound() >= 18.0, "柱顶数字需要留出上方空间");
        assertEquals(0.0, fifteen.upperBound() % fifteen.tickUnit());
        assertEquals(0.0, fifteen.tickUnit() % 1.0);

        StatsChartFormat.AxisScale large = StatsChartFormat.niceYAxis(1250);
        assertTrue(large.upperBound() >= 1250 * 1.15);
        assertEquals(0.0, large.upperBound() % large.tickUnit());
        assertEquals(0.0, large.tickUnit() % 1.0);
    }

    @Test
    void formatsAxisAndTooltipLabelsForDayWeekAndMonth() {
        LocalDate monday = LocalDate.parse("2026-10-26");
        assertEquals("10/26", StatsChartFormat.formatAxisLabel(TimeGranularity.DAY, monday, false));
        assertEquals("26/10/26", StatsChartFormat.formatAxisLabel(TimeGranularity.DAY, monday, true));
        assertEquals("10/26 周", StatsChartFormat.formatAxisLabel(TimeGranularity.WEEK, monday, false));
        assertEquals("26/10/26 周", StatsChartFormat.formatAxisLabel(TimeGranularity.WEEK, monday, true));
        assertEquals("2026-10", StatsChartFormat.formatAxisLabel(TimeGranularity.MONTH, monday, false));

        assertEquals("2026-10-26：4 次提交",
                StatsChartFormat.formatBucketTooltip(TimeGranularity.DAY, new StatsService.TimeBucket(monday, 4)));
        assertEquals("2026-10-26 周（10/26 ~ 11/01）：9 次提交",
                StatsChartFormat.formatBucketTooltip(TimeGranularity.WEEK, new StatsService.TimeBucket(monday, 9)));
        assertEquals("2026-10：12 次提交",
                StatsChartFormat.formatBucketTooltip(TimeGranularity.MONTH, new StatsService.TimeBucket(monday, 12)));
    }

    @Test
    void dilutesAxisLabelStrideWhenManyBuckets() {
        assertEquals(1, StatsChartFormat.tickLabelStride(5));
        assertEquals(1, StatsChartFormat.tickLabelStride(12));
        assertTrue(StatsChartFormat.tickLabelStride(31) >= 3);
    }

    @Test
    void formatsAuthorBarTooltipsForNormalDisambiguatedEmptyEmailAndOther() {
        assertEquals("张同学：12 次（40.0%）", StatsChartFormat.formatAuthorTooltip(
                new StatsService.AuthorBar("张同学", "张同学", "zhang@x.com", 12, 40.0, false, 1)));
        assertEquals("张同学 <alice@x.com>：6 次（20.0%）", StatsChartFormat.formatAuthorTooltip(
                new StatsService.AuthorBar("张同学 (alice)", "张同学", "alice@x.com", 6, 20.0, false, 1)));
        assertEquals("其他 (无邮箱)：3 次（10.0%）", StatsChartFormat.formatAuthorTooltip(
                new StatsService.AuthorBar("其他 (无邮箱)", "其他", "", 3, 10.0, false, 1)));
        assertEquals("其他（合并 5 位作者）：10 次（33.3%）", StatsChartFormat.formatAuthorTooltip(
                new StatsService.AuthorBar("其他", "其他", null, 10, 33.33, true, 5)));
    }
}
