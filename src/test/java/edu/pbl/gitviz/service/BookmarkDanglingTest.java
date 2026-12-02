package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.CommitBookmark;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.persistence.AnalysisCache;
import edu.pbl.gitviz.persistence.RepositoryStore;
import edu.pbl.gitviz.testutil.TestRepo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 历史被改写后书签变为失效（§3.7 表 18"历史被改写"、§3.8、#16 验收标准 AC #2 / AC #9）。
 *
 * <p>这里用真实的 git 仓库执行 {@code commit --amend} 与 {@code reset --hard}，而不是手工构造一个
 * "提交表里没有它"的会话：只有真正改写历史，才能同时验证"缓存按新 HEAD 重建"和"书签按新提交表
 * 重新匹配"这两步。
 */
class BookmarkDanglingTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    @TempDir
    Path temp;

    @Test
    void amendingACommitMakesItsBookmarkDanglingAndKeepsTheNote() throws Exception {
        TestRepo repo = TestRepo.init(temp.resolve("fixture"));
        repo.author("李同学", "li@example.com");
        repo.at("2026-11-01T10:00:00+08:00").write("a.txt", "a\n").commit("第一条");
        repo.at("2026-11-01T11:00:00+08:00").write("b.txt", "b\n").commit("第二条");
        String amendedHash = repo.head();

        try (PersistenceService persistence = PersistenceService.open(
                temp.resolve("data"), Clock.systemDefaultZone());
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryLoader loader = registry.newLoader(repo.gitService());
            RepositorySession before = loader.load(repo.root());
            registry.recordOpened(before.record());
            BookmarkService service = BookmarkService.open(persistence, registry);
            CommitRecord target = before.findCommit(amendedHash).orElseThrow();
            CommitBookmark saved = service.saveEdits(
                    service.draftFor(before.record().repoId(), target), "为什么这样改", List.of("复习")).bookmark();
            assertTrue(service.entries(before.record().repoId(), before).get(0).valid());

            // 组员 amend 了这条提交：旧哈希从当前分支消失，HEAD 也随之改变
            repo.write("b.txt", "b2\n");
            repo.git("add", "-A");
            repo.git("commit", "--amend", "-m", "rewritten second");
            assertFalse(repo.head().equals(amendedHash), "amend 后必须产生新的提交哈希");

            RepositorySession after = loader.load(repo.root());
            List<BookmarkEntry> entries = service.entries(before.record().repoId(), after);

            assertEquals(1, entries.size());
            BookmarkEntry dangling = entries.get(0);
            assertFalse(dangling.valid(), "旧提交已不在历史中，书签应变为失效");
            assertEquals("第二条", dangling.subject(), "失效后仍用创建时的快照显示标题");
            assertEquals("李同学", dangling.author());
            assertEquals("为什么这样改", dangling.bookmark().note(), "笔记必须保留");
            assertEquals(List.of("复习"), dangling.bookmark().tags());
            assertEquals(saved.bookmarkId(), dangling.bookmark().bookmarkId(), "失效不等于删除，主键不变");
        }
    }

    /**
     * {@code reset --hard} 改写历史（AC #9、§3.8）：书签失效、笔记保留，且整段过程只读历史，
     * 不能把任何东西写回 {@code bookmarks.json}。
     */
    @Test
    void resettingHistoryMakesTheBookmarkDanglingWithoutRewritingTheFile() throws Exception {
        TestRepo repo = TestRepo.init(temp.resolve("reset-fixture"));
        repo.author("王同学", "wang@example.com");
        repo.at("2026-11-01T10:00:00+08:00").write("a.txt", "a\n").commit("第一条");
        repo.at("2026-11-01T11:00:00+08:00").write("b.txt", "b\n").commit("第二条");
        String droppedHash = repo.head();

        try (PersistenceService persistence = PersistenceService.open(
                temp.resolve("reset-data"), Clock.systemDefaultZone());
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryLoader loader = registry.newLoader(repo.gitService());
            RepositorySession before = loader.load(repo.root());
            registry.recordOpened(before.record());
            BookmarkService service = BookmarkService.open(persistence, registry);
            CommitBookmark saved = service.saveEdits(service.draftFor(before.record().repoId(),
                    before.findCommit(droppedHash).orElseThrow()), "reset 之前写的笔记", List.of("待复习")).bookmark();
            awaitWrites(persistence);

            Path bookmarksFile = persistence.dataDirectory().resolve("bookmarks.json");
            String fileBefore = Files.readString(bookmarksFile);

            // 组员用 reset 把这条提交从分支上摘掉
            repo.git("reset", "--hard", "HEAD~1");
            assertEquals(1, commitCount(repo), "reset 之后只剩第一条提交");

            RepositorySession after = loader.load(repo.root());
            assertEquals(CacheStatus.Kind.FULL_BUILD, after.cacheStatus().kind(),
                    "HEAD 变了，缓存必须按新历史全量重建，而不是继续用旧缓存");
            BookmarkEntry dangling = service.entries(before.record().repoId(), after).get(0);
            assertFalse(dangling.valid(), "被 reset 掉的提交，其书签应变为失效");
            assertEquals("reset 之前写的笔记", dangling.bookmark().note(), "历史改写不影响笔记内容");
            assertEquals(saved.bookmarkId(), dangling.bookmark().bookmarkId());

            awaitWrites(persistence);
            assertEquals(fileBefore, Files.readString(bookmarksFile),
                    "读取与失效判定都只在内存里做，bookmarks.json 一个字节都不该变");
        }
    }

    /** 删除失效书签要真的从 {@code bookmarks.json} 里移除，而不只是从内存列表消失（AC #9）。 */
    @Test
    void deletingADanglingBookmarkRemovesItFromTheFile() throws Exception {
        TestRepo repo = TestRepo.init(temp.resolve("delete-fixture"));
        repo.author("赵同学", "zhao@example.com");
        repo.at("2026-11-01T10:00:00+08:00").write("a.txt", "a\n").commit("第一条");
        repo.at("2026-11-01T11:00:00+08:00").write("b.txt", "b\n").commit("第二条");

        try (PersistenceService persistence = PersistenceService.open(
                temp.resolve("delete-data"), Clock.systemDefaultZone());
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryLoader loader = registry.newLoader(repo.gitService());
            RepositorySession before = loader.load(repo.root());
            registry.recordOpened(before.record());
            BookmarkService service = BookmarkService.open(persistence, registry);
            CommitBookmark saved = service.saveEdits(service.draftFor(before.record().repoId(),
                    before.findCommit(repo.head()).orElseThrow()), "准备删掉的笔记", List.of()).bookmark();
            awaitWrites(persistence);

            repo.git("reset", "--hard", "HEAD~1");
            RepositorySession after = loader.load(repo.root());
            assertFalse(service.entries(before.record().repoId(), after).get(0).valid());

            Path bookmarksFile = persistence.dataDirectory().resolve("bookmarks.json");
            assertTrue(Files.readString(bookmarksFile).contains(saved.commitHash()), "删除前文件里还留着这条");

            BookmarkService.DeleteResult deleted = service.delete(before.record().repoId(), saved.bookmarkId());
            assertTrue(deleted.removed());
            assertTrue(deleted.persisted(), "删除必须写回文件，否则重启后书签又回来了");
            awaitWrites(persistence);

            String fileAfter = Files.readString(bookmarksFile);
            assertFalse(fileAfter.contains(saved.commitHash()), "失效书签删除后不应再出现在 bookmarks.json 里");
            assertTrue(service.forRepository(before.record().repoId()).isEmpty());
        }
    }

    /** 关闭缓存（AC #2）：直读 {@code git log} 时，有效与失效的匹配同样正确。 */
    @Test
    void bookmarksStillMatchWhenTheCacheIsDisabled() throws Exception {
        TestRepo repo = TestRepo.init(temp.resolve("no-cache-fixture"));
        repo.author("钱同学", "qian@example.com");
        repo.at("2026-11-01T10:00:00+08:00").write("a.txt", "a\n").commit("第一条");
        repo.at("2026-11-01T11:00:00+08:00").write("b.txt", "b\n").commit("第二条");
        String bookmarkedHash = repo.head();

        try (PersistenceService persistence = PersistenceService.open(
                temp.resolve("no-cache-data"), Clock.systemDefaultZone());
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            // 先按正常路径打开一次，让 repositories.json 里有一条记录；随后的"关缓存"装载器
            // 从同一份文件读到它，repoId 才对得上（BookmarkService.entries 要求会话与书签同仓）
            RepositoryLoader cached = registry.newLoader(repo.gitService());
            RepositorySession warm = cached.load(repo.root());
            registry.recordOpened(warm.record());
            awaitWrites(persistence);

            AnalysisCache disabled = persistence.runtime().newAnalysisCache();
            disabled.setEnabled(false);
            RepositoryLoader loader = new RepositoryLoader(repo.gitService(),
                    RepositoryStore.load(persistence.runtime()), disabled);

            RepositorySession before = loader.load(repo.root());
            assertEquals(CacheStatus.Kind.DISABLED, before.cacheStatus().kind());
            assertEquals(warm.record().repoId(), before.record().repoId(), "关缓存不改变仓库记录");
            BookmarkService service = BookmarkService.open(persistence, registry);
            CommitBookmark saved = service.saveEdits(service.draftFor(before.record().repoId(),
                    before.findCommit(bookmarkedHash).orElseThrow()), "关缓存时写的笔记", List.of("离线")).bookmark();

            BookmarkEntry valid = service.entries(before.record().repoId(), before).get(0);
            assertTrue(valid.valid(), "提交还在历史里，书签应匹配到它");
            assertEquals(bookmarkedHash, valid.commit().hash());

            repo.write("b.txt", "b2\n");
            repo.git("add", "-A");
            repo.git("commit", "--amend", "-m", "rewritten second");

            RepositorySession after = loader.load(repo.root());
            assertEquals(CacheStatus.Kind.DISABLED, after.cacheStatus().kind(), "关着缓存时不会因为改写而建缓存");
            BookmarkEntry dangling = service.entries(before.record().repoId(), after).get(0);
            assertFalse(dangling.valid(), "没有缓存时也要能发现历史被改写");
            assertEquals("关缓存时写的笔记", dangling.bookmark().note());
            assertEquals(saved.bookmarkId(), dangling.bookmark().bookmarkId());
        }
    }

    private static void awaitWrites(PersistenceService persistence) throws InterruptedException {
        assertTrue(persistence.runtime().awaitWrites(TIMEOUT), "等待写盘超时");
    }

    private static int commitCount(TestRepo repo) {
        String output = repo.git("rev-list", "--count", "HEAD");
        return Integer.parseInt(output.strip());
    }
}
