package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.AuthorTime;
import edu.pbl.gitviz.service.StatsService;
import edu.pbl.gitviz.service.TimeGranularity;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * P4 贡献统计图的纯文本与坐标刻度辅助工具（脱离 JavaFX 界面可独立单测）。
 */
final class StatsChartFormat {

    /** 超过该桶数时折线图隐藏数据点符号以维持绘制流畅度。 */
    static final int MAX_LINE_SYMBOLS = 120;
    /** 超过 10 年（含首尾）时禁用“按日”手选，避免在 FX 应用线程一次生成数万个日期节点。 */
    static final long MAX_DAILY_SPAN_DAYS = 3650;

    private static final DateTimeFormatter MD = DateTimeFormatter.ofPattern("MM/dd", Locale.ROOT);
    private static final DateTimeFormatter YY_MD = DateTimeFormatter.ofPattern("yy/MM/dd", Locale.ROOT);
    private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyy-MM", Locale.ROOT);

    private StatsChartFormat() {
    }

    static String formatInteger(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    static String formatPercent(double percent) {
        return String.format(Locale.ROOT, "%.1f%%", percent);
    }

    static String formatFileChanges(long totalFilesChanged, long binaryFilesChanged) {
        String base = "涉及 " + formatInteger(totalFilesChanged) + " 个变更文件";
        if (binaryFilesChanged > 0) {
            return base + "（含 " + formatInteger(binaryFilesChanged) + " 个二进制）";
        }
        return base;
    }

    /**
     * 计算整数提交数坐标轴的上限与刻度步长，为柱顶数值留出约 15% 的上方空间，
     * 并避免 0.5 / 1.5 这类小数刻度。
     */
    static AxisScale niceYAxis(int maxCount) {
        if (maxCount <= 3) {
            return new AxisScale(4, 1);
        }
        long target = Math.max((long) maxCount + 1, (long) Math.ceil(maxCount * 1.15));
        long magnitude = 1;
        int[] bases = {1, 2, 5};
        while (true) {
            for (int base : bases) {
                long step = base * magnitude;
                long ticks = (target + step - 1) / step;
                if (ticks <= 6) {
                    long upper = ticks * step;
                    return new AxisScale(upper, step);
                }
            }
            magnitude *= 10;
        }
    }

    static String formatAxisLabel(TimeGranularity granularity, LocalDate bucketStart, boolean multiYear) {
        Objects.requireNonNull(granularity, "granularity");
        Objects.requireNonNull(bucketStart, "bucketStart");
        return switch (granularity) {
            case DAY -> (multiYear ? YY_MD : MD).format(bucketStart);
            case WEEK -> (multiYear ? YY_MD : MD).format(bucketStart) + " 周";
            case MONTH -> YM.format(bucketStart);
        };
    }

    static String formatBucketTooltip(TimeGranularity granularity, StatsService.TimeBucket bucket) {
        Objects.requireNonNull(granularity, "granularity");
        Objects.requireNonNull(bucket, "bucket");
        LocalDate start = bucket.startDate();
        String countText = formatInteger(bucket.commitCount()) + " 次提交";
        return switch (granularity) {
            case DAY -> start + "：" + countText;
            case WEEK -> start + " 周（" + MD.format(start) + " ~ " + MD.format(start.plusDays(6)) + "）：" + countText;
            case MONTH -> YM.format(start) + "：" + countText;
        };
    }

    static String formatAuthorTooltip(StatsService.AuthorBar bar) {
        Objects.requireNonNull(bar, "bar");
        String count = formatInteger(bar.commitCount());
        String pct = formatPercent(bar.sharePercent());
        if (bar.other()) {
            return "其他（合并 " + bar.mergedAuthorCount() + " 位作者）：" + count + " 次（" + pct + "）";
        }
        return formatBarAuthorPrefix(bar) + "：" + count + " 次（" + pct + "）";
    }

    static String formatCommitBarTooltip(StatsService.AuthorBar bar) {
        String base = formatAuthorTooltip(bar);
        return bar.other() ? base : base + "\n单击 → 查看其提交列表";
    }

    static String formatStackedLinesTooltip(StatsService.AuthorBar bar) {
        Objects.requireNonNull(bar, "bar");
        String linesSummary = "+" + formatInteger(bar.additions())
                + " / −" + formatInteger(bar.deletions())
                + "（合计 " + formatInteger(bar.totalChangedLines()) + " 行）";
        if (bar.other()) {
            return "其他（合并 " + bar.mergedAuthorCount() + " 位作者）：" + linesSummary;
        }
        return formatBarAuthorPrefix(bar) + "：" + linesSummary + "\n单击 → 查看其提交列表";
    }

    static String formatAuthorDetailTooltip(StatsService.AuthorDetail detail) {
        Objects.requireNonNull(detail, "detail");
        return formatAuthorWithEmail(detail.displayName(), detail.email());
    }

    /**
     * 返回可下钻的作者邮箱；合并项“其他”不可点击，返回 empty（§2.3.1 T11、#12）。
     */
    static Optional<String> drilldownEmail(StatsService.AuthorBar bar) {
        Objects.requireNonNull(bar, "bar");
        if (bar.other() || bar.email() == null) {
            return Optional.empty();
        }
        return Optional.of(bar.email());
    }

    /**
     * 按最近提交时间比较：无论升序还是降序，时间未知（empty）固定排在最后（#12）。
     */
    static int compareAuthorTimeUnknownLast(Optional<AuthorTime> first, Optional<AuthorTime> second,
                                            boolean descending) {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
        if (first.isEmpty() && second.isEmpty()) {
            return 0;
        }
        if (first.isEmpty()) {
            return 1;
        }
        if (second.isEmpty()) {
            return -1;
        }
        int cmp = Long.compare(first.get().epochSecond(), second.get().epochSecond());
        return descending ? -cmp : cmp;
    }

    private static String formatBarAuthorPrefix(StatsService.AuthorBar bar) {
        if (!bar.label().equals(bar.displayName())) {
            if (bar.email() != null && !bar.email().isEmpty()) {
                return formatAuthorWithEmail(bar.displayName(), bar.email());
            }
            return bar.label();
        }
        return bar.displayName();
    }

    private static String formatAuthorWithEmail(String displayName, String email) {
        return email != null && !email.isEmpty()
                ? displayName + " <" + email + ">"
                : displayName;
    }

    /** 点数较多时稀释 X 轴刻度文字间隔，避免类目轴标签互相挤压成省略号。 */
    static int tickLabelStride(int bucketCount) {
        if (bucketCount <= 12) {
            return 1;
        }
        return Math.max(1, (int) Math.ceil(bucketCount / 10.0));
    }

    record AxisScale(double upperBound, double tickUnit) {
    }
}
