package edu.pbl.gitviz.model;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;

/**
 * 某个仓库的已保存筛选方案（§3.4.4 表 12）。
 *
 * <p>不可变。相对时间范围只保存 {@link RangeType}，应用时以当天为基准重算；
 * 只有 {@link RangeType#CUSTOM} 保存起止日期。
 *
 * @param presetId      方案标识（主键），36 位小写 UUID
 * @param repoId        所属仓库主键（外键）
 * @param name          方案名称，去掉首尾空白后 1～30 字，同一仓库内唯一
 * @param authorEmails  作者邮箱列表（小写，最多 50 项；空列表表示全部作者）
 * @param rangeType     时间范围类型
 * @param dateFrom      起始日期（{@link RangeType#CUSTOM} 时必填，否则为 null）
 * @param dateTo        结束日期（{@link RangeType#CUSTOM} 时必填且不早于 dateFrom，否则为 null）
 * @param keyword       关键词（最长 100 字，null 表示不限）
 * @param includeMerges 是否包含合并提交
 * @param createdAt     创建时间，创建后不变
 * @param updatedAt     最后更新时间，不早于创建时间
 */
public record FilterPreset(
        String presetId,
        String repoId,
        String name,
        List<String> authorEmails,
        RangeType rangeType,
        LocalDate dateFrom,
        LocalDate dateTo,
        String keyword,
        boolean includeMerges,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    public FilterPreset {
        presetId = FilterPresetRules.requireUuid(presetId, "presetId");
        repoId = FilterPresetRules.requireUuid(repoId, "repoId");
        name = FilterPresetRules.normalizeName(name);
        authorEmails = FilterPresetRules.normalizeAuthorEmails(authorEmails);
        Objects.requireNonNull(rangeType, "rangeType");
        String dateProblem = FilterPresetRules.dateRangeProblem(rangeType, dateFrom, dateTo);
        if (dateProblem != null) {
            throw new IllegalArgumentException(dateProblem);
        }
        keyword = FilterPresetRules.normalizeKeyword(keyword);
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (updatedAt.isBefore(createdAt)) {
            throw new IllegalArgumentException("updatedAt 不能早于 createdAt");
        }
    }

    /**
     * 同名覆盖（§2.2.7(b)）：保留原 {@code presetId}、{@code repoId}、{@code name} 与 {@code createdAt}，
     * 仅更新筛选条件与 {@code updatedAt}。
     */
    public FilterPreset overwritten(List<String> newAuthorEmails, RangeType newRangeType,
                                    LocalDate newDateFrom, LocalDate newDateTo,
                                    String newKeyword, boolean newIncludeMerges,
                                    OffsetDateTime editedAt) {
        return new FilterPreset(presetId, repoId, name, newAuthorEmails, newRangeType,
                newDateFrom, newDateTo, newKeyword, newIncludeMerges, createdAt, editedAt);
    }
}
