package edu.pbl.gitviz.service;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * P6 书签笔记页的搜索、标签筛选与排序（§2.2.5 ①）。
 *
 * <p>纯函数：不依赖 JavaFX，也不读写文件，便于脱离界面单测。搜索同时命中笔记与提交说明；
 * 标签筛选不区分大小写，与标签去重规则（§3.4.5）保持一致。
 *
 * @param keyword 搜索词，去除首尾空白；空串表示不限
 * @param tag     选中的标签；null 表示"全部标签"
 * @param sort    排序方式，null 按最近更新
 */
public record BookmarkQuery(String keyword, String tag, Sort sort) {

    /** 工具栏右侧的三种排序方式（§2.2.5 ①）。 */
    public enum Sort {
        UPDATED("最近更新"),
        COMMIT_TIME("提交时间"),
        CREATED("创建时间");

        private final String label;

        Sort(String label) {
            this.label = label;
        }

        /** 下拉框中显示的中文名称。 */
        public String label() {
            return label;
        }
    }

    public BookmarkQuery {
        keyword = keyword == null ? "" : keyword.strip();
        tag = tag == null || tag.isBlank() ? null : tag.strip();
        sort = sort == null ? Sort.UPDATED : sort;
    }

    /** 不限条件的查询：按最近更新排序。 */
    public static BookmarkQuery all() {
        return new BookmarkQuery("", null, Sort.UPDATED);
    }

    /** 按当前条件筛选并排序，返回新的不可变列表。 */
    public List<BookmarkEntry> apply(List<BookmarkEntry> entries) {
        Objects.requireNonNull(entries, "entries");
        List<BookmarkEntry> matched = new ArrayList<>();
        for (BookmarkEntry entry : entries) {
            if (matches(entry)) {
                matched.add(entry);
            }
        }
        matched.sort(comparator());
        return List.copyOf(matched);
    }

    /** 这条书签是否同时满足关键词与标签条件。 */
    public boolean matches(BookmarkEntry entry) {
        Objects.requireNonNull(entry, "entry");
        if (tag != null && entry.bookmark().tags().stream().noneMatch(tag::equalsIgnoreCase)) {
            return false;
        }
        if (keyword.isEmpty()) {
            return true;
        }
        String needle = keyword.toLowerCase(Locale.ROOT);
        return contains(entry.bookmark().note(), needle) || contains(entry.subject(), needle);
    }

    private Comparator<BookmarkEntry> comparator() {
        return switch (sort) {
            case UPDATED -> Comparator.<BookmarkEntry, OffsetDateTime>comparing(
                    entry -> entry.bookmark().updatedAt()).reversed();
            case CREATED -> Comparator.<BookmarkEntry, OffsetDateTime>comparing(
                    entry -> entry.bookmark().createdAt()).reversed();
            case COMMIT_TIME -> BookmarkQuery::compareCommitTimeDesc;
        };
    }

    /** 提交时间倒序；时间未知（null）的排在最后（§3.4.5 commitTimeSnapshot 可为 null）。 */
    private static int compareCommitTimeDesc(BookmarkEntry left, BookmarkEntry right) {
        OffsetDateTime a = left.bookmark().commitTimeSnapshot();
        OffsetDateTime b = right.bookmark().commitTimeSnapshot();
        if (a == null && b == null) {
            return 0;
        }
        if (a == null) {
            return 1;
        }
        if (b == null) {
            return -1;
        }
        return b.compareTo(a);
    }

    private static boolean contains(String text, String lowerCaseNeedle) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(lowerCaseNeedle);
    }
}
