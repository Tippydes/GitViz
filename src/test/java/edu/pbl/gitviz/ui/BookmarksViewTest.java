package edu.pbl.gitviz.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * P6 卡片上笔记预览的纯逻辑（§2.2.5 ②：显示笔记第一行，过长截断）。
 */
class BookmarksViewTest {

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
}
