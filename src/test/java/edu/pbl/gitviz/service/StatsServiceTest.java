package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.ChangeType;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.FileChange;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static edu.pbl.gitviz.service.TestCommits.authorTime;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatsServiceTest {

    private static final TimeDisplay DISPLAY = TimeDisplay.defaults();

    @Test
    void mergeCommitsAreExcludedFromLineAndFileStatsWhenIncludedInCommitCount() {
        CommitRecord normal = commitWithChanges(1, "张同学", "Zhang@Example.com", "2026-11-01T10:00:00+08:00", 1,
                List.of(
                        new FileChange("src/App.java", null, ChangeType.M, 12, 3, false),
                        new FileChange("assets/logo.png", null, ChangeType.A, 0, 0, true)));
        CommitRecord merge = commitWithChanges(2, "张同学", "zhang@example.com", "2026-11-01T11:00:00+08:00", 2,
                List.of(
                        new FileChange("src/Merged.java", null, ChangeType.M, 100, 50, false),
                        new FileChange("assets/banner.png", null, ChangeType.A, 0, 0, true)));

        StatsService.Report withoutMerges = StatsService.summarize(
                List.of(normal), FilterCriteria.all(), DISPLAY);
        assertEquals(1, withoutMerges.totalCommits());
        assertEquals(1, withoutMerges.authorCount());
        assertEquals(12, withoutMerges.totalAdditions());
        assertEquals(3, withoutMerges.totalDeletions());
        assertEquals(2, withoutMerges.totalFilesChanged());
        assertEquals(1, withoutMerges.binaryFilesChanged());

        FilterCriteria includeMerges = new FilterCriteria(Set.of(), null, null, true, "");
        StatsService.Report withMerges = StatsService.summarize(
                List.of(merge, normal), includeMerges, DISPLAY);
        assertEquals(2, withMerges.totalCommits());
        assertEquals(1, withMerges.mergeCommits());
        assertEquals(1, withMerges.authorCount());
        assertEquals(12, withMerges.totalAdditions(), "合并提交不计入新增行数");
        assertEquals(3, withMerges.totalDeletions(), "合并提交不计入删除行数");
        assertEquals(2, withMerges.totalFilesChanged(), "合并提交不计入变更文件数");
        assertEquals(1, withMerges.binaryFilesChanged(), "合并提交不计入二进制文件数");
        assertEquals(LocalDate.parse("2026-11-01"), withMerges.spanStart());
        assertEquals(LocalDate.parse("2026-11-01"), withMerges.spanEnd());
        assertEquals(1, withMerges.spanDays());
        assertEquals(1, withMerges.activeDays());
    }

    @Test
    void authorsMergeByLowercaseEmailAndUseLatestCommitDisplayName() {
        CommitRecord older = commit(1, "旧名字", "Alice@Example.com", "2026-10-01T10:00:00+08:00");
        CommitRecord newer = commit(2, "新名字", "alice@example.com", "2026-11-01T10:00:00+08:00");
        CommitRecord blankName = commit(3, "   ", "bob@example.com", "2026-11-01T12:00:00+08:00");

        // 即使输入顺序不是最新在前，也应取时间更晚的显示名
        StatsService.Report report = StatsService.summarize(
                List.of(older, newer, blankName), FilterCriteria.all(), DISPLAY);

        assertEquals(2, report.authorCount());
        assertEquals(2, report.authorBars().size());
        StatsService.AuthorBar alice = report.authorBars().get(0);
        assertEquals("新名字", alice.displayName());
        assertEquals("新名字", alice.label());
        assertEquals("alice@example.com", alice.email());
        assertEquals(2, alice.commitCount());
        assertEquals(200.0 / 3.0, alice.sharePercent(), 0.001);

        StatsService.AuthorBar bob = report.authorBars().get(1);
        assertEquals("bob@example.com", bob.displayName());
        assertEquals(1, bob.commitCount());
    }

    @Test
    void tenAuthorsDoNotProduceOtherBucketWhileElevenPlusMergeAndSortDescending() {
        List<CommitRecord> tenAuthorCommits = new ArrayList<>();
        int seq = 1;
        for (int i = 0; i < 10; i++) {
            for (int c = 0; c < 10 - i; c++) {
                tenAuthorCommits.add(commit(seq++, "作者" + i, "u" + i + "@example.com", "2026-11-01T10:00:00+08:00"));
            }
        }
        StatsService.Report exactTen = StatsService.summarize(tenAuthorCommits, FilterCriteria.all(), DISPLAY);
        assertEquals(10, exactTen.authorCount());
        assertEquals(10, exactTen.authorBars().size());
        assertTrue(exactTen.authorBars().stream().noneMatch(StatsService.AuthorBar::other));

        // 第 11~15 名每人 2 次提交，合并后“其他”共 10 次，高于第 2~10 名（9..2 次）但不超过第 1 名（15 次）
        List<CommitRecord> fifteenAuthorCommits = new ArrayList<>();
        for (int c = 0; c < 15; c++) {
            fifteenAuthorCommits.add(commit(seq++, "头号作者", "top@example.com", "2026-11-01T10:00:00+08:00"));
        }
        for (int i = 1; i < 10; i++) {
            int count = 10 - i; // 9, 8, ..., 1
            for (int c = 0; c < count; c++) {
                fifteenAuthorCommits.add(commit(seq++, "作者" + i, "u" + i + "@example.com", "2026-11-01T10:00:00+08:00"));
            }
        }
        // 但保证第 10 名至少 >= 2 次以便第 11~15 名不超过第 10 名时排在 10 名外：
        // 这里让前 10 名依次为 15, 9, 8, 7, 6, 5, 4, 3, 2, 2；11~15 名各 2 次（合计 10 次）
        fifteenAuthorCommits.add(commit(seq++, "作者9", "u9@example.com", "2026-11-01T10:00:00+08:00"));
        for (int i = 10; i < 15; i++) {
            for (int c = 0; c < 2; c++) {
                fifteenAuthorCommits.add(commit(seq++, "尾部" + i, "tail" + i + "@example.com", "2026-11-01T10:00:00+08:00"));
            }
        }

        StatsService.Report fifteen = StatsService.summarize(fifteenAuthorCommits, FilterCriteria.all(), DISPLAY);
        assertEquals(15, fifteen.authorCount());
        assertEquals(11, fifteen.authorBars().size());

        // 排序后应为：头号作者(15) -> 其他(10) -> 作者1(9) -> ... -> 作者9(2)
        StatsService.AuthorBar first = fifteen.authorBars().get(0);
        StatsService.AuthorBar second = fifteen.authorBars().get(1);
        StatsService.AuthorBar third = fifteen.authorBars().get(2);
        assertFalse(first.other());
        assertEquals("头号作者", first.label());
        assertEquals(15, first.commitCount());

        assertTrue(second.other(), "“其他”按合并后的总提交数参与降序排列");
        assertEquals("其他", second.label());
        assertNull(second.email());
        assertEquals(10, second.commitCount());
        assertEquals(5, second.mergedAuthorCount());

        assertFalse(third.other());
        assertEquals("作者1", third.label());
        assertEquals(9, third.commitCount());
    }

    @Test
    void duplicateDisplayNamesAreDisambiguatedWithEmailPrefixOrFullEmail() {
        List<CommitRecord> commits = new ArrayList<>();
        int seq = 1;
        // 两位同名但邮箱前缀不同（各 2 次确保进前 10）
        for (int c = 0; c < 2; c++) {
            commits.add(commit(seq++, "张同学", "alice@x.com", "2026-11-01T10:00:00+08:00"));
            commits.add(commit(seq++, "张同学", "bob@x.com", "2026-11-01T10:00:00+08:00"));
            // 两位同名且邮箱前缀也相同（zhang@...）
            commits.add(commit(seq++, "李同学", "zhang@a.com", "2026-11-01T10:00:00+08:00"));
            commits.add(commit(seq++, "李同学", "zhang@b.com", "2026-11-01T10:00:00+08:00"));
        }
        // 真实作者恰好叫“其他”，且存在第 11 位作者触发“其他”合并项
        for (int c = 0; c < 3; c++) {
            commits.add(commit(seq++, "其他", "literal@example.com", "2026-11-01T10:00:00+08:00"));
        }
        for (int i = 0; i < 7; i++) {
            commits.add(commit(seq++, "普通" + i, "normal" + i + "@example.com", "2026-11-01T10:00:00+08:00"));
        }

        StatsService.Report report = StatsService.summarize(commits, FilterCriteria.all(), DISPLAY);
        assertEquals(12, report.authorCount());
        assertEquals(11, report.authorBars().size());

        Set<String> labels = new HashSet<>();
        for (StatsService.AuthorBar bar : report.authorBars()) {
            assertTrue(labels.add(bar.label()), "柱状图类目标签不能重复: " + bar.label());
        }
        assertTrue(labels.contains("张同学 (alice)"));
        assertTrue(labels.contains("张同学 (bob)"));
        assertTrue(labels.contains("李同学 (zhang@a.com)"));
        assertTrue(labels.contains("李同学 (zhang@b.com)"));
        assertTrue(labels.contains("其他 (literal)"));
        assertTrue(labels.contains("其他"));
    }

    @Test
    void spanUsesFilterBoundsFirstAndFallsBackToCommitDatesAndHandlesUnknownTime() {
        StatsService.Report emptyAll = StatsService.summarize(List.of(), FilterCriteria.all(), DISPLAY);
        assertTrue(emptyAll.isEmpty());
        assertNull(emptyAll.spanStart());
        assertNull(emptyAll.spanEnd());
        assertEquals(0, emptyAll.spanDays());
        assertEquals(0, emptyAll.activeDays());
        assertEquals(TimeGranularity.DAY, emptyAll.recommendedGranularity());

        FilterCriteria fourteenDays = new FilterCriteria(Set.of(),
                LocalDate.parse("2026-11-01"), LocalDate.parse("2026-11-14"), false, "");
        StatsService.Report emptyBounded = StatsService.summarize(List.of(), fourteenDays, DISPLAY);
        assertEquals(LocalDate.parse("2026-11-01"), emptyBounded.spanStart());
        assertEquals(LocalDate.parse("2026-11-14"), emptyBounded.spanEnd());
        assertEquals(14, emptyBounded.spanDays());
        assertEquals(0, emptyBounded.activeDays());
        assertEquals(TimeGranularity.DAY, emptyBounded.recommendedGranularity());

        // 单边自定义：from = 2026-11-01, to = null，实际最大提交日为 2026-11-15（含首尾 15 天 -> 按周）
        CommitRecord c1 = commit(1, "张同学", "zhang@example.com", "2026-11-05T10:00:00+08:00");
        CommitRecord c2 = commit(2, "张同学", "zhang@example.com", "2026-11-15T10:00:00+08:00");
        FilterCriteria openEnd = new FilterCriteria(Set.of(), LocalDate.parse("2026-11-01"), null, false, "");
        StatsService.Report openEndReport = StatsService.summarize(List.of(c2, c1), openEnd, DISPLAY);
        assertEquals(LocalDate.parse("2026-11-01"), openEndReport.spanStart());
        assertEquals(LocalDate.parse("2026-11-15"), openEndReport.spanEnd());
        assertEquals(15, openEndReport.spanDays());
        assertEquals(2, openEndReport.activeDays());
        assertEquals(TimeGranularity.WEEK, openEndReport.recommendedGranularity());

        // 时间未知（1970 以前）的提交计入总数与作者，不计入日期跨度与活跃天数
        CommitRecord unknownTime = commit(3, "张同学", "zhang@example.com", null);
        StatsService.Report unknownOnly = StatsService.summarize(List.of(unknownTime), FilterCriteria.all(), DISPLAY);
        assertEquals(1, unknownOnly.totalCommits());
        assertEquals(1, unknownOnly.authorCount());
        assertNull(unknownOnly.spanStart());
        assertNull(unknownOnly.spanEnd());
        assertEquals(0, unknownOnly.spanDays());
        assertEquals(0, unknownOnly.activeDays());
    }

    private static CommitRecord commit(int seq, String authorName, String email, String isoTime) {
        return commitWithChanges(seq, authorName, email, isoTime, 1, List.of());
    }

    private static CommitRecord commitWithChanges(int seq, String authorName, String email, String isoTime,
                                                int parentCount, List<FileChange> changes) {
        String hash = String.format("%040x", seq);
        List<String> parents = java.util.stream.IntStream.range(0, parentCount)
                .mapToObj(i -> String.format("%040x", 900_000 + i))
                .toList();
        return new CommitRecord(hash, parents, authorName, email, authorTime(isoTime), "提交 " + seq, changes);
    }
}
