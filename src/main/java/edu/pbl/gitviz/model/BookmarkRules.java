package edu.pbl.gitviz.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 书签的纯校验与规范化规则（§3.4.5 表 13）。
 *
 * <p>规则集中在这里，持久化加载与 P7 保存共用同一份实现，避免两处阈值漂移。
 */
public final class BookmarkRules {

    public static final int MAX_TAGS = 5;
    public static final int MAX_TAG_LENGTH = 20;
    public static final int MAX_NOTE_LENGTH = 2000;
    public static final int MAX_SUBJECT_SNAPSHOT_LENGTH = 200;
    public static final int MAX_AUTHOR_SNAPSHOT_LENGTH = 100;

    private BookmarkRules() {
    }

    /**
     * 规范化用户输入的标签：去掉首尾空白，并按不区分大小写的规则去重。
     *
     * @throws IllegalArgumentException 标签为空、超过 20 字、含逗号或换行、超过 5 个，或仅大小写不同
     */
    public static List<String> normalizeTags(List<String> rawTags) {
        Objects.requireNonNull(rawTags, "rawTags");
        if (rawTags.size() > MAX_TAGS) {
            throw new IllegalArgumentException("每个书签最多 " + MAX_TAGS + " 个标签");
        }
        List<String> normalized = new ArrayList<>(rawTags.size());
        Set<String> seen = new HashSet<>();
        for (String raw : rawTags) {
            if (raw != null && (raw.contains("\n") || raw.contains("\r"))) {
                throw new IllegalArgumentException("标签不能包含换行");
            }
            String tag = raw == null ? "" : raw.strip();
            String problem = tagProblem(tag);
            if (problem != null) {
                throw new IllegalArgumentException(problem);
            }
            String key = tag.toLowerCase(Locale.ROOT);
            if (!seen.add(key)) {
                throw new IllegalArgumentException("标签不能重复（不区分大小写）：" + tag);
            }
            normalized.add(tag);
        }
        return List.copyOf(normalized);
    }

    /**
     * 把一批标签按不区分大小写去重、再按字典序排序，保留每种写法首次出现的那一个。
     *
     * <p>P6 的标签筛选栏（按当前仓库的书签）与 P7 的标签建议（按服务层已有的书签）用的是同一条
     * 规则，放在这里让两处结果不会在"ABC 与 abc 算不算同一个"上出现分歧。
     */
    public static List<String> distinctSortedTags(Collection<String> tags) {
        Objects.requireNonNull(tags, "tags");
        Map<String, String> byKey = new LinkedHashMap<>();
        for (String tag : tags) {
            if (tag != null && !tag.isBlank()) {
                byKey.putIfAbsent(tag.toLowerCase(Locale.ROOT), tag);
            }
        }
        return byKey.values().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    /** @return 不合格时的中文说明；合格时返回 null */
    public static String tagProblem(String tag) {        if (tag == null || tag.isBlank()) {
            return "标签不能为空";
        }
        if (tag.length() > MAX_TAG_LENGTH) {
            return "每个标签最多 " + MAX_TAG_LENGTH + " 字，当前 " + tag.length() + " 字";
        }
        if (tag.contains(",")) {
            return "标签不能包含逗号";
        }
        if (tag.contains("\n") || tag.contains("\r")) {
            return "标签不能包含换行";
        }
        return null;
    }

    /** @return 不合格时的中文说明；合格时返回 null */
    public static String noteProblem(String note) {        String value = note == null ? "" : note;
        if (value.length() > MAX_NOTE_LENGTH) {
            return "笔记最多 " + MAX_NOTE_LENGTH + " 字，当前 " + value.length() + " 字";
        }
        return null;
    }

    /** 创建书签快照时截断过长文字；null 原样返回。 */
    public static String truncateSnapshot(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
