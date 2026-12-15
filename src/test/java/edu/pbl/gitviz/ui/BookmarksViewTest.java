package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitBookmark;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.service.BookmarkEntry;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P6 卡片上笔记预览的纯逻辑（§2.2.5 ②：显示笔记第一行，过长截断），
 * 以及"仅看有效书签"开关的视图层过滤。
 */
class BookmarksViewTest {

    private static final String REPO_ID = "3c9e5d1a-7f42-4b8e-9a61-2d5f0c7e8b14";

    @Test
    void previewTakesOnlyTheFirstLine() {
        assertEquals("先用 rev-parse --verify HEAD", BookmarksView.notePreview(
                "先用 rev-parse --verify HEAD\n复习点：空仓库没有 HEAD", 100));
        assertEquals("第一行", BookmarksView.notePreview("第一行\r\n第二行", 100));
        assertEquals("只有一行", BookmarksView.notePreview("  只有一行  ", 100));
    }

    @Test
    void previewTruncatesLongLinesWithAnEllipsis() {
        assertEquals("0123456789…", BookmarksView.notePreview("0123456789abcdef", 10));
        assertEquals("0123456789", BookmarksView.notePreview("0123456789", 10), "正好等于上限时不截断");
    }

    @Test
    void blankNotesHaveNoPreview() {
        assertEquals("", BookmarksView.notePreview(null, 100));
        assertEquals("", BookmarksView.notePreview("", 100));
        assertEquals("", BookmarksView.notePreview("  \n ", 100));
        assertEquals("", BookmarksView.notePreview("任意内容", 0));
    }

    @Test
    void onlyValidSwitchHidesDanglingBookmarksWithoutDeletingThem() {
        BookmarkEntry valid = entry("a".repeat(40), true);
        BookmarkEntry dangling = entry("b".repeat(40), false);

        assertEquals(List.of(valid, dangling), BookmarksView.visibleEntries(List.of(valid, dangling), false),
                "开关关闭（默认）时失效书签照常列出，用户才知道有历史被改写");
        assertEquals(List.of(valid), BookmarksView.visibleEntries(List.of(valid, dangling), true),
                "开关打开时只留提交仍在历史中的书签");
        assertEquals(List.of(valid, dangling), BookmarksView.visibleEntries(List.of(valid, dangling), false),
                "再关掉开关，失效书签立即回到列表——过滤只决定显示，不删除记录");
    }

    @Test
    void onlyValidSwitchKeepsTheSourceListUntouched() {
        BookmarkEntry dangling = entry("c".repeat(40), false);
        List<BookmarkEntry> source = List.of(dangling);

        List<BookmarkEntry> filtered = BookmarksView.visibleEntries(source, true);

        assertTrue(filtered.isEmpty());
        assertEquals(List.of(dangling), source, "源列表不能被过滤改写，否则关掉开关要重新读盘");
        assertNotSame(source, filtered, "返回新列表，不被下游修改影响");
    }

    @Test
    void noMatchHintMentionsTurningOffTheOnlyValidSwitch() {
        String onlyValidHint = BookmarksView.noMatchHint(true);
        assertTrue(onlyValidHint.contains("仅看有效书签"), "打开开关后筛空要提示这个开关");
        assertTrue(onlyValidHint.contains("关闭"), "应给出关闭开关的具体操作");
        assertTrue(onlyValidHint.contains("全部"), "保留标签筛选原有的恢复提示");

        String defaultHint = BookmarksView.noMatchHint(false);
        assertFalse(defaultHint.contains("仅看有效书签"), "开关未打开时不要把开关混进提示文案");
        assertTrue(defaultHint.contains("关键词"), "保留关键词提示");
    }

    private static BookmarkEntry entry(String hash, boolean valid) {
        OffsetDateTime time = OffsetDateTime.parse("2026-11-01T10:00:00+08:00");
        CommitBookmark bookmark = new CommitBookmark(UUID.randomUUID().toString(), REPO_ID, hash,
                "提交说明", "作者", time, "笔记", List.of(), time, time);
        CommitRecord commit = valid ? new CommitRecord(hash, List.of(), "作者", "a@example.com",
                java.util.Optional.of(new edu.pbl.gitviz.model.AuthorTime(time.toEpochSecond(),
                        time.getOffset().getTotalSeconds() / 60)), "提交说明", List.of()) : null;
        return new BookmarkEntry(bookmark, commit);
    }
}
