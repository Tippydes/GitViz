package edu.pbl.gitviz.model;

/**
 * 筛选方案的时间范围类型（§3.4.4 表 12）。
 *
 * <p>相对范围（{@link #LAST_7_DAYS} / {@link #LAST_30_DAYS} / {@link #LAST_90_DAYS}）
 * 只保存类型而不保存具体日期，每次应用时以当天为基准重新计算；
 * 只有 {@link #CUSTOM} 保存 {@code dateFrom} 与 {@code dateTo}。
 */
public enum RangeType {
    ALL,
    LAST_7_DAYS,
    LAST_30_DAYS,
    LAST_90_DAYS,
    CUSTOM
}
