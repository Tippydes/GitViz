package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.AuthorTime;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.FileChange;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 仓库贡献统计服务（§2.2.3、§1.3 表 1）：对当前筛选范围内的提交一次遍历（O(n)）算出全部统计。
 *
 * <p>统计结果随筛选条件与时区显示规则变化而重算，不写入任何磁盘文件（§3.1 表 6）。
 *
 * <p>统计口径：
 * <ul>
 *   <li>作者以小写邮箱识别，显示名取该邮箱最近一次提交使用的名字；</li>
 *   <li>合并提交若在筛选结果中（勾选“包含合并提交”），仅计入提交数与时间分布，不计入增删行与变更文件数；</li>
 *   <li>二进制文件只计入变更文件数，不计入增删行；</li>
 *   <li>作者超过 10 人时只展示前 10 名，其余合并为“其他”，并按合并后的总提交数参与降序排列。</li>
 * </ul>
 */
public final class StatsService {

    public static final int MAX_CHART_AUTHORS = 10;
    public static final String OTHER_AUTHOR_LABEL = "其他";

    private StatsService() {
    }

    /**
     * 对当前筛选结果执行一次遍历统计。
     *
     * @param filteredCommits 已经过 {@link CommitFilter} 筛选的提交列表
     * @param criteria        本次筛选使用的条件（用于确定统计时间跨度的起止边界）
     * @param timeDisplay     时间显示规则（用于将提交换算到显示时区的日期）
     */
    public static Report summarize(List<CommitRecord> filteredCommits, FilterCriteria criteria,
                                   TimeDisplay timeDisplay) {
        Objects.requireNonNull(filteredCommits, "filteredCommits");
        Objects.requireNonNull(criteria, "criteria");
        Objects.requireNonNull(timeDisplay, "timeDisplay");

        int totalCommits = 0;
        int mergeCommits = 0;
        long totalAdditions = 0;
        long totalDeletions = 0;
        long totalFilesChanged = 0;
        long binaryFilesChanged = 0;
        LocalDate minCommitDate = null;
        LocalDate maxCommitDate = null;

        Map<String, AuthorAccumulator> authors = new LinkedHashMap<>();
        Map<LocalDate, Integer> countsByDay = new HashMap<>();

        for (CommitRecord commit : filteredCommits) {
            totalCommits++;
            if (commit.isMerge()) {
                mergeCommits++;
            } else {
                for (FileChange change : commit.fileChanges()) {
                    totalFilesChanged++;
                    if (change.binary()) {
                        binaryFilesChanged++;
                    } else {
                        totalAdditions += change.additions();
                        totalDeletions += change.deletions();
                    }
                }
            }

            String email = commit.authorEmail().toLowerCase(Locale.ROOT);
            String candidateName = Authors.displayNameOf(commit, email);
            AuthorAccumulator acc = authors.get(email);
            if (acc == null) {
                authors.put(email, new AuthorAccumulator(email, candidateName, commit.authorTime().orElse(null)));
            } else {
                acc.record(candidateName, commit.authorTime().orElse(null));
            }

            Optional<LocalDate> displayDate = timeDisplay.displayDate(commit);
            if (displayDate.isPresent()) {
                LocalDate day = displayDate.get();
                if (minCommitDate == null || day.isBefore(minCommitDate)) {
                    minCommitDate = day;
                }
                if (maxCommitDate == null || day.isAfter(maxCommitDate)) {
                    maxCommitDate = day;
                }
                countsByDay.merge(day, 1, Integer::sum);
            }
        }

        LocalDate spanStart = criteria.from() != null ? criteria.from() : minCommitDate;
        LocalDate spanEnd = criteria.to() != null ? criteria.to() : maxCommitDate;
        long spanDays = 0;
        if (spanStart == null || spanEnd == null || spanStart.isAfter(spanEnd)) {
            spanStart = null;
            spanEnd = null;
        } else {
            spanDays = ChronoUnit.DAYS.between(spanStart, spanEnd) + 1;
        }

        List<AuthorBar> authorBars = buildAuthorBars(authors, totalCommits);
        TimeGranularity recommended = TimeGranularity.recommendedFor(spanDays);

        return new Report(
                totalCommits,
                mergeCommits,
                authors.size(),
                spanStart,
                spanEnd,
                spanDays,
                countsByDay.size(),
                totalAdditions,
                totalDeletions,
                totalFilesChanged,
                binaryFilesChanged,
                authorBars,
                recommended);
    }

