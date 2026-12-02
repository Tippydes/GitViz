package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.AuthorTime;
import edu.pbl.gitviz.service.StatsService;
import edu.pbl.gitviz.service.TimeGranularity;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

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
                new StatsService.AuthorBar("张同学", "张同学", "zhang@x.com", 12, 40.0, false, 1, 0, 0)));
        assertEquals("张同学 <alice@x.com>：6 次（20.0%）", StatsChartFormat.formatAuthorTooltip(
                new StatsService.AuthorBar("张同学 (alice)", "张同学", "alice@x.com", 6, 20.0, false, 1, 0, 0)));
        assertEquals("其他 (无邮箱)：3 次（10.0%）", StatsChartFormat.formatAuthorTooltip(
                new StatsService.AuthorBar("其他 (无邮箱)", "其他", "", 3, 10.0, false, 1, 0, 0)));
        assertEquals("其他（合并 5 位作者）：10 次（33.3%）", StatsChartFormat.formatAuthorTooltip(
                new StatsService.AuthorBar("其他", "其他", null, 10, 33.33, true, 5, 0, 0)));
    }

    @Test
    void formatsStackedBarAndAuthorDetailTooltipsWithDrilldownHints() {
        StatsService.AuthorBar normal = new StatsService.AuthorBar(
                "张同学", "张同学", "zhang@x.com", 15, 35.7, false, 1, 1486, 402);
        StatsService.AuthorBar disambiguated = new StatsService.AuthorBar(
                "李同学 (alice)", "李同学", "alice@x.com", 6, 20.0, false, 1, 100, 20);
        StatsService.AuthorBar other = new StatsService.AuthorBar(
                "其他", "其他", null, 10, 25.0, true, 4, 300, 50);

        assertEquals("张同学：15 次（35.7%）\n单击 → 查看其提交列表",
                StatsChartFormat.formatCommitBarTooltip(normal));
        assertEquals("其他（合并 4 位作者）：10 次（25.0%）",
                StatsChartFormat.formatCommitBarTooltip(other));

        assertEquals("张同学：+1,486 / −402（合计 1,888 行）\n单击 → 查看其提交列表",
                StatsChartFormat.formatStackedLinesTooltip(normal));
        assertEquals("李同学 <alice@x.com>：+100 / −20（合计 120 行）\n单击 → 查看其提交列表",
                StatsChartFormat.formatStackedLinesTooltip(disambiguated));
        assertEquals("其他（合并 4 位作者）：+300 / −50（合计 350 行）",
                StatsChartFormat.formatStackedLinesTooltip(other));

        StatsService.AuthorDetail detailWithEmail = new StatsService.AuthorDetail(
                "李同学 (alice)", "李同学", "alice@x.com", 6, 20.0, 100, 20, Optional.empty());
        StatsService.AuthorDetail detailNoEmail = new StatsService.AuthorDetail(
                "匿名", "匿名", "", 1, 5.0, 10, 0, Optional.empty());
        assertEquals("李同学 <alice@x.com>", StatsChartFormat.formatAuthorDetailTooltip(detailWithEmail));
        assertEquals("匿名", StatsChartFormat.formatAuthorDetailTooltip(detailNoEmail));
    }

    @Test
    void compareAuthorTimeKeepsUnknownLastInBothAscendingAndDescendingOrder() {
        Optional<AuthorTime> earlier = Optional.of(new AuthorTime(1_700_000_000L, 480));
        Optional<AuthorTime> later = Optional.of(new AuthorTime(1_700_100_000L, 480));
        Optional<AuthorTime> unknown = Optional.empty();

        List<Optional<AuthorTime>> asc = new ArrayList<>(List.of(unknown, later, earlier));
        asc.sort((a, b) -> StatsChartFormat.compareAuthorTimeUnknownLast(a, b, false));
        assertEquals(List.of(earlier, later, unknown), asc, "升序时时间未知排在最后");

        List<Optional<AuthorTime>> desc = new ArrayList<>(List.of(unknown, earlier, later));
        desc.sort((a, b) -> StatsChartFormat.compareAuthorTimeUnknownLast(a, b, true));
        assertEquals(List.of(later, earlier, unknown), desc, "降序时时间未知仍然排在最后");

        assertEquals(0, StatsChartFormat.compareAuthorTimeUnknownLast(unknown, unknown, false));
        assertEquals(0, StatsChartFormat.compareAuthorTimeUnknownLast(unknown, unknown, true));
    }

    @Test
    void drilldownEmailReturnsEmptyForOtherAndEmailForRealAuthors() {
        StatsService.AuthorBar real = new StatsService.AuthorBar(
                "张同学", "张同学", "zhang@x.com", 5, 50.0, false, 1, 10, 2);
        StatsService.AuthorBar emptyEmail = new StatsService.AuthorBar(
                "匿名", "匿名", "", 2, 20.0, false, 1, 4, 1);
        StatsService.AuthorBar other = new StatsService.AuthorBar(
                "其他", "其他", null, 3, 30.0, true, 3, 8, 2);

        assertEquals(Optional.of("zhang@x.com"), StatsChartFormat.drilldownEmail(real));
        assertEquals(Optional.of(""), StatsChartFormat.drilldownEmail(emptyEmail));
        assertEquals(Optional.empty(), StatsChartFormat.drilldownEmail(other), "“其他”柱不可点击下钻");
    }
}
