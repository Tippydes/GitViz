package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.CommitBookmark;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.testutil.TestRepo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 历史被改写后书签变为失效（§3.7 表 18"历史被改写"、§3.8、#16 验收标准）。
 *
 * <p>这里用真实的 git 仓库执行 {@code commit --amend}，而不是手工构造一个"提交表里没有它"的会话：
 * 只有真正改写历史，才能同时验证"缓存按新 HEAD 重建"和"书签按新提交表重新匹配"这两步。
 */
class BookmarkDanglingTest {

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
}
