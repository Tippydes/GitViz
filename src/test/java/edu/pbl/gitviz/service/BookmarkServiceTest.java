package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.CommitBookmark;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.HeadInfo;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.persistence.BookmarkStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static edu.pbl.gitviz.service.TestCommits.commit;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BookmarkServiceTest {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-11-30T02:00:00Z"), ZoneId.of("Asia/Shanghai"));

    @TempDir
    Path temp;

    @Test
    void createsSnapshotsFromTheCommitAndSecondOpenReturnsTheExistingBookmark() throws Exception {
        try (PersistenceService persistence = PersistenceService.open(temp.resolve("data"), CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryRecord repository = registerRepository(registry, temp.resolve("仓库"));
            BookmarkService service = BookmarkService.open(persistence, registry);
            CommitRecord commit = commit("a".repeat(40), "作".repeat(110), "a@example.com",
                    "主".repeat(210), "2026-11-01T10:00:00+08:00");

            CommitBookmark draft = service.draftFor(repository.repoId(), commit);
            CommitBookmark saved = service.save(draft).bookmark();
            CommitBookmark reopened = service.draftFor(repository.repoId(), commit);

            assertTrue(service.canPersist());
            assertEquals(100, saved.authorSnapshot().length());
            assertEquals(200, saved.subjectSnapshot().length());
            assertEquals(OffsetDateTime.parse("2026-11-01T10:00:00+08:00"), saved.commitTimeSnapshot());
            assertEquals(saved.bookmarkId(), reopened.bookmarkId(), "第二次 Ctrl+D 应进入编辑模式");
            assertEquals(List.of(saved), service.forRepository(repository.repoId()));
        }
    }

    @Test
    void groupsTagsByCaseInsensitiveNameAndReturnsThemForSuggestions() throws Exception {
        try (PersistenceService persistence = PersistenceService.open(temp.resolve("data"), CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryRecord repository = registerRepository(registry, temp.resolve("仓库"));
            BookmarkService service = BookmarkService.open(persistence, registry);
            CommitRecord first = commit("a".repeat(40), "作者", "a@example.com",
                    "提交一", "2026-11-01T10:00:00+08:00");
            CommitRecord second = commit("b".repeat(40), "作者", "b@example.com",
                    "提交二", "2026-11-01T11:00:00+08:00");
            CommitBookmark firstDraft = service.draftFor(repository.repoId(), first).edited(
                    "", List.of("Bug修复", "文档"), OffsetDateTime.now(CLOCK));
            CommitBookmark secondDraft = service.draftFor(repository.repoId(), second).edited(
                    "", List.of("bug修复", "测试"), OffsetDateTime.now(CLOCK));
            service.save(firstDraft);
            service.save(secondDraft);

            assertEquals(Set.of("Bug修复", "测试", "文档"), Set.copyOf(service.existingTags(repository.repoId())));
            assertEquals(2, service.bookmarkedHashes(repository.repoId()).size());
        }
    }

    @Test
    void orphanBookmarksAreHiddenButRemainOnDisk() throws Exception {
        Path dataRoot = temp.resolve("data");
        String orphanRepoId = UUID.randomUUID().toString();
        CommitBookmark orphan = new CommitBookmark(UUID.randomUUID().toString(), orphanRepoId,
                "c".repeat(40), "孤儿", "作者",
                OffsetDateTime.parse("2026-11-01T10:00:00+08:00"), "不能丢",
                List.of("保留"), OffsetDateTime.parse("2026-11-01T11:00:00+08:00"),
                OffsetDateTime.parse("2026-11-01T11:00:00+08:00"));

        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            BookmarkStore direct = BookmarkStore.load(persistence.runtime());
            direct.put(orphan);
            assertTrue(persistence.awaitWrites(Duration.ofSeconds(10)));

            BookmarkService service = BookmarkService.open(persistence, registry);
            assertTrue(service.forRepository(orphanRepoId).isEmpty(), "找不到仓库的书签不显示");
            assertTrue(service.bookmarkedHashes(orphanRepoId).isEmpty());
        }

        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK)) {
            BookmarkStore reloaded = BookmarkStore.load(persistence.runtime());
            assertEquals(List.of(orphan), reloaded.bookmarks(), "孤儿书签不能被删除");
        }
    }

    @Test
    void readOnlyModeKeepsTheSaveInMemoryAndReportsThatItWasNotPersisted() throws Exception {
        Path dataRoot = temp.resolve("data");
        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            registerRepository(registry, temp.resolve("仓库"));
            assertTrue(persistence.awaitWrites(Duration.ofSeconds(10)));
        }

        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK,
                data -> { throw new java.io.IOException("只读磁盘"); });
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryRecord repository = registry.recentRepositories().get(0);
            BookmarkService service = BookmarkService.open(persistence, registry);
            CommitRecord commit = commit("d".repeat(40), "作者", "d@example.com",
                    "提交", "2026-11-01T10:00:00+08:00");

            BookmarkService.SaveResult result = service.save(service.draftFor(repository.repoId(), commit));

            assertFalse(result.persisted());
            assertFalse(service.canPersist());
            assertEquals(result.bookmark(), service.find(repository.repoId(), commit.hash()).orElseThrow());
        }
    }

    @Test
    void commitsWithoutATimeCanStillBeBookmarked() throws Exception {
        try (PersistenceService persistence = PersistenceService.open(temp.resolve("data"), CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryRecord repository = registerRepository(registry, temp.resolve("旧仓库"));
            BookmarkService service = BookmarkService.open(persistence, registry);
            CommitRecord oldCommit = commit("f".repeat(40), "作者", "old@example.com", "旧提交", null);

            BookmarkService.SaveResult saved = service.save(service.draftFor(repository.repoId(), oldCommit));

            assertEquals(null, saved.bookmark().commitTimeSnapshot());
            assertEquals(saved.bookmark(), service.find(repository.repoId(), oldCommit.hash()).orElseThrow());
        }
    }

    @Test
    void deletesAnExistingBookmarkAndWritesTheEmptyList() throws Exception {
        Path dataRoot = temp.resolve("data");
        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryRecord repository = registerRepository(registry, temp.resolve("仓库"));
            BookmarkService service = BookmarkService.open(persistence, registry);
            CommitRecord commit = commit("a".repeat(40), "作者", "a@example.com",
                    "提交", "2026-11-01T10:00:00+08:00");
            CommitBookmark saved = service.save(service.draftFor(repository.repoId(), commit)).bookmark();

            BookmarkService.DeleteResult deleted = service.delete(repository.repoId(), saved.bookmarkId());

            assertTrue(deleted.removed());
            assertTrue(deleted.persisted());
            assertTrue(service.find(repository.repoId(), commit.hash()).isEmpty());
        }

        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK)) {
            BookmarkStore reloaded = BookmarkStore.load(persistence.runtime());
            assertTrue(reloaded.bookmarks().isEmpty());
        }
    }

    @Test
    void doesNotDeleteABookmarkThatBelongsToAnotherRepository() throws Exception {
        try (PersistenceService persistence = PersistenceService.open(temp.resolve("data"), CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryRecord first = registerRepository(registry, temp.resolve("仓库甲"));
            RepositoryRecord second = registerRepository(registry, temp.resolve("仓库乙"));
            BookmarkService service = BookmarkService.open(persistence, registry);
            CommitRecord commit = commit("a".repeat(40), "作者", "a@example.com",
                    "提交", "2026-11-01T10:00:00+08:00");
            CommitBookmark saved = service.save(service.draftFor(first.repoId(), commit)).bookmark();

            BookmarkService.DeleteResult deleted = service.delete(second.repoId(), saved.bookmarkId());

            assertFalse(deleted.removed());
            assertTrue(service.find(first.repoId(), commit.hash()).isPresent(), "不能误删其他仓库的书签");
        }
    }

    @Test
    void saveEditsClampsUpdatedAtWhenClockMovesBackwards() throws Exception {
        AtomicReference<Instant> currentInstant = new AtomicReference<>(Instant.parse("2026-11-30T02:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneId.of("Asia/Shanghai");
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return currentInstant.get();
            }
        };
        try (PersistenceService persistence = PersistenceService.open(temp.resolve("data-clock"), mutableClock);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryRecord repository = registerRepository(registry, temp.resolve("仓库"));
            BookmarkService service = BookmarkService.open(persistence, registry);
            CommitRecord commit = commit("b".repeat(40), "作者", "b@example.com",
                    "提交", "2026-11-01T10:00:00+08:00");
            CommitBookmark draft = service.draftFor(repository.repoId(), commit);

            currentInstant.set(Instant.parse("2026-11-30T01:55:00Z"));
            BookmarkService.SaveResult saved = service.saveEdits(draft, "回拨后编辑", List.of("测试"));

            assertEquals(draft.createdAt(), saved.bookmark().updatedAt());
            assertEquals("回拨后编辑", saved.bookmark().note());
        }
    }

    @Test
    void entriesMarkBookmarksAsValidOrDanglingAgainstTheSession() throws Exception {
        try (PersistenceService persistence = PersistenceService.open(temp.resolve("data"), CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryRecord repository = registerRepository(registry, temp.resolve("仓库"));
            BookmarkService service = BookmarkService.open(persistence, registry);
            CommitRecord present = commit("a".repeat(40), "作者", "a@example.com",
                    "还在历史里", "2026-11-01T10:00:00+08:00");
            CommitRecord rebased = commit("b".repeat(40), "赵同学", "b@example.com",
                    "已被 rebase 掉", "2026-11-02T10:00:00+08:00");
            service.save(service.draftFor(repository.repoId(), present));
            service.save(service.draftFor(repository.repoId(), rebased));

            List<BookmarkEntry> entries = service.entries(repository.repoId(),
                    sessionOf(repository, List.of(present)));

            assertEquals(2, entries.size());
            BookmarkEntry valid = byHash(entries, present.hash());
            BookmarkEntry dangling = byHash(entries, rebased.hash());
            assertTrue(valid.valid());
            assertEquals(present, valid.commit());
            assertFalse(dangling.valid());
            assertEquals("已被 rebase 掉", dangling.subject(), "失效后仍用创建时的快照显示标题");
            assertEquals("赵同学", dangling.author());
            assertThrows(IllegalArgumentException.class,
                    () -> service.entries("c".repeat(36), sessionOf(repository, List.of(present))),
                    "不能拿别的仓库的会话匹配书签");
        }
    }

    private static BookmarkEntry byHash(List<BookmarkEntry> entries, String hash) {
        return entries.stream()
                .filter(entry -> entry.bookmark().commitHash().equals(hash))
                .findFirst()
                .orElseThrow();
    }

    private static RepositorySession sessionOf(RepositoryRecord record, List<CommitRecord> commits) {
        return new RepositorySession(Path.of("repo"), new HeadInfo(commits.get(0).hash(), "refs/heads/main"),
                commits, List.of(), record, CacheStatus.none());
    }

    private static RepositoryRecord registerRepository(RepositoryRegistry registry, Path path) {
        RepositoryRecord record = RepositoryRecord.firstOpened(UUID.randomUUID(), path,
                "a".repeat(40), 1, OffsetDateTime.now(CLOCK));
        registry.recordOpened(record);
        return record;
    }
}
