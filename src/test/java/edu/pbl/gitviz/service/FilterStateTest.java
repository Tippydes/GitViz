package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.AuthorTime;
import edu.pbl.gitviz.model.CommitRecord;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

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
    void customRangeWithSwappedBoundsIsReadAsTheUserIntended() {
        // 用户通常先改结束日再改起始日，中途会出现 start > end；此时应理解为同一段范围，而不是空结果
        FilterState state = new FilterState();
        state.dateRangeProperty().set(DateRange.CUSTOM);
        state.startDateProperty().set(LocalDate.parse("2026-09-30"));
        state.endDateProperty().set(LocalDate.parse("2026-09-01"));

        FilterCriteria criteria = state.criteria(TODAY);

        assertEquals(LocalDate.parse("2026-09-01"), criteria.from());
        assertEquals(LocalDate.parse("2026-09-30"), criteria.to());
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
    void authorSummariesMergeEmailsIgnoringCaseAndKeepTheMostRecentName() {
        // 列表已按作者时间倒序：第一条是新名字
        List<CommitRecord> commits = List.of(
                commit("a000000000000000000000000000000000000001", "新名字", "提交", "Li@Example.com",
                        "2026-11-02T10:00:00+08:00"),
                commit("b000000000000000000000000000000000000002", "旧名字", "提交", "li@example.com",
                        "2026-11-01T10:00:00+08:00"),
                commit("c000000000000000000000000000000000000003", "张同学", "提交", "zhang@example.com",
                        "2026-11-01T09:00:00+08:00"));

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
                commit("a000000000000000000000000000000000000001", "甲", "一", "a@example.com",
                        "2026-11-02T10:00:00+08:00"),
                commit("b000000000000000000000000000000000000002", "乙", "二", "b@example.com",
                        "2026-11-02T09:00:00+08:00"),
                commit("c000000000000000000000000000000000000003", "乙", "三", "b@example.com",
                        "2026-11-02T08:00:00+08:00"));

        List<Authors.Summary> summaries = Authors.summarize(commits);

        assertEquals("b@example.com", summaries.get(0).email(), "提交多的排在前面");
        assertEquals("a@example.com", summaries.get(1).email());
    }

    private static CommitRecord commit(String hash, String authorName, String subject, String email, String isoTime) {
        OffsetDateTime time = OffsetDateTime.parse(isoTime);
        AuthorTime authorTime = new AuthorTime(time.toEpochSecond(), time.getOffset().getTotalSeconds() / 60);
        return new CommitRecord(hash, List.of(String.format("%040x", 999_001)), authorName, email,
                Optional.of(authorTime), subject, List.of());
    }
}
