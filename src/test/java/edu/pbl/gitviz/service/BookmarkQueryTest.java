package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.CommitBookmark;
import edu.pbl.gitviz.model.CommitRecord;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static edu.pbl.gitviz.service.TestCommits.commit;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P6 的搜索、标签筛选与排序（§2.2.5 ①）。
 */
class BookmarkQueryTest {

    private static final String REPO_ID = "3c9e5d1a-7f42-4b8e-9a61-2d5f0c7e8b14";
    private static final String HASH_A = "a".repeat(40);
    private static final String HASH_B = "b".repeat(40);
    private static final String HASH_C = "c".repeat(40);

    @Test
    void searchesNotesAndCommitSubjectsAtTheSameTime() {
        BookmarkEntry noteHit = entry(HASH_A, "修复缓存", "先看 meta.json 再读 CSV", List.of(),
                "2026-11-01T10:00:00+08:00", "2026-11-01T11:00:00+08:00", "2026-11-01T11:00:00+08:00", false);
        BookmarkEntry subjectHit = entry(HASH_B, "补充缓存文档", "复习点", List.of(),
                "2026-11-02T10:00:00+08:00", "2026-11-02T11:00:00+08:00", "2026-11-02T11:00:00+08:00", false);
        BookmarkEntry miss = entry(HASH_C, "调整窗口", "与持久化无关", List.of(),
                "2026-11-03T10:00:00+08:00", "2026-11-03T11:00:00+08:00", "2026-11-03T11:00:00+08:00", false);

        List<BookmarkEntry> result = new BookmarkQuery("缓存", null, BookmarkQuery.Sort.UPDATED)
                .apply(List.of(noteHit, subjectHit, miss));

        assertEquals(List.of(subjectHit, noteHit), result, "笔记与提交说明都应命中，并按最近更新排序");
    }

    @Test
    void searchIgnoresCase() {
        BookmarkEntry entry = entry(HASH_A, "Cache first", "先写 CacheStore 再改名", List.of(),
                "2026-11-01T10:00:00+08:00", "2026-11-01T11:00:00+08:00", "2026-11-01T11:00:00+08:00", false);

        assertTrue(new BookmarkQuery("cachestore", null, null).matches(entry));
        assertTrue(new BookmarkQuery("CACHE FIRST", null, null).matches(entry));
    }

    @Test
    void filtersByTagIgnoringCaseAndWhitespace() {
        BookmarkEntry bug = entry(HASH_A, "修复登录", "", List.of("Bug修复"), null,
                "2026-11-01T11:00:00+08:00", "2026-11-01T11:00:00+08:00", false);
        BookmarkEntry docs = entry(HASH_B, "补充文档", "", List.of("文档"), null,
                "2026-11-02T11:00:00+08:00", "2026-11-02T11:00:00+08:00", false);

        List<BookmarkEntry> result = new BookmarkQuery("", "  bug修复 ", null).apply(List.of(docs, bug));

        assertEquals(List.of(bug), result);
        assertEquals(List.of(docs, bug), new BookmarkQuery("", "  ", null).apply(List.of(docs, bug)),
                "只有空白的标签等同于“全部标签”");
    }

    @Test
    void sortsByUpdatedTimeByDefault() {
        BookmarkEntry older = entry(HASH_A, "旧", "", List.of(), null,
                "2026-11-01T10:00:00+08:00", "2026-11-01T10:00:00+08:00", false);
        BookmarkEntry newer = entry(HASH_B, "新", "", List.of(), null,
                "2026-11-02T10:00:00+08:00", "2026-11-03T10:00:00+08:00", false);

        assertEquals(List.of(newer, older), BookmarkQuery.all().apply(List.of(older, newer)));
        assertEquals(BookmarkQuery.Sort.UPDATED, BookmarkQuery.all().sort());
    }

    @Test
    void sortsByCreationTimeAndCommitTimeWithUnknownLast() {
        BookmarkEntry firstCreated = entry(HASH_A, "先创建", "", List.of(),
                "2026-11-03T10:00:00+08:00", "2026-11-01T10:00:00+08:00", "2026-11-01T10:00:00+08:00", false);
        BookmarkEntry lastCreated = entry(HASH_B, "后创建", "", List.of(),
                "2026-11-01T10:00:00+08:00", "2026-11-05T10:00:00+08:00", "2026-11-05T10:00:00+08:00", false);
        BookmarkEntry unknownCommitTime = entry(HASH_C, "时间未知", "", List.of(), null,
                "2026-11-06T10:00:00+08:00", "2026-11-06T10:00:00+08:00", false);

        assertEquals(List.of(lastCreated, firstCreated),
                new BookmarkQuery("", null, BookmarkQuery.Sort.CREATED)
                        .apply(List.of(firstCreated, lastCreated)));
        assertEquals(List.of(firstCreated, lastCreated, unknownCommitTime),
                new BookmarkQuery("", null, BookmarkQuery.Sort.COMMIT_TIME)
                        .apply(List.of(lastCreated, unknownCommitTime, firstCreated)),
                "提交时间未知的排在最后");
    }

    @Test
    void danglingBookmarkFallsBackToItsSnapshot() {
        BookmarkEntry dangling = entry(HASH_A, "初始化项目结构", "目录结构的最初版本", List.of(), null,
                "2026-11-01T10:00:00+08:00", "2026-11-01T10:00:00+08:00", true);

        assertNull(dangling.commit());
        assertTrue(!dangling.valid());
        assertEquals("初始化项目结构", dangling.subject());
        assertEquals("作者", dangling.author());
        assertTrue(new BookmarkQuery("初始化", null, null).matches(dangling),
                "失效书签仍可用快照参与搜索");
    }

    private static BookmarkEntry entry(String hash, String subject, String note, List<String> tags,
                                       String commitTime, String createdAt, String updatedAt, boolean dangling) {
        OffsetDateTime created = OffsetDateTime.parse(createdAt);
        CommitBookmark bookmark = new CommitBookmark(UUID.randomUUID().toString(), REPO_ID, hash,
                subject, "作者", commitTime == null ? null : OffsetDateTime.parse(commitTime),
                note, tags, created, OffsetDateTime.parse(updatedAt));
        CommitRecord commit = dangling ? null : commit(hash, "作者", "a@example.com", subject, commitTime);
        return new BookmarkEntry(bookmark, commit);
    }
}
