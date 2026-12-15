package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.AppSettings;
import edu.pbl.gitviz.model.AuthorTime;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.StyleMode;
import edu.pbl.gitviz.model.Theme;
import edu.pbl.gitviz.model.ThemePalette;
import edu.pbl.gitviz.model.TimeZoneMode;
import edu.pbl.gitviz.model.WindowState;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TimeDisplayTest {

    /** 设计文档 §3.4.7 的例子：a81d04e 的 1793516557 和 480 还原为 2026-11-01 15:02:37 (+08:00)。 */
    private static final CommitRecord A81D04E = commit(Optional.of(new AuthorTime(1793516557L, 480)));

    private static CommitRecord commit(Optional<AuthorTime> authorTime) {
        return new CommitRecord("a81d04e5c2f7b9306e4a1d8c52f07b3e9a6d1c48", List.of(), "李同学", "li@example.com",
                authorTime, "修复空仓库打开时报错的问题", List.of());
    }

    private static CommitRecord at(String isoOffsetDateTime) {
        OffsetDateTime time = OffsetDateTime.parse(isoOffsetDateTime);
        return commit(Optional.of(new AuthorTime(time.toEpochSecond(), time.getOffset().getTotalSeconds() / 60)));
    }

    @Test
    void defaultsToTheCommittersTimezoneAndTheDefaultPattern() {
        TimeDisplay display = TimeDisplay.defaults();

        assertEquals(TimeZoneMode.COMMIT, display.mode());
        assertEquals("yyyy-MM-dd HH:mm", display.pattern());
        assertEquals("2026-11-01 15:02", display.format(A81D04E));
        assertEquals("2026-11-01 15:02 (+08:00)", display.formatWithOffset(A81D04E));
    }

    @Test
    void localModeConvertsToTheMachineTimezone() {
        TimeDisplay display = new TimeDisplay(TimeZoneMode.LOCAL, TimeDisplay.DEFAULT_PATTERN, ZoneId.of("UTC"));

        assertEquals("2026-11-01 07:02", display.format(A81D04E));
        assertEquals("2026-11-01 07:02 (+00:00)", display.formatWithOffset(A81D04E));
    }

    @Test
    void settingsProvideThePatternAndTheZoneMode() {
        AppSettings settings = new AppSettings(AppSettings.SCHEMA_VERSION, null, Theme.LIGHT, StyleMode.STANDARD,
                ThemePalette.COBALT, 14, "MM-dd HH:mm", TimeZoneMode.LOCAL, 10, 13, 3, false, 5000, true, null,
                WindowState.defaults());

        TimeDisplay display = TimeDisplay.of(settings, ZoneId.of("UTC"));

        assertEquals(TimeZoneMode.LOCAL, display.mode());
        assertEquals("11-01 07:02", display.format(A81D04E), "格式与时区都来自设置");
        assertEquals(Optional.of(LocalDate.of(2026, 11, 1)), display.displayDate(A81D04E));
    }

    @Test
    void theDisplayDateDependsOnTheMode() {
        CommitRecord lateEvening = at("2026-11-01T23:30:00-05:00");

        TimeDisplay commitZone = new TimeDisplay(TimeZoneMode.COMMIT, TimeDisplay.DEFAULT_PATTERN,
                ZoneId.of("Asia/Shanghai"));
        TimeDisplay localZone = new TimeDisplay(TimeZoneMode.LOCAL, TimeDisplay.DEFAULT_PATTERN,
                ZoneId.of("Asia/Shanghai"));

        assertEquals(Optional.of(LocalDate.of(2026, 11, 1)), commitZone.displayDate(lateEvening));
        assertEquals(Optional.of(LocalDate.of(2026, 11, 2)), localZone.displayDate(lateEvening));
    }

    @Test
    void usesTheConfiguredPattern() {
        TimeDisplay display = new TimeDisplay(TimeZoneMode.COMMIT, "yyyy/MM/dd HH:mm:ss", ZoneId.of("UTC"));

        assertEquals("2026/11/01 15:02:37", display.format(A81D04E));
    }

    @Test
    void formatsTimesBeforeTheEpochInTheCommittersZone() {
        CommitRecord year1960 = commit(Optional.of(new AuthorTime(-315619200L, 480)));
        TimeDisplay display = new TimeDisplay(TimeZoneMode.COMMIT, TimeDisplay.DEFAULT_PATTERN, ZoneId.of("UTC"));

        assertEquals("1960-01-01 08:00", display.format(year1960));
        assertEquals("1960-01-01 08:00 (+08:00)", display.formatWithOffset(year1960));
        assertEquals(Optional.of(LocalDate.of(1960, 1, 1)), display.displayDate(year1960));
    }

    @Test
    void anUnknownTimeShowsAsUnknownAndHasNoDate() {
        CommitRecord unknown = commit(Optional.empty());
        TimeDisplay display = TimeDisplay.defaults();

        assertEquals(TimeDisplay.UNKNOWN, display.format(unknown));
        assertEquals(TimeDisplay.UNKNOWN, display.formatWithOffset(unknown));
        assertEquals(Optional.empty(), display.displayDate(unknown));
        assertEquals(Optional.empty(), display.toDisplayTime(unknown));
    }

    @Test
    void formatsOptionalAuthorTimeDirectlyUnderCommitAndLocalModes() {
        TimeDisplay commitZone = new TimeDisplay(TimeZoneMode.COMMIT, TimeDisplay.DEFAULT_PATTERN, ZoneId.of("UTC"));
        TimeDisplay localZone = new TimeDisplay(TimeZoneMode.LOCAL, TimeDisplay.DEFAULT_PATTERN, ZoneId.of("UTC"));

        assertEquals("2026-11-01 15:02", commitZone.format(A81D04E.authorTime()));
        assertEquals("2026-11-01 07:02", localZone.format(A81D04E.authorTime()));
        assertEquals(TimeDisplay.UNKNOWN, commitZone.format(Optional.empty()));
    }

    @Test
    void formatsBookmarkSnapshotsWithTheSameRulesAndTreatsNullAsUnknown() {
        OffsetDateTime snapshot = OffsetDateTime.parse("2026-11-01T15:02:37+08:00");
        TimeDisplay commitZone = new TimeDisplay(TimeZoneMode.COMMIT, TimeDisplay.DEFAULT_PATTERN, ZoneId.of("UTC"));
        TimeDisplay localZone = new TimeDisplay(TimeZoneMode.LOCAL, TimeDisplay.DEFAULT_PATTERN, ZoneId.of("UTC"));

        assertEquals("2026-11-01 15:02", commitZone.formatSnapshot(snapshot), "提交者时区保留快照自己的偏移");
        assertEquals("2026-11-01 07:02", localZone.formatSnapshot(snapshot), "本机时区按设置换算");
        assertEquals(TimeDisplay.UNKNOWN, commitZone.formatSnapshot(null));
    }

    /**
     * 时间线的相对时间（§2.2.2 ④）：按分 / 时 / 天 / 月 / 年递进。
     * 逐个卡在分级边界上，避免日后调阈值把"59 分钟前"变成"0 小时前"。
     */
    @Test
    void rendersRelativeTimeInCoarseningSteps() {
        TimeDisplay display = TimeDisplay.defaults();
        OffsetDateTime base = OffsetDateTime.parse("2026-11-01T15:02:37+08:00");
        CommitRecord commit = at("2026-11-01T15:02:37+08:00");

        assertEquals(Optional.of("刚刚"), display.relative(commit, base.plusSeconds(5)));
        assertEquals(Optional.of("刚刚"), display.relative(commit, base.plusSeconds(59)));
        assertEquals(Optional.of("1 分钟前"), display.relative(commit, base.plusMinutes(1)));
        assertEquals(Optional.of("59 分钟前"), display.relative(commit, base.plusMinutes(59)));
        assertEquals(Optional.of("1 小时前"), display.relative(commit, base.plusHours(1)));
        assertEquals(Optional.of("23 小时前"), display.relative(commit, base.plusHours(23)));
        assertEquals(Optional.of("1 天前"), display.relative(commit, base.plusDays(1)));
        assertEquals(Optional.of("29 天前"), display.relative(commit, base.plusDays(29)));
        assertEquals(Optional.of("1 个月前"), display.relative(commit, base.plusDays(30)));
        assertEquals(Optional.of("11 个月前"), display.relative(commit, base.plusDays(359)));
        assertEquals(Optional.of("1 年前"), display.relative(commit, base.plusDays(364)),
                "满 12 个月但不满 365 天时说\"1 年前\"，不说\"12 个月前\"也不说\"0 年前\"");
        assertEquals(Optional.of("1 年前"), display.relative(commit, base.plusDays(365)));
        assertEquals(Optional.of("3 年前"), display.relative(commit, base.plusDays(365 * 3 + 10)));
    }

    @Test
    void treatsFutureAndUnknownTimestampsWithoutLying() {
        TimeDisplay display = TimeDisplay.defaults();
        OffsetDateTime now = OffsetDateTime.parse("2026-11-01T15:02:37+08:00");

        // 本机时钟偏慢或提交者时区超前时提交时间会"在未来"，不能显示成负数
        assertEquals(Optional.of("刚刚"), display.relative(at("2026-11-01T15:02:37+08:00"), now.minusHours(3)));
        // 相对时间与时区设置无关：换到本机时区只改"显示成几点"，"多久以前"不变
        CommitRecord commit = at("2026-11-01T07:02:37Z");
        OffsetDateTime anHourLater = OffsetDateTime.parse("2026-11-01T16:02:37+08:00");
        TimeDisplay localZone = new TimeDisplay(TimeZoneMode.LOCAL, TimeDisplay.DEFAULT_PATTERN, ZoneId.of("UTC"));
        assertEquals(Optional.of("1 小时前"), display.relative(commit, anHourLater));
        assertEquals(Optional.of("1 小时前"), localZone.relative(commit, anHourLater));
        // 时间未知的提交不显示这一段文字
        assertEquals(Optional.empty(), display.relative(commit(Optional.empty()), anHourLater));
    }
}
