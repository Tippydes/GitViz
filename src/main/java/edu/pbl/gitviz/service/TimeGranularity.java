package edu.pbl.gitviz.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.Objects;

/**
 * 统计折线图的时间粒度（§2.2.3 ④）。
 *
 * <p>默认按时间跨度自动选择：14 天以内按日、180 天以内按周、更长按月；
 * 按周统计时一周从周一开始，按月统计时对齐到月初。
 */
public enum TimeGranularity {

    DAY("日") {
        @Override
        public LocalDate bucketStart(LocalDate date) {
            return Objects.requireNonNull(date, "date");
        }

        @Override
        public LocalDate nextBucket(LocalDate bucketStart) {
            return Objects.requireNonNull(bucketStart, "bucketStart").plusDays(1);
        }
    },
    WEEK("周") {
        @Override
        public LocalDate bucketStart(LocalDate date) {
            return Objects.requireNonNull(date, "date").with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        }

        @Override
        public LocalDate nextBucket(LocalDate bucketStart) {
            return Objects.requireNonNull(bucketStart, "bucketStart").plusWeeks(1);
        }
    },
    MONTH("月") {
        @Override
        public LocalDate bucketStart(LocalDate date) {
            return Objects.requireNonNull(date, "date").withDayOfMonth(1);
        }

        @Override
        public LocalDate nextBucket(LocalDate bucketStart) {
            return Objects.requireNonNull(bucketStart, "bucketStart").plusMonths(1);
        }
    };

    public static final long DAY_MAX_SPAN = 14;
    public static final long WEEK_MAX_SPAN = 180;

    private final String label;

    TimeGranularity(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** 根据时间跨度（含首尾的日历天数）自动推荐时间粒度。 */
    public static TimeGranularity recommendedFor(long spanDays) {
        if (spanDays <= DAY_MAX_SPAN) {
            return DAY;
        }
        if (spanDays <= WEEK_MAX_SPAN) {
            return WEEK;
        }
        return MONTH;
    }

    /** 给定日期所属时间桶的起始日期。 */
    public abstract LocalDate bucketStart(LocalDate date);

    /** 当前时间桶的下一个相邻时间桶起始日期。 */
    public abstract LocalDate nextBucket(LocalDate bucketStart);
}
