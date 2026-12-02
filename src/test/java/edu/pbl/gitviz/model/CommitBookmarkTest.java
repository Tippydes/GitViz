package edu.pbl.gitviz.model;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CommitBookmarkTest {

    private static final OffsetDateTime CREATED = OffsetDateTime.parse("2026-11-01T15:24:10+08:00");

    @Test
    void noteNullBecomesEmptyAndTagsAreImmutable() {
        CommitBookmark bookmark = bookmark(null, List.of("bug修复"));

        assertEquals("", bookmark.note());
        assertThrows(UnsupportedOperationException.class, () -> bookmark.tags().clear());
    }

    @Test
    void rejectsAnUpdateTimeEarlierThanCreationTime() {
        assertThrows(IllegalArgumentException.class, () -> new CommitBookmark(
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), "a".repeat(40),
                "标题", "作者", OffsetDateTime.parse("2026-11-01T15:02:37+08:00"), "",
                List.of(), CREATED, CREATED.minusSeconds(1)));
    }

    @Test
    void editedKeepsIdentityAndSnapshotsButUsesTheNewContent() {
        CommitBookmark original = bookmark("旧笔记", List.of("旧标签"));
        OffsetDateTime editedAt = CREATED.plusMinutes(5);

        CommitBookmark edited = original.edited("新笔记", List.of("新标签"), editedAt);

        assertEquals(original.bookmarkId(), edited.bookmarkId());
        assertEquals(original.repoId(), edited.repoId());
        assertEquals(original.commitHash(), edited.commitHash());
        assertEquals(original.subjectSnapshot(), edited.subjectSnapshot());
        assertEquals(original.authorSnapshot(), edited.authorSnapshot());
        assertEquals(original.commitTimeSnapshot(), edited.commitTimeSnapshot());
        assertEquals(original.createdAt(), edited.createdAt());
        assertEquals("新笔记", edited.note());
        assertEquals(List.of("新标签"), edited.tags());
        assertEquals(editedAt, edited.updatedAt());
    }

    @Test
    void aCommitWithoutATimeUsesANullSnapshotInsteadOfFabricatingOne() {
        CommitBookmark bookmark = new CommitBookmark(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                "a".repeat(40), "旧提交", "作者", null, "", List.of(), CREATED, CREATED);

        assertEquals(null, bookmark.commitTimeSnapshot());
    }

    private static CommitBookmark bookmark(String note, List<String> tags) {
        return new CommitBookmark(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                "a".repeat(40), "标题", "作者",
                OffsetDateTime.parse("2026-11-01T15:02:37+08:00"), note, tags, CREATED, CREATED);
    }
}
