package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.FilterPresetRules;
import edu.pbl.gitviz.model.RangeType;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * 当前 {@link FilterState} 的不可变快照，在 P3 → P10 时传递（§2.3.1 T16）。
 *
 * <p>与 {@link edu.pbl.gitviz.model.FilterPreset} 不同，快照允许保留用户在 P3 里尚未填完的
 * {@link RangeType#CUSTOM} 单端日期或超长关键词，由 {@link #validationProblem()} 在 P10 中给出明确提示。
 *
 * @param authorEmails  已选作者邮箱（小写），空列表表示全部作者
 * @param rangeType     时间范围类型
 * @param dateFrom      起始日期；仅 {@link RangeType#CUSTOM} 时保留，其余为 null
 * @param dateTo        结束日期；仅 {@link RangeType#CUSTOM} 时保留，其余为 null
 * @param keyword       已生效的关键词（已去首尾空白），空白时为 null
 * @param includeMerges 是否包含合并提交
 */
public record FilterSnapshot(
        List<String> authorEmails,
        RangeType rangeType,
        LocalDate dateFrom,
        LocalDate dateTo,
        String keyword,
        boolean includeMerges) {

    public FilterSnapshot {
        Objects.requireNonNull(authorEmails, "authorEmails");
        Objects.requireNonNull(rangeType, "rangeType");
        authorEmails = List.copyOf(authorEmails);
        if (rangeType != RangeType.CUSTOM) {
            dateFrom = null;
            dateTo = null;
        }
        String stripped = keyword == null ? "" : keyword.strip();
        keyword = stripped.isEmpty() ? null : stripped;
    }

    /**
     * 检查当前条件是否满足 {@code filter_presets.json}（§3.4.4 表 12）的保存约束。
     *
     * @return 不满足时的中文说明；满足时返回 null
     */
    public String validationProblem() {
        String authorProblem = FilterPresetRules.authorEmailsProblem(authorEmails);
        if (authorProblem != null) {
            return authorProblem;
        }
        String dateProblem = FilterPresetRules.dateRangeProblem(rangeType, dateFrom, dateTo);
        if (dateProblem != null) {
            return dateProblem;
        }
        return FilterPresetRules.keywordProblem(keyword);
    }
}
