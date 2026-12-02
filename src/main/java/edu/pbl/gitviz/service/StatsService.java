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
 *   <li>作者超过 10 人时只展示前 10 名，其余合并为“其他”，并按合并后的总提交数参与降序排列；</li>
 *   <li>时间跨度优先取筛选起止日期（未限定端取实际提交首尾），天数按含首尾日历日计算。</li>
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
     * @param filteredCommits 提交列表（通常已经过 {@link CommitFilter} 筛选）；若列表中仍含合并提交而
     *                        {@code criteria.includeMerges()} 为 {@code false}，此处也会按口径跳过
     * @param criteria        本次筛选使用的条件（用于确定是否包含合并提交及统计时间跨度的起止边界）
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
            if (commit.isMerge() && !criteria.includeMerges()) {
                continue;
            }
            totalCommits++;
            long commitAdditions = 0;
            long commitDeletions = 0;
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
                        commitAdditions += change.additions();
                        commitDeletions += change.deletions();
                    }
                }
            }

            String email = commit.authorEmail().toLowerCase(Locale.ROOT);
            String candidateName = Authors.displayNameOf(commit, email);
            AuthorAccumulator acc = authors.get(email);
            if (acc == null) {
                authors.put(email, new AuthorAccumulator(
                        email, candidateName, commit.authorTime().orElse(null), commitAdditions, commitDeletions));
            } else {
                acc.record(candidateName, commit.authorTime().orElse(null), commitAdditions, commitDeletions);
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

        List<AuthorAccumulator> sortedAuthors = sortAuthors(authors);
        List<AuthorBar> authorBars = buildAuthorBars(sortedAuthors, totalCommits);
        List<AuthorDetail> authorDetails = buildAuthorDetails(sortedAuthors, totalCommits);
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
                authorDetails,
                recommended,
                countsByDay);
    }

    /**
     * 用一句话说明当前统计范围：作者、时间范围、是否包含合并提交及可选关键词（§2.2.3 ①）。
     */
    public static String describeScope(DateRange dateRange, FilterCriteria criteria,
                                       List<Authors.Summary> repoAuthors) {
        Objects.requireNonNull(dateRange, "dateRange");
        Objects.requireNonNull(criteria, "criteria");
        Objects.requireNonNull(repoAuthors, "repoAuthors");

        List<String> parts = new ArrayList<>(4);
        parts.add(describeAuthors(criteria.authorEmails(), repoAuthors));
        parts.add(describeDateRange(dateRange, criteria));
        parts.add(criteria.includeMerges() ? "含合并提交" : "不含合并提交");
        if (criteria.hasKeyword()) {
            parts.add("关键词“" + criteria.keyword() + "”");
        }
        return String.join(" · ", parts);
    }

    private static String describeAuthors(Set<String> emails, List<Authors.Summary> repoAuthors) {
        if (emails.isEmpty()) {
            return "全部作者";
        }
        if (emails.size() == 1) {
            String target = emails.iterator().next();
            for (Authors.Summary author : repoAuthors) {
                if (author.email().equals(target)) {
                    return "作者：" + author.displayName();
                }
            }
            return "作者：" + target;
        }
        return emails.size() + " 位作者";
    }

    private static String describeDateRange(DateRange dateRange, FilterCriteria criteria) {
        if (dateRange == DateRange.ALL || !criteria.hasDateRange()) {
            return "全部时间";
        }
        LocalDate from = criteria.from();
        LocalDate to = criteria.to();
        if (dateRange.isRelative() && from != null && to != null) {
            return dateRange.label() + "（" + from + " ~ " + to + "）";
        }
        if (from != null && to != null) {
            return "自定义（" + from + " ~ " + to + "）";
        }
        if (from != null) {
            return "自定义（" + from + " 起）";
        }
        return "自定义（截至 " + to + "）";
    }

    private static List<AuthorAccumulator> sortAuthors(Map<String, AuthorAccumulator> authors) {
        if (authors.isEmpty()) {
            return List.of();
        }
        List<AuthorAccumulator> sorted = new ArrayList<>(authors.values());
        sorted.sort(Comparator.comparingInt(AuthorAccumulator::commitCount).reversed()
                .thenComparing(AuthorAccumulator::displayName)
                .thenComparing(AuthorAccumulator::email));
        return sorted;
    }

    private static List<AuthorBar> buildAuthorBars(List<AuthorAccumulator> sorted, int totalCommits) {
        if (sorted.isEmpty()) {
            return List.of();
        }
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
                    1,
                    author.additions(),
                    author.deletions()));
        }
        if (hasOther) {
            int otherCommits = 0;
            long otherAdditions = 0;
            long otherDeletions = 0;
            for (int i = MAX_CHART_AUTHORS; i < sorted.size(); i++) {
                AuthorAccumulator tail = sorted.get(i);
                otherCommits += tail.commitCount();
                otherAdditions += tail.additions();
                otherDeletions += tail.deletions();
            }
            int otherAuthors = sorted.size() - MAX_CHART_AUTHORS;
            bars.add(new AuthorBar(
                    OTHER_AUTHOR_LABEL,
                    OTHER_AUTHOR_LABEL,
                    null,
                    otherCommits,
                    sharePercent(otherCommits, totalCommits),
                    true,
                    otherAuthors,
                    otherAdditions,
                    otherDeletions));
            // 超过 10 人合并为“其他”后，“其他”按合并总提交数参与降序排列；同分时真实作者排在“其他”之前
            bars.sort(Comparator.comparingInt(AuthorBar::commitCount).reversed()
                    .thenComparing(AuthorBar::other)
                    .thenComparing(AuthorBar::label));
        }
        return List.copyOf(bars);
    }

    private static List<AuthorDetail> buildAuthorDetails(List<AuthorAccumulator> sorted, int totalCommits) {
        if (sorted.isEmpty()) {
            return List.of();
        }
        List<String> labels = disambiguateLabels(sorted, false);
        List<AuthorDetail> details = new ArrayList<>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            AuthorAccumulator author = sorted.get(i);
            details.add(new AuthorDetail(
                    labels.get(i),
                    author.displayName(),
                    author.email(),
                    author.commitCount(),
                    sharePercent(author.commitCount(), totalCommits),
                    author.additions(),
                    author.deletions(),
                    Optional.ofNullable(author.latestTime())));
        }
        return List.copyOf(details);
    }

    private static List<String> disambiguateLabels(List<AuthorAccumulator> top, boolean hasOther) {
        Map<String, Integer> nameCounts = new HashMap<>();
        for (AuthorAccumulator author : top) {
            nameCounts.merge(author.displayName(), 1, Integer::sum);
        }
        Map<NamePrefixKey, Integer> prefixCounts = new HashMap<>();
        for (AuthorAccumulator author : top) {
            if (needsDisambiguation(author.displayName(), nameCounts, hasOther)) {
                prefixCounts.merge(new NamePrefixKey(author.displayName(), emailPrefix(author.email())), 1, Integer::sum);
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
                int samePrefix = prefixCounts.getOrDefault(new NamePrefixKey(base, prefix), 0);
                String qualifier = !prefix.isEmpty() && samePrefix == 1 ? prefix : author.email();
                label = base + " (" + (qualifier.isEmpty() ? "无邮箱" : qualifier) + ")";
            }
            if (!usedLabels.add(label)) {
                String fallbackQualifier = author.email().isEmpty() ? "无邮箱" : author.email();
                String candidate = base + " (" + fallbackQualifier + ")";
                int suffix = 2;
                while (!usedLabels.add(candidate)) {
                    candidate = base + " (" + fallbackQualifier + " #" + suffix++ + ")";
                }
                label = candidate;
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

    private record NamePrefixKey(String displayName, String prefix) {
    }

    private static final class AuthorAccumulator {
        private final String email;
        private String displayName;
        private AuthorTime latestTime;
        private int commitCount = 1;
        private long additions;
        private long deletions;

        AuthorAccumulator(String email, String displayName, AuthorTime latestTime, long additions, long deletions) {
            this.email = email;
            this.displayName = displayName;
            this.latestTime = latestTime;
            this.additions = additions;
            this.deletions = deletions;
        }

        void record(String candidateName, AuthorTime time, long added, long deleted) {
            commitCount++;
            additions += added;
            deletions += deleted;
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

        AuthorTime latestTime() {
            return latestTime;
        }

        int commitCount() {
            return commitCount;
        }

        long additions() {
            return additions;
        }

        long deletions() {
            return deletions;
        }
    }

    /**
     * 作者提交次数柱状图 / 增删行堆叠条形图条目（前 10 名或合并后的“其他”）。
     *
     * @param label             图表中用于展示与区分的类目标签（重名时自动附邮箱前缀消歧）
     * @param displayName       原始显示名
     * @param email             小写邮箱；合并项“其他”为 null
     * @param commitCount       提交次数
     * @param sharePercent      占当前统计总提交数的百分比（0～100）
     * @param other             是否为超过 10 人合并出的“其他”项
     * @param mergedAuthorCount 合并的作者人数（真实作者为 1，“其他”为被合并的作者数）
     * @param additions         新增行数（不含合并提交与二进制文件）
     * @param deletions         删除行数（不含合并提交与二进制文件）
     */
    public record AuthorBar(String label, String displayName, String email, int commitCount,
                            double sharePercent, boolean other, int mergedAuthorCount,
                            long additions, long deletions) {

        public AuthorBar(String label, String displayName, String email, int commitCount,
                         double sharePercent, boolean other, int mergedAuthorCount) {
            this(label, displayName, email, commitCount, sharePercent, other, mergedAuthorCount, 0L, 0L);
        }

        public long totalChangedLines() {
            return additions + deletions;
        }
    }

    /**
     * 作者明细表中的一位作者（包含当前筛选范围内的全部作者，不合并“其他”，§2.2.3 ⑥）。
     *
     * @param label            表格中展示的作者名（重名时自动附邮箱前缀消歧）
     * @param displayName      原始显示名
     * @param email            小写邮箱（可能为空串）
     * @param commitCount      提交次数
     * @param sharePercent     占当前统计总提交数的百分比（0～100）
     * @param additions        新增行数（不含合并提交与二进制文件）
     * @param deletions        删除行数（不含合并提交与二进制文件）
     * @param latestCommitTime 最近一次提交的作者时间；该作者全部提交时间均未知时为 empty
     */
    public record AuthorDetail(String label, String displayName, String email, int commitCount,
                               double sharePercent, long additions, long deletions,
                               Optional<AuthorTime> latestCommitTime) {

        public AuthorDetail {
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(displayName, "displayName");
            Objects.requireNonNull(email, "email");
            Objects.requireNonNull(latestCommitTime, "latestCommitTime");
        }

        public long totalChangedLines() {
            return additions + deletions;
        }
    }

    /**
     * 时间分布折线图中的一个连续时间桶，空档的提交数为 0（§2.2.3 ④）。
     *
     * @param startDate   时间桶的起始日期（按日为当天，按周为周一，按月为当月 1 日）
     * @param commitCount 该时间段内的提交数
     */
    public record TimeBucket(LocalDate startDate, int commitCount) {
    }

    /**
     * 统计结果快照，不可变。折线图序列基于一次遍历收集的按日计数按需生成，避免重复扫描提交列表。
     */
    public static final class Report {

        private final int totalCommits;
        private final int mergeCommits;
        private final int authorCount;
        private final LocalDate spanStart;
        private final LocalDate spanEnd;
        private final long spanDays;
        private final int activeDays;
        private final long totalAdditions;
        private final long totalDeletions;
        private final long totalFilesChanged;
        private final long binaryFilesChanged;
        private final List<AuthorBar> authorBars;
        private final List<AuthorDetail> authorDetails;
        private final TimeGranularity recommendedGranularity;
        private final Map<LocalDate, Integer> countsByDay;

        private Report(int totalCommits, int mergeCommits, int authorCount,
                       LocalDate spanStart, LocalDate spanEnd, long spanDays, int activeDays,
                       long totalAdditions, long totalDeletions,
                       long totalFilesChanged, long binaryFilesChanged,
                       List<AuthorBar> authorBars, List<AuthorDetail> authorDetails,
                       TimeGranularity recommendedGranularity,
                       Map<LocalDate, Integer> countsByDay) {
            this.totalCommits = totalCommits;
            this.mergeCommits = mergeCommits;
            this.authorCount = authorCount;
            this.spanStart = spanStart;
            this.spanEnd = spanEnd;
            this.spanDays = spanDays;
            this.activeDays = activeDays;
            this.totalAdditions = totalAdditions;
            this.totalDeletions = totalDeletions;
            this.totalFilesChanged = totalFilesChanged;
            this.binaryFilesChanged = binaryFilesChanged;
            this.authorBars = List.copyOf(authorBars);
            this.authorDetails = List.copyOf(authorDetails);
            this.recommendedGranularity = Objects.requireNonNull(recommendedGranularity, "recommendedGranularity");
            this.countsByDay = Map.copyOf(countsByDay);
        }

        public int totalCommits() {
            return totalCommits;
        }

        public int mergeCommits() {
            return mergeCommits;
        }

        public int authorCount() {
            return authorCount;
        }

        public LocalDate spanStart() {
            return spanStart;
        }

        public LocalDate spanEnd() {
            return spanEnd;
        }

        public long spanDays() {
            return spanDays;
        }

        public int activeDays() {
            return activeDays;
        }

        public long totalAdditions() {
            return totalAdditions;
        }

        public long totalDeletions() {
            return totalDeletions;
        }

        public long totalFilesChanged() {
            return totalFilesChanged;
        }

        public long binaryFilesChanged() {
            return binaryFilesChanged;
        }

        public List<AuthorBar> authorBars() {
            return authorBars;
        }

        public List<AuthorDetail> authorDetails() {
            return authorDetails;
        }

        public TimeGranularity recommendedGranularity() {
            return recommendedGranularity;
        }

        public boolean isEmpty() {
            return totalCommits == 0;
        }

        /**
         * 生成指定时间粒度的连续时间分布序列（没有提交的时间段补 0）。
         */
        public List<TimeBucket> timeline(TimeGranularity granularity) {
            Objects.requireNonNull(granularity, "granularity");
            if (spanStart == null || spanEnd == null) {
                return List.of();
            }
            LocalDate firstBucket = granularity.bucketStart(spanStart);
            LocalDate lastBucket = granularity.bucketStart(spanEnd);
            Map<LocalDate, Integer> bucketCounts = new HashMap<>();
            for (Map.Entry<LocalDate, Integer> entry : countsByDay.entrySet()) {
                LocalDate bucket = granularity.bucketStart(entry.getKey());
                bucketCounts.merge(bucket, entry.getValue(), Integer::sum);
            }
            List<TimeBucket> buckets = new ArrayList<>();
            for (LocalDate cur = firstBucket; !cur.isAfter(lastBucket); cur = granularity.nextBucket(cur)) {
                buckets.add(new TimeBucket(cur, bucketCounts.getOrDefault(cur, 0)));
            }
            return List.copyOf(buckets);
        }
    }
}
