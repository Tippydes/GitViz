package edu.pbl.gitviz.model;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BookmarkRulesTest {

    @Test
    void normalizesWhitespaceAndDeduplicatesTagsIgnoringCase() {
        assertEquals(List.of("Bug修复", "文档"),
                BookmarkRules.normalizeTags(List.of("  Bug修复  ", "文档")));

        assertThrows(IllegalArgumentException.class,
                () -> BookmarkRules.normalizeTags(List.of("Bug修复", "bug修复")));
    }

    @Test
    void rejectsTheSixthTagTwentyOneCharactersAndCommasOrNewlines() {
        assertThrows(IllegalArgumentException.class,
                () -> BookmarkRules.normalizeTags(List.of("1", "2", "3", "4", "5", "6")));
        assertThrows(IllegalArgumentException.class,
                () -> BookmarkRules.normalizeTags(List.of("一".repeat(21))));
        assertThrows(IllegalArgumentException.class,
                () -> BookmarkRules.normalizeTags(List.of("bug,修复")));
        assertThrows(IllegalArgumentException.class,
                () -> BookmarkRules.normalizeTags(List.of("bug\n修复")));
        assertThrows(IllegalArgumentException.class,
                () -> BookmarkRules.normalizeTags(List.of("bug\n")));
        assertThrows(IllegalArgumentException.class,
                () -> BookmarkRules.normalizeTags(List.of("\rbug")));
    }

    @Test
    void acceptsTheBoundaryValuesAndChecksNoteLength() {
        assertEquals(List.of("一".repeat(20)),
                BookmarkRules.normalizeTags(List.of("一".repeat(20))));
        assertEquals(null, BookmarkRules.noteProblem("一".repeat(2000)));
        assertEquals("笔记最多 2000 字，当前 2001 字",
                BookmarkRules.noteProblem("一".repeat(2001)));
    }

    @Test
    void truncatesSnapshotsToTheConfiguredMaximum() {
        assertEquals("a".repeat(200),
                BookmarkRules.truncateSnapshot("a".repeat(201), BookmarkRules.MAX_SUBJECT_SNAPSHOT_LENGTH));
        assertEquals("短标题", BookmarkRules.truncateSnapshot("短标题",
                BookmarkRules.MAX_SUBJECT_SNAPSHOT_LENGTH));
        assertEquals(null, BookmarkRules.truncateSnapshot(null, 10));
    }

    /** P6 标签栏与 P7 输入提示共用同一条去重/排序规则，两处不能算出不同结果。 */
    @Test
    void distinctSortedTagsKeepsTheFirstSpellingAndSortsIgnoringCase() {
        assertEquals(List.of("Bug修复", "docs", "测试"),
                BookmarkRules.distinctSortedTags(List.of("docs", "Bug修复", "BUG修复", "测试", " ")));
        assertEquals(List.of(), BookmarkRules.distinctSortedTags(List.of()));
    }
}
