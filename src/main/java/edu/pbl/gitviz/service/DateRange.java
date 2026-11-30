package edu.pbl.gitviz.service;

import java.time.LocalDate;

/**
 * 时间范围条件（§2.2.2 ③）。
 *
 * <p>相对范围不保存具体日期，每次应用都以"今天"为基准重新计算（{@link #start(LocalDate)}），
 * 所以隔几天再用"近 30 天"，看到的是新的 30 天，而不是当初那一段。
 *
 * <p>"近 N 天"包含今天，并按文档中的示例取 {@code 今天 - N} 到 {@code 今天}：
 * 2026-11-02 选"近 30 天"显示 2026-10-03 ~ 2026-11-02。
 */
public enum DateRange {

    ALL("全部"),
    LAST_7_DAYS("近 7 天", 7),
    LAST_30_DAYS("近 30 天", 30),
    LAST_90_DAYS("近 90 天", 90),
    CUSTOM("自定义");

    private final String label;
    /** 相对范围回溯的天数；{@code 0} 表示不是相对范围。 */
    private final int days;

    DateRange(String label) {
        this(label, 0);
    }

    DateRange(String label, int days) {
        this.label = label;
        this.days = days;
    }

    /** 下拉框里显示的文字。 */
    public String label() {
        return label;
    }

    /** 是否是需要按"今天"换算的相对范围（近 7 / 30 / 90 天）。 */
    public boolean isRelative() {
        return days > 0;
    }

    /**
     * 相对范围的起始日期；{@link #ALL}（不限）与 {@link #CUSTOM}（由用户指定）返回 null。
     *
     * @param today 作为基准的"今天"，由调用方注入，测试可以固定成任意一天
     */
    public LocalDate start(LocalDate today) {
        return isRelative() ? today.minusDays(days) : null;
    }

    /** 相对范围的结束日期，即"今天"；{@link #ALL} 与 {@link #CUSTOM} 返回 null。 */
    public LocalDate end(LocalDate today) {
        return isRelative() ? today : null;
    }
}
