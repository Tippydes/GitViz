package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.CommitRecord;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 时间线视图的按日分组（§2.2.2 ④）：用 {@link TimeDisplay#displayDate} 把提交归到显示时区的日期组，
 * 时间未知的提交归到"未知"一组。纯逻辑、无界面依赖，可脱离界面单测。
 *
 * <p>输入按作者时间倒序排列（与 {@link RepositorySession#commits()} 一致），输出保持组内相对顺序。
 * 同一显示日期的提交即使被其他时区的提交隔开，也归并到同一组（按该日期首次出现的位置）；
 * 时间未知的提交统一放到最后。合并提交不单独处理，由界面用 {@link CommitRecord#isMerge()} 画空心节点。
 */
public final class TimelineGroups {

    /** 时间未知的提交所在分组的标题（§3.4.7：时间未知的提交排在最后）。 */
    public static final String UNKNOWN_TITLE = TimeDisplay.UNKNOWN;

    private TimelineGroups() {
    }

    /** 一天的提交；{@code date} 为空表示"未知"组。 */
    public record Group(LocalDate date, List<CommitRecord> commits) {

        public Group {
            commits = List.copyOf(commits);
        }

        public String title() {
            return date == null ? UNKNOWN_TITLE : date.toString();
        }

        public boolean isUnknown() {
            return date == null;
        }
    }

    /** 时间线的一个可见行：日期标题或一条提交。界面用 ListView 虚拟化渲染这些行。 */
    public sealed interface Row permits DateRow, CommitRow {
    }

    /** 日期分组标题行。 */
    public record DateRow(LocalDate date, String title) implements Row {
    }

    /** 提交行；{@code first} / {@code last} 标记在本组内的位置，供界面画竖线的起止。 */
    public record CommitRow(CommitRecord commit, boolean first, boolean last) implements Row {
    }

    /** 把分组摊平成线性行序列，供 ListView 直接渲染。 */
    public static List<Row> rows(List<Group> groups) {
        Objects.requireNonNull(groups, "groups");
        List<Row> rows = new ArrayList<>();
        for (Group group : groups) {
            rows.add(new DateRow(group.date(), group.title()));
            List<CommitRecord> commits = group.commits();
            for (int i = 0; i < commits.size(); i++) {
                rows.add(new CommitRow(commits.get(i), i == 0, i == commits.size() - 1));
            }
        }
        return List.copyOf(rows);
    }

    /**
     * 按显示时区把提交分到各日期组。
     *
     * @param commits 已按显示顺序（作者时间倒序）排列的提交
     * @param display 时间显示规则；决定日期按提交者时区还是本机时区换算
     */
    public static List<Group> group(List<CommitRecord> commits, TimeDisplay display) {
        Objects.requireNonNull(commits, "commits");
        Objects.requireNonNull(display, "display");

        // 提交按绝对时间倒序，但显示时区下的日期可能交错（§2.2.2 ④）。
        // 按日期聚合而不是按相邻项切组，避免同一天出现两个日期标题。
        Map<LocalDate, List<CommitRecord>> byDate = new LinkedHashMap<>();
        List<CommitRecord> unknown = new ArrayList<>();
        for (CommitRecord commit : commits) {
            LocalDate date = display.displayDate(commit).orElse(null);
            if (date == null) {
                unknown.add(commit);
            } else {
                byDate.computeIfAbsent(date, key -> new ArrayList<>()).add(commit);
            }
        }

        List<Group> groups = new ArrayList<>();
        for (Map.Entry<LocalDate, List<CommitRecord>> entry : byDate.entrySet()) {
            groups.add(new Group(entry.getKey(), entry.getValue()));
        }
        if (!unknown.isEmpty()) {
            groups.add(new Group(null, unknown));
        }
        return List.copyOf(groups);
    }
}
