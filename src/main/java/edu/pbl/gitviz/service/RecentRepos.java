package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.RepositoryRecord;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * P1 "最近打开的仓库"列表的排序、过滤与上限（§2.2.1 ③）。
 *
 * <p>规则：置顶的记录排在前面，其余按最近打开时间倒序；已归档的记录不显示；
 * 未置顶的记录最多显示 {@code maxRecent} 条，置顶的不计入上限。纯函数，便于单测。
 */
public final class RecentRepos {

    /** §3.4.2 的 {@code maxRecentRepos} 默认值；实际值来自设置，可在 P8 中修改。 */
    public static final int DEFAULT_MAX_RECENT = 10;

    private static final Comparator<RepositoryRecord> PINNED_FIRST_THEN_NEWEST =
            Comparator.comparing(RepositoryRecord::pinned).reversed()
                    .thenComparing(RepositoryRecord::lastOpenedAt, Comparator.reverseOrder())
                    .thenComparing(RepositoryRecord::displayName);

    private RecentRepos() {
    }

    /**
     * @param records  全部仓库记录
     * @param maxRecent 未置顶记录的上限
     * @param filter    名称或路径的过滤文字，空串表示不过滤
     */
    public static Listing visible(List<RepositoryRecord> records, int maxRecent, String filter) {
        String needle = filter == null ? "" : filter.strip().toLowerCase(Locale.ROOT);
        List<RepositoryRecord> matched = new ArrayList<>();
        for (RepositoryRecord record : records) {
            if (record.archived()) {
                continue;
            }
            if (needle.isEmpty() || matches(record, needle)) {
                matched.add(record);
            }
        }
        matched.sort(PINNED_FIRST_THEN_NEWEST);

        List<RepositoryRecord> visible = new ArrayList<>();
        int nonPinnedShown = 0;
        int nonPinnedTotal = 0;
        for (RepositoryRecord record : matched) {
            if (record.pinned()) {
                visible.add(record);
                continue;
            }
            nonPinnedTotal++;
            if (nonPinnedShown < maxRecent) {
                visible.add(record);
                nonPinnedShown++;
            }
        }
        return new Listing(List.copyOf(visible), nonPinnedShown, nonPinnedTotal, maxRecent);
    }

    private static boolean matches(RepositoryRecord record, String needle) {
        return record.displayName().toLowerCase(Locale.ROOT).contains(needle)
                || record.path().toLowerCase(Locale.ROOT).contains(needle);
    }

    /**
     * 超过上限、应当自动归档的记录（§3.4.3、§3.6⑤）：未置顶里按最近打开时间倒序排好，
     * 第 {@code maxRecent} 条之后的就是"最久没打开"的那些。
     *
     * <p>与 {@link #visible} 用同一套口径：已归档的不算、置顶的不计入上限。
     * 顺序仍是最近的在前，方便调用方按同样的顺序写日志或提示。
     *
     * @param maxRecent 未置顶记录的上限
     * @return 需要归档的记录；没有超出时为空列表
     */
    public static List<RepositoryRecord> excess(List<RepositoryRecord> records, int maxRecent) {
        List<RepositoryRecord> candidates = new ArrayList<>();
        for (RepositoryRecord record : records) {
            if (!record.archived() && !record.pinned()) {
                candidates.add(record);
            }
        }
        candidates.sort(Comparator.comparing(RepositoryRecord::lastOpenedAt, Comparator.reverseOrder())
                .thenComparing(RepositoryRecord::displayName));
        if (candidates.size() <= maxRecent) {
            return List.of();
        }
        return List.copyOf(candidates.subList(maxRecent, candidates.size()));
    }

    /**
     * @param visible        按显示顺序排好的记录
     * @param nonPinnedShown 其中未置顶的条数（用于"已显示 N / 10 条"）
     * @param nonPinnedTotal 过滤后未置顶的总条数
     */
    public record Listing(List<RepositoryRecord> visible, int nonPinnedShown, int nonPinnedTotal, int maxRecent) {
    }
}
