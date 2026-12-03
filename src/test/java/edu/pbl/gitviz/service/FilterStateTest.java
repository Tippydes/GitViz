package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.CommitRecord;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static edu.pbl.gitviz.service.TestCommits.commit;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FilterStateTest {

    private static final LocalDate TODAY = LocalDate.parse("2026-11-02");

    @Test
    void relativeRangesAreRecalculatedFromTheInjectedToday() {
        FilterState state = new FilterState();

        state.dateRangeProperty().set(DateRange.LAST_30_DAYS);
        FilterCriteria criteria = state.criteria(TODAY);
        assertEquals(LocalDate.parse("2026-10-03"), criteria.from(), "与文档示例一致：2026-10-03 ~ 2026-11-02");
        assertEquals(TODAY, criteria.to());

        // 同一次筛选，隔一天再看：范围整体后移，而不是沿用当初的日期
        FilterCriteria tomorrow = state.criteria(TODAY.plusDays(1));
        assertEquals(LocalDate.parse("2026-10-04"), tomorrow.from());
        assertEquals(TODAY.plusDays(1), tomorrow.to());
    }

    @Test
    void allDoesNotRestrictAnyDate() {
        FilterCriteria criteria = new FilterState().criteria(TODAY);

        assertNull(criteria.from());
        assertNull(criteria.to());
        assertTrue(criteria.authorEmails().isEmpty());
        assertFalse(criteria.includeMerges());
        assertTrue(criteria.isAll());
    }

    @Test
    void customRangeUsesTheDatesTheUserPicked() {
        FilterState state = new FilterState();
        state.dateRangeProperty().set(DateRange.CUSTOM);
        state.startDateProperty().set(LocalDate.parse("2026-09-01"));
        state.endDateProperty().set(LocalDate.parse("2026-09-30"));

        FilterCriteria criteria = state.criteria(TODAY);

        assertEquals(LocalDate.parse("2026-09-01"), criteria.from());
        assertEquals(LocalDate.parse("2026-09-30"), criteria.to());
    }

    @Test
    void theOtherEndFollowsWhenTheUserCrossesTheDates() {
        FilterState state = new FilterState();
        state.dateRangeProperty().set(DateRange.CUSTOM);
        state.startDateProperty().set(LocalDate.parse("2026-09-01"));
        state.endDateProperty().set(LocalDate.parse("2026-09-30"));

        // 把起始日拖到结束日之后：结束日跟着走，界面显示的日期与实际筛选的范围始终一致（§3.4.4 表 12）
        state.startDateProperty().set(LocalDate.parse("2026-10-15"));

        assertEquals(LocalDate.parse("2026-10-15"), state.endDateProperty().get());
        FilterCriteria criteria = state.criteria(TODAY);
        assertEquals(LocalDate.parse("2026-10-15"), criteria.from());
        assertEquals(LocalDate.parse("2026-10-15"), criteria.to());

        // 反过来把结束日拖到起始日之前：起始日跟着走
        state.endDateProperty().set(LocalDate.parse("2026-08-01"));

        assertEquals(LocalDate.parse("2026-08-01"), state.startDateProperty().get());
        assertEquals(LocalDate.parse("2026-08-01"), state.criteria(TODAY).from());
    }

    @Test
    void resetRestoresEveryCondition() {
        FilterState state = new FilterState();
        state.authorEmails().add("li@example.com");
        state.dateRangeProperty().set(DateRange.LAST_7_DAYS);
        state.includeMergesProperty().set(true);
        state.keywordProperty().set("登录");

        state.reset();

        assertTrue(state.criteria(TODAY).isAll());
        assertEquals("", state.keywordProperty().get());
        assertEquals(DateRange.ALL, state.dateRangeProperty().get());
    }

    @Test
    void onlyAuthorReplacesTheAuthorConditionAndKeepsTheRest() {
        FilterState state = new FilterState();
        state.authorEmails().addAll(Set.of("li@example.com", "zhang@example.com"));
        state.includeMergesProperty().set(true);
        state.keywordProperty().set("登录");

        state.onlyAuthor("Zhang@Example.com");

        FilterCriteria criteria = state.criteria(TODAY);
        assertEquals(Set.of("zhang@example.com"), criteria.authorEmails(), "邮箱要转小写，右键出来的条件才能命中");
        assertTrue(criteria.includeMerges(), "其他条件保持不变");
        assertEquals("登录", criteria.keyword());
    }

    @Test
    void onlyAuthorPreservesCustomDatesAndSupportsEmptyEmail() {
        FilterState state = new FilterState();
        state.dateRangeProperty().set(DateRange.CUSTOM);
        state.startDateProperty().set(LocalDate.parse("2026-09-01"));
        state.endDateProperty().set(LocalDate.parse("2026-09-30"));
        state.includeMergesProperty().set(true);
        state.keywordProperty().set("feat");

        state.onlyAuthor("");

        FilterCriteria criteria = state.criteria(TODAY);
        assertEquals(Set.of(""), criteria.authorEmails(), "无邮箱作者也应能作为唯一作者条件");
        assertEquals(DateRange.CUSTOM, state.dateRangeProperty().get());
        assertEquals(LocalDate.parse("2026-09-01"), criteria.from());
        assertEquals(LocalDate.parse("2026-09-30"), criteria.to());
        assertTrue(criteria.includeMerges());
        assertEquals("feat", criteria.keyword());
    }

    @Test
    void theBindingRecomputesWhenAnyConditionChanges() {
        FilterState state = new FilterState();
        var binding = state.criteriaBinding(() -> TODAY);
        assertTrue(binding.get().isAll());

        state.keywordProperty().set("修复");
        assertEquals("修复", binding.get().keyword());

        state.authorEmails().add("li@example.com");
        assertEquals(Set.of("li@example.com"), binding.get().authorEmails());

        state.dateRangeProperty().set(DateRange.LAST_7_DAYS);
        assertEquals(TODAY.minusDays(7), binding.get().from());
    }

    @Test
    void isDefaultOnlyAcceptsTheAllRange() {
        FilterState state = new FilterState();
        assertTrue(state.isDefault(TODAY));

        // "自定义"但两端都空：换算出条件与"全部"完全一样，界面上的下拉框却停在"自定义"（#35）
        state.dateRangeProperty().set(DateRange.CUSTOM);
        assertTrue(state.criteria(TODAY).isAll(), "条件本身确实不限任何东西");
        assertFalse(state.isDefault(TODAY), "但用户动过时间范围，\"重置\"必须可点");

        // 只填了一端也算筛过
        state.startDateProperty().set(LocalDate.parse("2026-09-01"));
        assertFalse(state.isDefault(TODAY));

        state.reset();
        assertTrue(state.isDefault(TODAY));
    }

    @Test
    void invalidatingTheBindingRecomputesTheRelativeRangeWithTheNewToday() {
        FilterState state = new FilterState();
        state.dateRangeProperty().set(DateRange.LAST_7_DAYS);
        LocalDate[] today = {TODAY};
        var binding = state.criteriaBinding(() -> today[0]);
        assertEquals(LocalDate.parse("2026-10-26"), binding.get().from());

        // 换会话时 HistoryView 直接 invalidate：条件没变，但"今天"变了（跨过午夜后按 F5）
        today[0] = TODAY.plusDays(1);
        binding.invalidate();

        assertEquals(LocalDate.parse("2026-10-27"), binding.get().from());
        assertEquals(TODAY.plusDays(1), binding.get().to());
    }

    @Test
    void authorSummariesMergeEmailsIgnoringCaseAndKeepTheMostRecentName() {
        // 列表已按作者时间倒序：第一条是新名字
        List<CommitRecord> commits = List.of(
                commit("a000000000000000000000000000000000000001", "新名字", "Li@Example.com", "提交", "2026-11-02T10:00:00+08:00"),
                commit("b000000000000000000000000000000000000002", "旧名字", "li@example.com", "提交", "2026-11-01T10:00:00+08:00"),
                commit("c000000000000000000000000000000000000003", "张同学", "zhang@example.com", "提交", "2026-11-01T09:00:00+08:00"));

        List<Authors.Summary> summaries = Authors.summarize(commits);

        assertEquals(2, summaries.size(), "邮箱大小写不同仍是同一位作者");
        assertEquals("li@example.com", summaries.get(0).email());
        assertEquals("新名字", summaries.get(0).displayName(), "显示名取最近一次提交使用的名字");
        assertEquals(2, summaries.get(0).commitCount());
        assertEquals("zhang@example.com", summaries.get(1).email());
        assertEquals(1, summaries.get(1).commitCount());
    }

    @Test
    void authorsAreSortedByCommitCount() {
        List<CommitRecord> commits = List.of(
                commit("a000000000000000000000000000000000000001", "甲", "a@example.com", "一", "2026-11-02T10:00:00+08:00"),
                commit("b000000000000000000000000000000000000002", "乙", "b@example.com", "二", "2026-11-02T09:00:00+08:00"),
                commit("c000000000000000000000000000000000000003", "乙", "b@example.com", "三", "2026-11-02T08:00:00+08:00"));

        List<Authors.Summary> summaries = Authors.summarize(commits);

        assertEquals("b@example.com", summaries.get(0).email(), "提交多的排在前面");
        assertEquals("a@example.com", summaries.get(1).email());
    }

    @Test
    void snapshotCapturesCustomDatesAndRejectsMissingEndInValidation() {
        FilterState state = new FilterState();
        state.dateRangeProperty().set(DateRange.LAST_30_DAYS);
        state.authorEmails().add("Zhang@Example.com");
        state.keywordProperty().set("  fix  ");
        state.includeMergesProperty().set(true);

        FilterSnapshot relative = state.snapshot();
        assertNull(relative.validationProblem());
        assertNull(relative.dateFrom());
        assertNull(relative.dateTo());
        assertEquals("fix", relative.keyword());

        state.dateRangeProperty().set(DateRange.CUSTOM);
        state.startDateProperty().set(LocalDate.parse("2026-10-01"));
        FilterSnapshot missingEnd = state.snapshot();
        assertTrue(missingEnd.validationProblem().contains("起始和结束日期"));

        state.endDateProperty().set(LocalDate.parse("2026-10-15"));
        assertNull(state.snapshot().validationProblem());
    }
}