    private static List<AuthorBar> buildAuthorBars(Map<String, AuthorAccumulator> authors, int totalCommits) {
        if (authors.isEmpty()) {
            return List.of();
        }
        List<AuthorAccumulator> sorted = new ArrayList<>(authors.values());
        sorted.sort(Comparator.comparingInt(AuthorAccumulator::commitCount).reversed()
                .thenComparing(AuthorAccumulator::displayName)
                .thenComparing(AuthorAccumulator::email));

        int topLimit = Math.min(MAX_CHART_AUTHORS, sorted.size());
        List<AuthorAccumulator> top = sorted.subList(0, topLimit);
        boolean hasOther = sorted.size() > MAX_CHART_AUTHORS;

        List<String> labels = disambiguateLabels(top, hasOther);
        List<AuthorBar> bars = new ArrayList<>(topLimit + (hasOther ? 1 : 0));
        for (int i = 0; i < topLimit; i++) {
            AuthorAccumulator author = top.get(i);
            bars.add(new AuthorBar(
                    labels.get(i),
                    author.displayName(),
                    author.email(),
                    author.commitCount(),
                    sharePercent(author.commitCount(), totalCommits),
                    false,
                    1));
        }
        if (hasOther) {
            int otherCommits = 0;
            for (int i = MAX_CHART_AUTHORS; i < sorted.size(); i++) {
                otherCommits += sorted.get(i).commitCount();
            }
            int otherAuthors = sorted.size() - MAX_CHART_AUTHORS;
            bars.add(new AuthorBar(
                    OTHER_AUTHOR_LABEL,
                    OTHER_AUTHOR_LABEL,
                    null,
                    otherCommits,
                    sharePercent(otherCommits, totalCommits),
                    true,
                    otherAuthors));
            // 超过 10 人合并为“其他”后，“其他”按合并总提交数参与降序排列；同分时真实作者排在“其他”之前
            bars.sort(Comparator.comparingInt(AuthorBar::commitCount).reversed()
                    .thenComparing(AuthorBar::other)
                    .thenComparing(AuthorBar::label));
        }
        return List.copyOf(bars);
    }

    private static List<String> disambiguateLabels(List<AuthorAccumulator> top, boolean hasOther) {
        Map<String, Integer> nameCounts = new HashMap<>();
        for (AuthorAccumulator author : top) {
            nameCounts.merge(author.displayName(), 1, Integer::sum);
        }
        Map<String, Integer> prefixCounts = new HashMap<>();
        for (AuthorAccumulator author : top) {
            if (needsDisambiguation(author.displayName(), nameCounts, hasOther)) {
                prefixCounts.merge(author.displayName() + "\0" + emailPrefix(author.email()), 1, Integer::sum);
            }
        }
        Set<String> usedLabels = new HashSet<>();
        if (hasOther) {
            usedLabels.add(OTHER_AUTHOR_LABEL);
        }
        List<String> labels = new ArrayList<>(top.size());
        for (AuthorAccumulator author : top) {
            String base = author.displayName();
            String label = base;
            if (needsDisambiguation(base, nameCounts, hasOther)) {
                String prefix = emailPrefix(author.email());
                int samePrefix = prefixCounts.getOrDefault(base + "\0" + prefix, 0);
                String qualifier = !prefix.isEmpty() && samePrefix == 1 ? prefix : author.email();
                if (!qualifier.isEmpty()) {
                    label = base + " (" + qualifier + ")";
                }
            }
            if (!usedLabels.add(label) && !author.email().isEmpty()) {
                label = base + " (" + author.email() + ")";
                usedLabels.add(label);
            }
            labels.add(label);
        }
        return labels;
    }

