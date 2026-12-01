package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.CommitRecord;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 按 {@link FilterCriteria} 筛选提交（§2.2.2 ③）。完全在内存里遍历，不调用 Git。
 *
 * <p>规则：不同条件之间是"且"，作者多选时作者之间是"或"。保持传入的顺序（作者时间倒序），
 * 以便列表直接显示。
 *
 * <p>一万条提交逐条判断只需数毫秒，所以不做索引，也不缓存结果——缓存只会带来
 * "缓存与当前条件不一致"的问题（§2.2.3 不保存统计结果的同一条理由）。
 */
public final class CommitFilter {

    /** 允许当作哈希前缀的关键词：4 位以上的十六进制。3 位太容易与普通单词撞上。 */
    private static final Pattern HASH_PREFIX = Pattern.compile("[0-9a-f]{4,}");

    private CommitFilter() {
    }

    public static List<CommitRecord> matching(List<CommitRecord> commits, FilterCriteria criteria,
                                              TimeDisplay timeDisplay) {
        Objects.requireNonNull(commits, "commits");
        Objects.requireNonNull(criteria, "criteria");
        Objects.requireNonNull(timeDisplay, "timeDisplay");

        List<CommitRecord> result = new ArrayList<>();
        for (CommitRecord commit : commits) {
            if (matches(commit, criteria, timeDisplay)) {
                result.add(commit);
            }
        }
        return result;
    }

    private static boolean matches(CommitRecord commit, FilterCriteria criteria, TimeDisplay timeDisplay) {
        return matchesAuthor(commit, criteria)
                && matchesDate(commit, criteria, timeDisplay)
                && matchesMerge(commit, criteria)
                && matchesKeyword(commit, criteria);
    }

    private static boolean matchesAuthor(CommitRecord commit, FilterCriteria criteria) {
        if (criteria.authorEmails().isEmpty()) {
            return true;
        }
        return criteria.authorEmails().contains(commit.authorEmail().toLowerCase(Locale.ROOT));
    }

    /**
     * 日期按显示时区换算（{@link TimeDisplay#displayDate}），起止日都包含在内。
     * 时间未知的提交（1970 年以前）没有日期，设置日期范围时不参与筛选（§3.4.7）。
     */
    private static boolean matchesDate(CommitRecord commit, FilterCriteria criteria, TimeDisplay timeDisplay) {
        if (!criteria.hasDateRange()) {
            return true;
        }
        Optional<LocalDate> date = timeDisplay.displayDate(commit);
        if (date.isEmpty()) {
            return false;
        }
        LocalDate day = date.get();
        if (criteria.from() != null && day.isBefore(criteria.from())) {
            return false;
        }
        return criteria.to() == null || !day.isAfter(criteria.to());
    }

    private static boolean matchesMerge(CommitRecord commit, FilterCriteria criteria) {
        return criteria.includeMerges() || !commit.isMerge();
    }

    /** 关键词不区分大小写地匹配提交说明；是 4 位以上的十六进制时，也匹配哈希前缀。 */
    private static boolean matchesKeyword(CommitRecord commit, FilterCriteria criteria) {
        if (!criteria.hasKeyword()) {
            return true;
        }
        String keyword = criteria.keyword();
        if (commit.subject().toLowerCase(Locale.ROOT).contains(keyword)) {
            return true;
        }
        return HASH_PREFIX.matcher(keyword).matches() && commit.hash().startsWith(keyword);
    }
}
