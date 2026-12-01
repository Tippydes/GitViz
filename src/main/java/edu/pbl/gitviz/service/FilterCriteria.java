package edu.pbl.gitviz.service;

import java.time.LocalDate;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * 一次筛选的完整条件，不可变（§2.2.2 ③）。由 {@link FilterState} 在应用时算出，交给
 * {@link CommitFilter} 逐条判断。
 *
 * <p>不同条件之间是"且"，多个作者之间是"或"；作者集合为空表示全部作者，
 * {@code from}/{@code to} 为 null 表示该端不限。
 *
 * @param authorEmails  作者邮箱（已转小写，作为作者的唯一标识）
 * @param from          起始日期（含当天 00:00:00），null 表示不限
 * @param to            结束日期（含当天 23:59:59），null 表示不限
 * @param includeMerges 是否显示合并提交
 * @param keyword       关键词（已去首尾空白并转小写），空串表示不筛
 */
public record FilterCriteria(Set<String> authorEmails, LocalDate from, LocalDate to,
                             boolean includeMerges, String keyword) {

    public FilterCriteria {
        Objects.requireNonNull(authorEmails, "authorEmails");
        Objects.requireNonNull(keyword, "keyword");
        // 邮箱统一小写：同一个人的 Git 配置可能换成 Admin@Example.com，不能因此变成两位作者（§2.2.3 作者识别）
        Set<String> emails = new TreeSet<>();
        for (String email : authorEmails) {
            emails.add(Objects.requireNonNull(email, "email").toLowerCase(Locale.ROOT));
        }
        authorEmails = Set.copyOf(emails);
        keyword = keyword.strip().toLowerCase(Locale.ROOT);
    }

    /** 不筛任何条件：全部提交。 */
    public static FilterCriteria all() {
        return new FilterCriteria(Set.of(), null, null, false, "");
    }

    /** 是否设置了日期范围。 */
    public boolean hasDateRange() {
        return from != null || to != null;
    }

    /** 是否有关键词。 */
    public boolean hasKeyword() {
        return !keyword.isEmpty();
    }

    /** 是否所有条件都是默认值（"全部"）。 */
    public boolean isAll() {
        return authorEmails.isEmpty() && !hasDateRange() && !includeMerges && !hasKeyword();
    }
}