    private static boolean needsDisambiguation(String displayName, Map<String, Integer> nameCounts, boolean hasOther) {
        return nameCounts.getOrDefault(displayName, 0) > 1
                || (hasOther && OTHER_AUTHOR_LABEL.equals(displayName));
    }

    private static String emailPrefix(String email) {
        int at = email.indexOf('@');
        return at > 0 ? email.substring(0, at) : email;
    }

    private static double sharePercent(int count, int totalCommits) {
        return totalCommits <= 0 ? 0.0 : count * 100.0 / totalCommits;
    }

    private static final class AuthorAccumulator {
        private final String email;
        private String displayName;
        private AuthorTime latestTime;
        private int commitCount = 1;

        AuthorAccumulator(String email, String displayName, AuthorTime latestTime) {
            this.email = email;
            this.displayName = displayName;
            this.latestTime = latestTime;
        }

        void record(String candidateName, AuthorTime time) {
            commitCount++;
            if (time != null && (latestTime == null || time.epochSecond() > latestTime.epochSecond())) {
                latestTime = time;
                displayName = candidateName;
            }
        }

        String email() {
            return email;
        }

        String displayName() {
            return displayName;
        }

        int commitCount() {
            return commitCount;
        }
    }

    /**
     * 作者提交次数柱状图条目（前 10 名或合并后的“其他”）。
     *
     * @param label             图表中用于展示与区分的类目标签（重名时自动附邮箱前缀消歧）
     * @param displayName       原始显示名
     * @param email             小写邮箱；合并项“其他”为 null
     * @param commitCount       提交次数
     * @param sharePercent      占当前统计总提交数的百分比（0～100）
     * @param other             是否为超过 10 人合并出的“其他”项
     * @param mergedAuthorCount 合并的作者人数（真实作者为 1，“其他”为被合并的作者数）
     */
    public record AuthorBar(String label, String displayName, String email, int commitCount,
                            double sharePercent, boolean other, int mergedAuthorCount) {
    }

    /**
     * 统计结果快照，不可变。
     *
     * @param totalCommits        统计范围内的提交总数（若筛选勾选了合并提交则包含合并提交）
     * @param mergeCommits        其中的合并提交数
     * @param authorCount         参与作者总数（按小写邮箱去重）
     * @param spanStart           统计时间跨度的起始日期（无可定界日期时为 null）
     * @param spanEnd             统计时间跨度的结束日期（无可定界日期时为 null）
     * @param spanDays            时间跨度天数（含首尾日历日；无可定界日期时为 0）
     * @param activeDays          有提交的活跃天数
     * @param totalAdditions      非合并提交的新增行数合计（不含二进制文件）
     * @param totalDeletions      非合并提交的删除行数合计（不含二进制文件）
     * @param totalFilesChanged   非合并提交的变更文件次数合计（含二进制文件）
     * @param binaryFilesChanged  非合并提交中的二进制文件变更次数
     * @param authorBars          柱状图作者条列表（前 10 名及可能存在的“其他”）
     * @param recommendedGranularity 根据时间跨度推荐的折线图默认粒度
     */
    public record Report(int totalCommits, int mergeCommits, int authorCount,
                         LocalDate spanStart, LocalDate spanEnd, long spanDays, int activeDays,
                         long totalAdditions, long totalDeletions,
                         long totalFilesChanged, long binaryFilesChanged,
                         List<AuthorBar> authorBars, TimeGranularity recommendedGranularity) {

        public Report {
            authorBars = List.copyOf(authorBars);
            Objects.requireNonNull(recommendedGranularity, "recommendedGranularity");
        }

        public boolean isEmpty() {
            return totalCommits == 0;
        }
    }
}
