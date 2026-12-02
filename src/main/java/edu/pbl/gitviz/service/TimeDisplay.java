package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.AppSettings;
import edu.pbl.gitviz.model.AuthorTime;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.TimeZoneMode;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * 全程序唯一的时间显示入口：所有提交时间的显示、按日分组、日期筛选都经过这里。
 *
 * <p>默认按提交者时区显示、格式 {@code yyyy-MM-dd HH:mm}（§3.4.2 的默认值）。
 * 设置页修改时间格式或时区时，只需替换成新的实例。不可变、线程安全。
 *
 * <p>时间未知的提交（见 {@link CommitRecord#authorTime()}）显示为 {@link #UNKNOWN}，没有日期，
 * {@link #displayDate} 返回 empty，按日分组和日期筛选都应把它归到"未知"一组。
 */
public final class TimeDisplay {

    /** 时间未知时显示的文字。 */
    public static final String UNKNOWN = "未知";

    public static final String DEFAULT_PATTERN = "yyyy-MM-dd HH:mm";

    private static final DateTimeFormatter OFFSET = DateTimeFormatter.ofPattern("xxx", Locale.ROOT);

    private final TimeZoneMode mode;
    private final String pattern;
    private final ZoneId localZone;
    private final DateTimeFormatter formatter;

    /**
     * @param localZone 本机时区，{@link TimeZoneMode#LOCAL} 时使用
     */
    public TimeDisplay(TimeZoneMode mode, String pattern, ZoneId localZone) {
        this.mode = Objects.requireNonNull(mode, "mode");
        this.pattern = Objects.requireNonNull(pattern, "pattern");
        this.localZone = Objects.requireNonNull(localZone, "localZone");
        this.formatter = DateTimeFormatter.ofPattern(pattern, Locale.ROOT);
    }

    /** 默认：提交者时区，{@code yyyy-MM-dd HH:mm}。 */
    public static TimeDisplay defaults() {
        return new TimeDisplay(TimeZoneMode.COMMIT, DEFAULT_PATTERN, ZoneId.systemDefault());
    }

    /**
     * 按设置中的时间格式与时区构造（§3.4.2 表 9 的 {@code dateTimePattern}、{@code timeZoneMode}）。
     *
     * @param localZone 本机时区；只在 {@link TimeZoneMode#LOCAL} 时使用
     */
    public static TimeDisplay of(AppSettings settings, ZoneId localZone) {
        Objects.requireNonNull(settings, "settings");
        return new TimeDisplay(settings.timeZoneMode(), settings.dateTimePattern(), localZone);
    }

    public TimeZoneMode mode() {
        return mode;
    }

    public String pattern() {
        return pattern;
    }

    /** 换算到显示时区后的时间；时间未知时为 empty。 */
    public Optional<ZonedDateTime> toDisplayTime(CommitRecord commit) {
        return toDisplayTime(commit.authorTime());
    }

    /** 把可选的作者时间换算到显示时区后的时间；未知时为 empty。 */
    public Optional<ZonedDateTime> toDisplayTime(Optional<AuthorTime> authorTime) {
        Objects.requireNonNull(authorTime, "authorTime");
        return authorTime.map(this::toDisplayTime);
    }

    private ZonedDateTime toDisplayTime(AuthorTime time) {
        ZoneId zone = mode == TimeZoneMode.COMMIT ? time.zoneOffset() : localZone;
        return time.instant().atZone(zone);
    }

    /** 列表中显示的提交时间，如 {@code 2026-11-01 15:02}；时间未知时为 {@link #UNKNOWN}。 */
    public String format(CommitRecord commit) {
        return format(commit.authorTime());
    }

    /** 格式化可选的作者时间，如 {@code 2026-11-01 15:02}；时间未知时为 {@link #UNKNOWN}。 */
    public String format(Optional<AuthorTime> authorTime) {
        return toDisplayTime(authorTime).map(time -> time.format(formatter)).orElse(UNKNOWN);
    }

    /** 带时区的提交时间，如 {@code 2026-11-01 15:02 (+08:00)}；时间未知时为 {@link #UNKNOWN}。 */
    public String formatWithOffset(CommitRecord commit) {
        return toDisplayTime(commit)
                .map(time -> time.format(formatter) + " (" + time.format(OFFSET) + ")")
                .orElse(UNKNOWN);
    }

    /** 提交在显示时区下属于哪一天，供按日筛选和分组；时间未知时为 empty。 */
    public Optional<LocalDate> displayDate(CommitRecord commit) {
        return toDisplayTime(commit).map(ZonedDateTime::toLocalDate);
    }

    /**
     * 格式化书签里保存的提交时间 / 笔记更新时间快照（§2.2.5 ②、§3.4.5）。
     *
     * <p>快照自带提交者时区，不依附于某条当前提交；仍遵守"时间显示方式"设置：
     * 提交者时区直接显示原偏移，本机时区则换算过去。
     *
     * @param timestamp 快照时间；为 null（Git 无法提供提交时间）时返回 {@link #UNKNOWN}
     */
    public String formatSnapshot(OffsetDateTime timestamp) {
        if (timestamp == null) {
            return UNKNOWN;
        }
        ZonedDateTime display = mode == TimeZoneMode.COMMIT
                ? timestamp.toZonedDateTime()
                : timestamp.atZoneSameInstant(localZone);
        return display.format(formatter);
    }
}
