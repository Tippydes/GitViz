package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.CommitRecord;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 提交作者的汇总（§2.2.3 作者识别、§3.3.3 第 8 步）。
 *
 * <p>以转为小写的邮箱作为作者的唯一依据：同一个人把邮箱写成 {@code Admin@Example.com} 和
 * {@code admin@example.com} 时仍是一位作者。显示名取该邮箱<b>最近一次</b>提交使用的名字，
 * 所以改过名字的人显示的是他现在的名字。
 *
 * <p>传入的提交列表应已按作者时间倒序（打开仓库时就是这个顺序），"最近一次"即列表中第一次出现。
 */
public final class Authors {

    /**
     * 一位作者。
     *
     * @param email       小写邮箱，作为筛选条件的取值
     * @param displayName 最近一次提交使用的名字
     * @param commitCount 该作者的提交数
     */
    public record Summary(String email, String displayName, int commitCount) {
    }

    private Authors() {
    }

    /**
     * 汇总作者，按提交数从多到少排列；数量相同时按显示名排序，保证下拉框的顺序稳定。
     */
    public static List<Summary> summarize(List<CommitRecord> commits) {
        Objects.requireNonNull(commits, "commits");
        Map<String, String> displayNames = new LinkedHashMap<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (CommitRecord commit : commits) {
            String email = commit.authorEmail().toLowerCase(Locale.ROOT);
            // 列表是作者时间倒序，第一次遇到的名字就是最近使用的名字
            displayNames.putIfAbsent(email, displayNameOf(commit, email));
            counts.merge(email, 1, Integer::sum);
        }
        List<Summary> summaries = new ArrayList<>(counts.size());
        counts.forEach((email, count) -> summaries.add(new Summary(email, displayNames.get(email), count)));
        summaries.sort(Comparator.comparingInt(Summary::commitCount).reversed()
                .thenComparing(Summary::displayName));
        return summaries;
    }

    private static String displayNameOf(CommitRecord commit, String email) {
        if (!commit.authorName().isBlank()) {
            return commit.authorName();
        }
        // 没有配置 user.name 时作者名是空串：用邮箱代替，总比下拉框里出现一行空白好
        return email.isEmpty() ? "（未知作者）" : email;
    }
}
