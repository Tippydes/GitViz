package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitBookmark;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BookmarkEditorStateTest {

    @Test
    void noteBoundaryControlsSaveAndCancelDirtyState() {
        BookmarkEditorState state = new BookmarkEditorState(bookmark());

        state.setNote("一".repeat(2000));
        assertTrue(state.canSave());
        assertEquals(2000, state.noteLength());
        assertTrue(state.isDirty());

        state.setNote("一".repeat(2001));
        assertFalse(state.canSave());
        assertEquals("笔记最多 2000 字，当前 2001 字", state.saveProblem());

        state.setNote("");
        assertFalse(state.isDirty(), "恢复原值后取消不应询问");
    }

    @Test
    void invalidTagDoesNotChangeTheDraftAndDuplicateIsCaseInsensitive() {
        BookmarkEditorState state = new BookmarkEditorState(bookmark());

        assertEquals("标签不能包含逗号", state.addTag("bug,修复"));
        assertTrue(state.tags().isEmpty());
        assertNull(state.addTag("Bug修复"));
        assertEquals("标签不能重复（不区分大小写）：bug修复", state.addTag("bug修复"));
        assertEquals(List.of("Bug修复"), state.tags());
    }

    @Test
    void sixthAndTwentyOneCharacterTagsAreRejected() {
        BookmarkEditorState state = new BookmarkEditorState(bookmark());
        for (int i = 1; i <= 5; i++) {
            assertNull(state.addTag(Integer.toString(i)));
        }

        assertEquals("每个书签最多 5 个标签", state.addTag("6"));
        assertEquals(5, state.tags().size());

        BookmarkEditorState longTag = new BookmarkEditorState(bookmark());
        assertEquals("每个标签最多 20 字，当前 21 字", longTag.addTag("一".repeat(21)));
        assertTrue(longTag.tags().isEmpty());
    }

    @Test
    void removeTagMarksTheDraftDirty() {
        BookmarkEditorState state = new BookmarkEditorState(bookmark(List.of("测试")));
        state.removeTag(0);

        assertTrue(state.isDirty());
        assertTrue(state.tags().isEmpty());
    }

    @Test
    void pendingTagHelperHandlesBlankValidAndInvalidInputs() {
        BookmarkEditorState state = new BookmarkEditorState(bookmark());

        assertNull(state.addPendingTag("   "));
        assertTrue(state.tags().isEmpty());

        assertNull(state.addPendingTag("  Bug修复  "));
        assertEquals(List.of("Bug修复"), state.tags());

        assertEquals("标签不能包含逗号", state.addPendingTag("bug,修复"));
        assertEquals(List.of("Bug修复"), state.tags());
    }

    @Test
    void unchangedEditDoesNotRewriteButNewEmptyBookmarkStillSaves() {
        BookmarkEditorState state = new BookmarkEditorState(bookmark());

        assertTrue(BookmarkDialog.shouldPersistOnSave(false, state));
        assertFalse(BookmarkDialog.shouldPersistOnSave(true, state));

        state.setNote("补充说明");
        assertTrue(BookmarkDialog.shouldPersistOnSave(true, state));
    }

    private static CommitBookmark bookmark() {
        return bookmark(List.of());
    }

    private static CommitBookmark bookmark(List<String> tags) {
        OffsetDateTime time = OffsetDateTime.parse("2026-11-01T15:30:48+08:00");
        return new CommitBookmark(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                "a".repeat(40), "提交标题", "作者",
                OffsetDateTime.parse("2026-11-01T15:02:37+08:00"), "", tags, time, time);
    }
}
