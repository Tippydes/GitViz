package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.TimeZoneMode;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 时间线按日分组的逻辑测试（§2.2.2 ④、验收：跨时区提交按显示时区归到正确的日期组）。 */
class TimelineGroupsTest {

    private static final TimeDisplay COMMIT_ZONE = new TimeDisplay(
            TimeZoneMode.COMMIT, TimeDisplay.DEFAULT_PATTERN, ZoneId.of("Asia/Shanghai"));
    private static final TimeDisplay LOCAL_ZONE = new TimeDisplay(
            TimeZoneMode.LOCAL, TimeDisplay.DEFAULT_PATTERN, ZoneId.of("Asia/Shanghai"));

    @Test
    void groupsByCommitterTimezone() {
        // 同一时刻：提交者时区分别是 +08 与 −05；按提交者时区显示应落在 11-01 与 10-31 两天
        CommitRecord east = TestCommits.commit(
                hex(1), "张同学", "z@example.com", "东八区提交", "2026-11-01T01:00:00+08:00");
        CommitRecord west = TestCommits.commit(
                hex(2), "李同学", "l@example.com", "西五区提交", "2026-10-31T12:00:00-05:00");

        List<TimelineGroups.Group> groups = TimelineGroups.group(List.of(east, west), COMMIT_ZONE);

        assertEquals(2, groups.size());
        assertEquals(LocalDate.of(2026, 11, 1), groups.get(0).date());
        assertEquals(List.of(east), groups.get(0).commits());
        assertEquals(LocalDate.of(2026, 10, 31), groups.get(1).date());
        assertEquals(List.of(west), groups.get(1).commits());
    }

    @Test
    void groupsByLocalTimezoneWhenConfigured() {
        // 本机时区为 Asia/Shanghai：上面两个提交同为 2026-10-31 17:00 UTC，即 2026-11-01 01:00（+08:00）
        CommitRecord east = TestCommits.commit(
                hex(1), "张同学", "z@example.com", "东八区提交", "2026-11-01T01:00:00+08:00");
        CommitRecord west = TestCommits.commit(
                hex(2), "李同学", "l@example.com", "西五区提交", "2026-10-31T12:00:00-05:00");

        List<TimelineGroups.Group> groups = TimelineGroups.group(List.of(east, west), LOCAL_ZONE);

        assertEquals(1, groups.size());
        assertEquals(LocalDate.of(2026, 11, 1), groups.get(0).date());
        assertEquals(List.of(east, west), groups.get(0).commits());
    }

    @Test
    void mergesInterleavedDatesIntoOneGroup() {
        // 按作者绝对时间倒序：11-01 02:00(+08) → 10-31 12:30(-05) → 11-01 01:00(+08)
        // 在默认提交者时区下，日期依次是 11-01、10-31、11-01，不能拆成两个 11-01 组
        CommitRecord first = TestCommits.commit(
                hex(1), "张同学", "z@example.com", "第一天较早", "2026-11-01T02:00:00+08:00");
        CommitRecord middle = TestCommits.commit(
                hex(2), "李同学", "l@example.com", "另一时区", "2026-10-31T12:30:00-05:00");
        CommitRecord last = TestCommits.commit(
                hex(3), "王同学", "w@example.com", "第一天较晚", "2026-11-01T01:00:00+08:00");

        List<TimelineGroups.Group> groups = TimelineGroups.group(
                List.of(first, middle, last), COMMIT_ZONE);

        assertEquals(2, groups.size());
        assertEquals(LocalDate.of(2026, 11, 1), groups.get(0).date());
        assertEquals(List.of(first, last), groups.get(0).commits());
        assertEquals(LocalDate.of(2026, 10, 31), groups.get(1).date());
        assertEquals(List.of(middle), groups.get(1).commits());
    }

    @Test
    void unknownTimeGoesToLastGroup() {
        CommitRecord known = TestCommits.commit(
                hex(1), "张同学", "z@example.com", "正常提交", "2026-11-01T01:00:00+08:00");
        CommitRecord unknown = TestCommits.commit(
                hex(2), "李同学", "l@example.com", "时间未知", null);
        CommitRecord later = TestCommits.commit(
                hex(3), "王同学", "w@example.com", "同日另一条", "2026-11-01T09:00:00+08:00");

        List<TimelineGroups.Group> groups = TimelineGroups.group(
                List.of(known, unknown, later), COMMIT_ZONE);

        assertEquals(2, groups.size());
        assertFalse(groups.get(0).isUnknown());
        assertEquals(List.of(known, later), groups.get(0).commits());
        assertTrue(groups.get(1).isUnknown());
        assertEquals(TimelineGroups.UNKNOWN_TITLE, groups.get(1).title());
        assertEquals(List.of(unknown), groups.get(1).commits());
    }

    @Test
    void keepsMergeCommitsAndInputOrder() {
        CommitRecord first = TestCommits.commit(
                hex(1), "张同学", "z@example.com", "第一条", "2026-11-01T10:00:00+08:00");
        CommitRecord merge = TestCommits.commit(
                hex(2), "李同学", "l@example.com", "合并提交", "2026-11-01T09:00:00+08:00", 2);
        CommitRecord secondDay = TestCommits.commit(
                hex(3), "王同学", "w@example.com", "第二天", "2026-10-31T10:00:00+08:00");

        List<TimelineGroups.Group> groups =
                TimelineGroups.group(List.of(first, merge, secondDay), COMMIT_ZONE);

        assertEquals(2, groups.size());
        assertEquals(List.of(first, merge), groups.get(0).commits());
        assertTrue(groups.get(0).commits().get(1).isMerge());
        assertEquals(List.of(secondDay), groups.get(1).commits());
    }

    @Test
    void emptyCommitsProduceNoGroups() {
        assertTrue(TimelineGroups.group(List.of(), COMMIT_ZONE).isEmpty());
    }

    @Test
    void rowsAlternateDateHeadersAndCommitsWithBoundaryFlags() {
        CommitRecord first = TestCommits.commit(
                hex(1), "张同学", "z@example.com", "第一条", "2026-11-01T10:00:00+08:00");
        CommitRecord second = TestCommits.commit(
                hex(2), "李同学", "l@example.com", "第二条", "2026-11-01T09:00:00+08:00");
        CommitRecord third = TestCommits.commit(
                hex(3), "王同学", "w@example.com", "第二天", "2026-10-31T10:00:00+08:00");

        List<TimelineGroups.Row> rows = TimelineGroups.rows(
                TimelineGroups.group(List.of(first, second, third), COMMIT_ZONE));

        assertEquals(5, rows.size());
        assertEquals("2026-11-01", ((TimelineGroups.DateRow) rows.get(0)).title());
        TimelineGroups.CommitRow r1 = (TimelineGroups.CommitRow) rows.get(1);
        TimelineGroups.CommitRow r2 = (TimelineGroups.CommitRow) rows.get(2);
        assertTrue(r1.first());
        assertFalse(r1.last());
        assertFalse(r2.first());
        assertTrue(r2.last());
        assertEquals("2026-10-31", ((TimelineGroups.DateRow) rows.get(3)).title());
        assertTrue(((TimelineGroups.CommitRow) rows.get(4)).last());
    }

    private static String hex(int n) {
        return String.format("%040x", n);
    }
}
