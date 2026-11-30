package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.AuthorTime;
import edu.pbl.gitviz.model.CommitRecord;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommitFilterTest {

    private static final TimeDisplay DISPLAY = TimeDisplay.defaults();

    private static final String LI = "li@example.com";
    private static final String ZHANG = "zhang@example.com";

    @Test
    void authorsAreCombinedWithOrAndOtherConditionsWithAnd() {
        CommitRecord liFix = commit("a000000000000000000000000000000000000001", "修复登录", "李同学", LI,
                "2026-11-01T10:00:00+08:00");
        CommitRecord zhangFix = commit("b000000000000000000000000000000000000002", "修复登录", "张同学", ZHANG,
                "2026-11-01T11:00:00+08:00");
        CommitRecord zhangDocs = commit("c000000000000000000000000000000000000003", "补充文档", "张同学", ZHANG,
                "2026-11-01T12:00:00+08:00");

        List<CommitRecord> bothAuthors = CommitFilter.matching(
                List.of(liFix, zhangFix, zhangDocs),
                new FilterCriteria(Set.of(LI, ZHANG), null, null, false, ""), DISPLAY);
        assertEquals(List.of(liFix, zhangFix, zhangDocs), bothAuthors, "作者多选时是“或”");

        List<CommitRecord> liOnly = CommitFilter.matching(
                List.of(liFix, zhangFix, zhangDocs),
                new FilterCriteria(Set.of(LI), null, null, false, ""), DISPLAY);
        assertEquals(List.of(liFix), liOnly);

        List<CommitRecord> zhangAndKeyword = CommitFilter.matching(
                List.of(liFix, zhangFix, zhangDocs),
                new FilterCriteria(Set.of(LI, ZHANG), null, null, false, "登录"), DISPLAY);
        assertEquals(List.of(liFix, zhangFix), zhangAndKeyword, "作者与关键词之间是“且”");
    }

    @Test
    void authorEmailsAreComparedIgnoringCase() {
        CommitRecord upperCase = commit("a000000000000000000000000000000000000001", "提交", "李同学",
                "Li@Example.COM", "2026-11-01T10:00:00+08:00");

        List<CommitRecord> result = CommitFilter.matching(List.of(upperCase),
                new FilterCriteria(Set.of(LI), null, null, false, ""), DISPLAY);

        assertEquals(1, result.size(), "邮箱大小写不同仍是同一位作者");
    }

    @Test
    void bothEndsOfTheDateRangeAreIncluded() {
        CommitRecord atStartMidnight = commit("a000000000000000000000000000000000000001", "起始", "李同学", LI,
                "2026-11-01T00:00:00+08:00");
        CommitRecord atEndLastSecond = commit("b000000000000000000000000000000000000002", "结束", "李同学", LI,
                "2026-11-03T23:59:59+08:00");
        CommitRecord dayAfter = commit("c000000000000000000000000000000000000003", "多一天", "李同学", LI,
                "2026-11-04T00:00:00+08:00");

        List<CommitRecord> result = CommitFilter.matching(List.of(atStartMidnight, atEndLastSecond, dayAfter),
                new FilterCriteria(Set.of(), LocalDate.parse("2026-11-01"), LocalDate.parse("2026-11-03"),
                        false, ""), DISPLAY);

        assertEquals(List.of(atStartMidnight, atEndLastSecond), result);
    }

    @Test
    void commitsWithUnknownTimeAreOnlyExcludedWhenADateRangeIsSet() {
        CommitRecord unknown = commit("a000000000000000000000000000000000000001", "1969 年的提交", "李同学", LI, null);

        assertEquals(1, CommitFilter.matching(List.of(unknown), FilterCriteria.all(), DISPLAY).size(),
                "不限日期时，时间未知的提交照常显示");
        assertEquals(0, CommitFilter.matching(List.of(unknown),
                        new FilterCriteria(Set.of(), LocalDate.parse("2026-11-01"), null, false, ""), DISPLAY).size(),
                "有日期范围时，没有日期的提交不参与筛选");
    }

    @Test
    void mergeCommitsAreHiddenUnlessTheBoxIsChecked() {
        CommitRecord merge = commit("a000000000000000000000000000000000000001", "合并分支", "李同学", LI,
                "2026-11-01T10:00:00+08:00", 2);
        CommitRecord normal = commit("b000000000000000000000000000000000000002", "普通提交", "李同学", LI,
                "2026-11-01T11:00:00+08:00");

        assertEquals(List.of(normal), CommitFilter.matching(List.of(merge, normal), FilterCriteria.all(), DISPLAY));
        assertEquals(List.of(merge, normal), CommitFilter.matching(List.of(merge, normal),
                new FilterCriteria(Set.of(), null, null, true, ""), DISPLAY));
    }

    @Test
    void keywordMatchesSubjectIgnoringCase() {
        CommitRecord commit = commit("a000000000000000000000000000000000000001", "Fix Login Page", "李同学", LI,
                "2026-11-01T10:00:00+08:00");

        assertEquals(1, CommitFilter.matching(List.of(commit),
                new FilterCriteria(Set.of(), null, null, false, "LOGIN"), DISPLAY).size());
        assertEquals(0, CommitFilter.matching(List.of(commit),
                new FilterCriteria(Set.of(), null, null, false, "注册"), DISPLAY).size());
    }

    @Test
    void fourHexDigitsMatchTheHashPrefixButThreeDoNot() {
        CommitRecord commit = commit("abc1234e0000000000000000000000000000beef", "修复登录", "李同学", LI,
                "2026-11-01T10:00:00+08:00");

        assertEquals(1, CommitFilter.matching(List.of(commit),
                new FilterCriteria(Set.of(), null, null, false, "abc1"), DISPLAY).size(),
                "4 位十六进制按哈希前缀匹配");
        assertEquals(0, CommitFilter.matching(List.of(commit),
                new FilterCriteria(Set.of(), null, null, false, "abc"), DISPLAY).size(),
                "3 位太容易与普通单词撞上，不当成哈希前缀");
        assertEquals(1, CommitFilter.matching(List.of(commit),
                new FilterCriteria(Set.of(), null, null, false, "ABC1"), DISPLAY).size(),
                "哈希前缀也不区分大小写");
    }

    @Test
    void filteringTenThousandCommitsTakesMilliseconds() {
        List<CommitRecord> commits = IntStream.range(0, 10_000)
                .mapToObj(i -> commit(String.format("%040x", i + 1), i % 3 == 0 ? "修复登录" : "补充文档",
                        "作者" + (i % 50), "author" + (i % 50) + "@example.com",
                        "2026-11-01T10:00:00+08:00"))
                .collect(Collectors.toList());
        FilterCriteria criteria = new FilterCriteria(Set.of("author7@example.com"), LocalDate.parse("2026-10-01"),
                LocalDate.parse("2026-11-30"), false, "登录");

        // 预热一次，避免把类加载和 JIT 的时间算进来
        CommitFilter.matching(commits, criteria, DISPLAY);
        long startedAt = System.nanoTime();
        List<CommitRecord> result = CommitFilter.matching(commits, criteria, DISPLAY);
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000;

        assertTrue(elapsedMillis < 100, "一万条提交应在毫秒级完成，实际 " + elapsedMillis + " ms");
        assertTrue(result.size() < commits.size(), "这里应当筛掉大部分提交，否则说明条件没生效");
    }

    private static CommitRecord commit(String hash, String subject, String name, String email, String isoTime) {
        return commit(hash, subject, name, email, isoTime, 1);
    }

    private static CommitRecord commit(String hash, String subject, String name, String email, String isoTime,
                                       int parentCount) {
        List<String> parents = IntStream.range(0, parentCount)
                .mapToObj(i -> String.format("%040x", 999_000 + i))
                .toList();
        return new CommitRecord(hash, parents, name, email, authorTime(isoTime), subject, List.of());
    }

    private static Optional<AuthorTime> authorTime(String isoTime) {
        if (isoTime == null) {
            return Optional.empty();
        }
        OffsetDateTime time = OffsetDateTime.parse(isoTime);
        return Optional.of(new AuthorTime(time.toEpochSecond(), time.getOffset().getTotalSeconds() / 60));
    }
}
