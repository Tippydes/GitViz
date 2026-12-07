package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.ActiveTab;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.HeadInfo;
import edu.pbl.gitviz.model.RepositoryRecord;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static edu.pbl.gitviz.service.TestCommits.commit;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 会话构建时一次算好的作者汇总（§2.3.3、§3.3.3 第 8 步）：P3 的筛选栏与状态栏、P4 的统计
 * 都读这一份，界面不再各自遍历提交。
 */
class RepositorySessionTest {

    /** 绝对路径：记录现在会校验 path 为绝对路径，合成样本也不能用相对路径。 */
    private static final Path REPO = Path.of("").toAbsolutePath().resolve("repo");

    @Test
    void authorsAreSummarizedWhenTheSessionIsBuilt() {
        List<CommitRecord> commits = List.of(
                commit("a000000000000000000000000000000000000001", "李同学", "Li@Example.com", "修复登录",
                        "2026-11-02T10:00:00+08:00"),
                commit("b000000000000000000000000000000000000002", "旧名字", "li@example.com", "补充文档",
                        "2026-11-01T10:00:00+08:00"),
                commit("c000000000000000000000000000000000000003", "张同学", "zhang@example.com", "初始化",
                        "2026-11-01T09:00:00+08:00"));

        RepositoryRecord record = RepositoryRecord.firstOpened(UUID.randomUUID(), REPO,
                commits.get(commits.size() - 1).hash(), commits.size(), OffsetDateTime.parse("2026-11-30T09:00:00+08:00"));
        RepositorySession session = new RepositorySession(REPO,
                new HeadInfo(commits.get(0).hash(), "refs/heads/main"), commits, List.of(), record,
                CacheStatus.hit(OffsetDateTime.parse("2026-11-30T09:00:00+08:00")));

        assertEquals(2, session.authorCount(), "邮箱大小写不同仍是同一位作者");
        assertEquals("li@example.com", session.authors().get(0).email(), "提交多的排在前面");
        assertEquals(2, session.authors().get(0).commitCount());
        assertEquals("李同学", session.authors().get(0).displayName(), "显示名取最近一次提交使用的名字");
        assertEquals(1, session.authors().get(1).commitCount());
    }

    @Test
    void anEmptyRepositoryHasNoAuthors() {
        RepositoryRecord record = RepositoryRecord.firstOpened(UUID.randomUUID(), REPO, null, 0,
                OffsetDateTime.parse("2026-11-30T09:00:00+08:00"));
        RepositorySession session = RepositorySession.empty(REPO, record);

        assertTrue(session.authors().isEmpty());
        assertEquals(0, session.authorCount());
    }

    @Test
    void authorsAreImmutableLikeCommits() {
        List<CommitRecord> commits = List.of(
                commit("a000000000000000000000000000000000000001", "李同学", "li@example.com", "初始化",
                        "2026-11-01T10:00:00+08:00"));
        RepositoryRecord record = RepositoryRecord.firstOpened(UUID.randomUUID(), REPO,
                commits.get(0).hash(), commits.size(), OffsetDateTime.parse("2026-11-30T09:00:00+08:00"));
        RepositorySession session = new RepositorySession(REPO,
                new HeadInfo(commits.get(0).hash(), "refs/heads/main"), commits, List.of(), record,
                CacheStatus.hit(OffsetDateTime.parse("2026-11-30T09:00:00+08:00")));

        // §2.3.3：会话不可变。调用方拿到 authors() 也改不动内部状态
        assertThrows(UnsupportedOperationException.class, () -> session.authors().clear());
        assertEquals(1, session.authorCount());
    }

    @Test
    void withLastActiveTabUpdatesOnlyTheRecordTab() {
        List<CommitRecord> commits = List.of(
                commit("a000000000000000000000000000000000000001", "李同学", "li@example.com", "初始化",
                        "2026-11-01T10:00:00+08:00"));
        RepositoryRecord record = RepositoryRecord.firstOpened(UUID.randomUUID(), REPO,
                commits.get(0).hash(), commits.size(), OffsetDateTime.parse("2026-11-30T09:00:00+08:00"));
        RepositorySession session = new RepositorySession(REPO,
                new HeadInfo(commits.get(0).hash(), "refs/heads/main"), commits, List.of("w"), record,
                CacheStatus.hit(OffsetDateTime.parse("2026-11-30T09:00:00+08:00")));

        RepositorySession updated = session.withLastActiveTab(ActiveTab.STATS);

        assertEquals(ActiveTab.STATS, updated.record().lastActiveTab());
        assertEquals(ActiveTab.HISTORY, session.record().lastActiveTab());
        assertEquals(session.commits(), updated.commits());
        assertEquals(session.authors(), updated.authors());
        assertEquals(session.warnings(), updated.warnings());
        assertEquals(session.head(), updated.head());
        assertEquals(session.cacheStatus(), updated.cacheStatus());
    }

    @Test
    void withStatsReadyAndWithCacheStatusProduceNewImmutableSessions() {
        CommitRecord metaOnly = new CommitRecord(
                "a000000000000000000000000000000000000001", List.of(), "李同学", "li@example.com",
                java.util.Optional.empty(), "初始化", List.of(), false);
        RepositoryRecord record = RepositoryRecord.firstOpened(UUID.randomUUID(), REPO,
                metaOnly.hash(), 1, OffsetDateTime.parse("2026-11-30T09:00:00+08:00"));
        RepositorySession stage1 = new RepositorySession(REPO,
                new HeadInfo(metaOnly.hash(), "refs/heads/main"), List.of(metaOnly), List.of(), record,
                CacheStatus.none(), false, true);

        assertFalse(stage1.statsReady());
        assertTrue(stage1.cacheCorruptRebuild());

        CommitRecord fullCommit = commit(metaOnly.hash(), "李同学", "li@example.com", "初始化",
                "2026-11-01T10:00:00+08:00");
        RepositorySession stage2 = stage1.withStatsReady(List.of(fullCommit), List.of("w"), CacheStatus.none());
        assertTrue(stage2.statsReady());
        assertFalse(stage1.statsReady(), "原阶段一会话必须保持不可变");
        assertTrue(stage2.cacheCorruptRebuild());

        RepositorySession cached = stage2.withCacheStatus(CacheStatus.rebuilt());
        assertEquals(CacheStatus.Kind.REBUILT_CORRUPT, cached.cacheStatus().kind());
        assertEquals(CacheStatus.Kind.NONE, stage2.cacheStatus().kind());
    }
}
