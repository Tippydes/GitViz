package edu.pbl.gitviz.persistence;

import edu.pbl.gitviz.model.CommitBookmark;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BookmarkStoreTest {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-11-30T02:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @TempDir
    Path temp;

    private PersistenceExecutor executor;

    @AfterEach
    void closeExecutor() {
        if (executor != null) {
            executor.close(Duration.ofSeconds(5));
        }
    }

    @Test
    void roundTripKeepsNewlineNotesChineseTagsAndEmptyNotes() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        BookmarkStore store = BookmarkStore.load(data, executor(), CLOCK);
        CommitBookmark withNote = bookmark("带笔记", "第一行\n第二行", List.of("bug修复", "中文"));
        CommitBookmark emptyNote = bookmark("空笔记", "", List.of());

        store.put(withNote);
        store.put(emptyNote);
        awaitWrites();

        String json = GitVizJson.readString(data.bookmarksFile());
        assertTrue(json.contains("\"schemaVersion\": 1"));
        assertTrue(json.contains("第一行\\n第二行"), "换行按 JSON 转义保存");
        assertTrue(json.contains("bug修复"), "中文标签按 UTF-8 原样保存");

        BookmarkStore reloaded = BookmarkStore.load(data, executor(), CLOCK);
        assertEquals(List.of(withNote, emptyNote), reloaded.bookmarks());
        assertEquals(withNote, reloaded.find(withNote.repoId(), withNote.commitHash()).orElseThrow());
        assertEquals("", reloaded.find(emptyNote.repoId(), emptyNote.commitHash()).orElseThrow().note());
    }

    @Test
    void roundTripAllowsAnUnknownCommitTime() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        BookmarkStore store = BookmarkStore.load(data, executor(), CLOCK);
        CommitBookmark bookmark = new CommitBookmark(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                "e".repeat(40), "无时间提交", "作者", null, "", List.of(),
                OffsetDateTime.now(CLOCK), OffsetDateTime.now(CLOCK));

        store.put(bookmark);
        awaitWrites();

        BookmarkStore reloaded = BookmarkStore.load(data, executor(), CLOCK);
        assertEquals(bookmark, reloaded.bookmarks().get(0));
        assertEquals(null, reloaded.bookmarks().get(0).commitTimeSnapshot());
    }

    @Test
    void rejectsASecondBookmarkForTheSameRepositoryAndCommit() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        BookmarkStore store = BookmarkStore.load(data, executor(), CLOCK);
        CommitBookmark first = bookmark("第一条", "A", List.of());
        CommitBookmark duplicate = new CommitBookmark(UUID.randomUUID().toString(), first.repoId(),
                first.commitHash(), first.subjectSnapshot(), first.authorSnapshot(), first.commitTimeSnapshot(),
                "第二条", List.of(), first.createdAt(), first.updatedAt());

        store.put(first);

        assertThrows(IllegalArgumentException.class, () -> store.put(duplicate));
        assertEquals(1, store.bookmarks().size());
    }

    @Test
    void updatingByBookmarkIdReplacesTheExistingRecord() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        BookmarkStore store = BookmarkStore.load(data, executor(), CLOCK);
        CommitBookmark original = bookmark("旧", "旧笔记", List.of("旧"));
        store.put(original);
        CommitBookmark edited = original.edited("新笔记", List.of("新"), original.updatedAt().plusMinutes(1));

        store.put(edited);
        awaitWrites();

        assertEquals(List.of(edited), store.bookmarks());
        assertEquals(edited, BookmarkStore.load(data, executor(), CLOCK).bookmarks().get(0));
    }

    @Test
    void anExistingBookmarkCannotBeMovedToAnotherCommit() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        BookmarkStore store = BookmarkStore.load(data, executor(), CLOCK);
        CommitBookmark original = bookmark("原位", "旧笔记", List.of());
        CommitBookmark moved = new CommitBookmark(original.bookmarkId(), original.repoId(),
                "d".repeat(40), original.subjectSnapshot(), original.authorSnapshot(),
                original.commitTimeSnapshot(), original.note(), original.tags(),
                original.createdAt(), original.updatedAt());
        store.put(original);

        assertThrows(IllegalArgumentException.class, () -> store.put(moved));
        assertEquals(original, store.find(original.repoId(), original.commitHash()).orElseThrow());
    }

    @Test
    void skipsInvalidRecordsAfterCopyingCorruptSnapshot() throws Exception {
        Path dataRoot = temp.resolve("data-invalid");
        Files.createDirectories(dataRoot);
        String repoId = UUID.randomUUID().toString();
        String validId = UUID.randomUUID().toString();
        String validHash = "a" + "0".repeat(39);
        String sixTagsHash = "b" + "0".repeat(39);
        String badTimeHash = "c" + "0".repeat(39);
        String json = """
                {
                  "schemaVersion": 1,
                  "bookmarks": [
                    {
                      "bookmarkId": "%s",
                      "repoId": "%s",
                      "commitHash": "%s",
                      "subjectSnapshot": "合法",
                      "authorSnapshot": "作者",
                      "commitTimeSnapshot": "2026-11-01T15:02:37+08:00",
                      "note": "",
                      "tags": [],
                      "createdAt": "2026-11-01T15:24:10+08:00",
                      "updatedAt": "2026-11-01T15:24:10+08:00"
                    },
                    {
                      "bookmarkId": "%s",
                      "repoId": "%s",
                      "commitHash": "%s",
                      "subjectSnapshot": "第六个标签应跳过",
                      "authorSnapshot": "作者",
                      "commitTimeSnapshot": "2026-11-01T15:02:37+08:00",
                      "note": "",
                      "tags": ["1", "2", "3", "4", "5", "6"],
                      "createdAt": "2026-11-01T15:24:10+08:00",
                      "updatedAt": "2026-11-01T15:24:10+08:00"
                    },
                    {
                      "bookmarkId": "%s",
                      "repoId": "%s",
                      "commitHash": "%s",
                      "subjectSnapshot": "时间倒挂应跳过",
                      "authorSnapshot": "作者",
                      "commitTimeSnapshot": "2026-11-01T15:02:37+08:00",
                      "note": "",
                      "tags": [],
                      "createdAt": "2026-11-02T15:24:10+08:00",
                      "updatedAt": "2026-11-01T15:24:10+08:00"
                    }
                  ]
                }
                """.formatted(validId, repoId, validHash,
                UUID.randomUUID(), repoId, sixTagsHash,
                UUID.randomUUID(), repoId, badTimeHash);
        Path file = new DataDirectory(dataRoot).bookmarksFile();
        Files.writeString(file, json, StandardCharsets.UTF_8);

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            BookmarkStore store = BookmarkStore.load(runtime);

            assertEquals(1, store.bookmarks().size());
            assertEquals(validId, store.bookmarks().get(0).bookmarkId());
            assertEquals(1, findCorruptCopies(dataRoot).size());
            assertEquals(validId, store.bookmarks().get(0).bookmarkId(),
                    "跳过其他记录时，合法记录仍按原顺序保留");
        }
    }

    @Test
    void deleteForRepositoryRemovesOnlyThatRepositorysBookmarksAndWritesOnce() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        BookmarkStore store = BookmarkStore.load(data, executor(), CLOCK);

        String removedRepo = UUID.randomUUID().toString();
        String keptRepo = UUID.randomUUID().toString();
        CommitBookmark first = bookmarkIn(removedRepo, "一");
        CommitBookmark second = bookmarkIn(removedRepo, "二");
        CommitBookmark kept = bookmarkIn(keptRepo, "保留");
        store.put(first);
        store.put(second);
        store.put(kept);
        awaitWrites();

        assertEquals(2, store.deleteForRepository(removedRepo));
        awaitWrites();

        // 只删这一个仓库的：另一个仓库的书签与内存索引都必须还在
        assertEquals(List.of(kept), store.bookmarks());
        assertEquals(Optional.empty(), store.find(removedRepo, first.commitHash()));
        assertEquals(Optional.of(kept), store.find(keptRepo, kept.commitHash()));
        assertEquals(0, store.deleteForRepository(removedRepo), "已经删干净后再调一次返回 0");

        BookmarkStore reloaded = BookmarkStore.load(data, executor(), CLOCK);
        assertEquals(List.of(kept), reloaded.bookmarks());
    }

    private static CommitBookmark bookmarkIn(String repoId, String label) {
        return new CommitBookmark(UUID.randomUUID().toString(), repoId,
                UUID.randomUUID().toString().replace("-", "") + "0".repeat(8),
                "标题 " + label, "作者",
                OffsetDateTime.parse("2026-11-01T15:02:37+08:00"), "", List.of(),
                OffsetDateTime.parse("2026-11-01T15:24:10+08:00"),
                OffsetDateTime.parse("2026-11-01T15:30:48+08:00"));
    }

    private static CommitBookmark bookmark(String label, String note, List<String> tags) {
        return new CommitBookmark(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                "a".repeat(40), "标题 " + label, "作者",
                OffsetDateTime.parse("2026-11-01T15:02:37+08:00"), note, tags,
                OffsetDateTime.parse("2026-11-01T15:24:10+08:00"),
                OffsetDateTime.parse("2026-11-01T15:30:48+08:00"));
    }

    private static List<Path> findCorruptCopies(Path dir) throws IOException {
        try (Stream<Path> entries = Files.list(dir)) {
            return entries
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().startsWith("bookmarks.json.corrupt-"))
                    .toList();
        }
    }

    private PersistenceExecutor executor() {
        if (executor == null) {
            executor = new PersistenceExecutor();
        }
        return executor;
    }

    private void awaitWrites() {
        try {
            assertTrue(executor().awaitIdle(TIMEOUT), "等待写盘超时");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
