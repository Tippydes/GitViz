package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.persistence.DataDirectory;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.testutil.TestRepo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 服务层门面：界面只通过这里拿"最近仓库"，排序、上限与归档过滤都在服务层完成。
 */
class RepositoryRegistryTest {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-11-30T02:00:00Z"), ZoneId.of("Asia/Shanghai"));

    @TempDir
    Path temp;

    @Test
    void recentRepositoriesExcludeArchivedOnes() throws IOException {
        try (RepositoryRegistry registry = RepositoryRegistry.open(temp.resolve("data"), CLOCK)) {
            Path first = Files.createDirectories(temp.resolve("仓库A"));
            Path second = Files.createDirectories(temp.resolve("仓库B"));

            RepositoryRecord a = recordFor(first);
            registry.recordOpened(a);
            RepositoryRecord b = recordFor(second);
            registry.recordOpened(b);
            registry.awaitWrites(Duration.ofSeconds(10));

            assertEquals(2, registry.recentRepositories().size());

            registry.recordOpened(b.withArchived(true));

            assertEquals(1, registry.recentRepositories().size(), "归档的仓库不出现在最近列表里");
            assertEquals(2, registry.records().size(), "但记录本身仍然保留");
        }
    }

    @Test
    void dataDirectoryIsCreatedOnFirstRun() throws IOException {
        Path dataRoot = temp.resolve("data");

        try (RepositoryRegistry registry = RepositoryRegistry.open(dataRoot, CLOCK)) {
            assertTrue(Files.isDirectory(registry.dataDirectory()), "首次启动应创建数据目录");
            assertTrue(registry.recentRepositories().isEmpty());
        }
    }

    @Test
    void aBrokenDataFileStillLetsTheProgramStart() throws IOException {
        Path dataRoot = temp.resolve("data");
        Files.createDirectories(dataRoot);
        Files.writeString(new DataDirectory(dataRoot).repositoriesFile(), "{ 这不是合法 JSON");

        try (RepositoryRegistry registry = RepositoryRegistry.open(dataRoot, CLOCK)) {
            assertTrue(registry.recentRepositories().isEmpty(), "读不出来时先以空列表启动，完整恢复见 #5");
        }
    }

    @Test
    void aBrokenDataFileIsNeverOverwrittenByALaterOpen() throws IOException {
        Path dataRoot = temp.resolve("data");
        Files.createDirectories(dataRoot);
        Path file = new DataDirectory(dataRoot).repositoriesFile();
        String original = "{ 这不是合法 JSON";
        Files.writeString(file, original);

        try (RepositoryRegistry registry = RepositoryRegistry.open(dataRoot, CLOCK)) {
            registry.recordOpened(recordFor(Files.createDirectories(temp.resolve("仓库C"))));
            registry.awaitWrites(Duration.ofSeconds(10));
        }

        assertEquals(original, Files.readString(file),
                "读不出来的原文件不能被覆盖：否则用户数据和原本完好的 .bak 都会被顶掉");
    }

    @Test
    void filteringStillFindsRecordsBeyondTheVisibleLimit() throws IOException {
        try (RepositoryRegistry registry = RepositoryRegistry.open(temp.resolve("data"), CLOCK)) {
            for (int i = 1; i <= 12; i++) {
                registry.recordOpened(recordFor(Files.createDirectories(temp.resolve("repo-" + i))));
            }

            assertEquals(10, registry.recentRepositories().size(), "未置顶的默认只显示 10 条");

            RecentRepos.Listing filtered = registry.recentRepositories("repo-12");
            assertEquals(1, filtered.visible().size(), "排在默认上限之外的仓库，过滤后仍要能搜到");
            assertEquals(12, registry.recentRepositories("").nonPinnedTotal(),
                    "底部“共 N 条未置顶”要用过滤后的总数，不能被提前截断");
        }
    }

    @Test
    void relocatingAMovedRepositoryKeepsTheRepoIdAndASingleRecord() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        String rootCommit = repo.write("a.txt", "1\n").commit("初始化");
        Path original = repo.root();
        // 移动后的目录用 ASCII 名：Linux JDK 17 会用 GBK 编码 ProcessBuilder 的路径，
        // 处于非 ASCII 目录下的仓库拉不起 git（见 TestRepo 类注释）；中文路径由
        // RepositoryRecordTest 覆盖，那里不需要启动进程
        Path moved = temp.resolve("moved-repo");

        try (RepositoryRegistry registry = RepositoryRegistry.open(temp.resolve("data"), CLOCK)) {
            RepositoryLocation before = registry.newLoader(repo.gitService())
                    .inspect(original, new CancellationToken());
            RepositoryRecord record = RepositoryRecord.firstOpened(UUID.randomUUID(), before.root(),
                    before.rootCommitHash(), before.commitCount(), OffsetDateTime.now(CLOCK));
            registry.recordOpened(record);

            Files.move(original, moved);

            RepositoryLocation after = registry.newLoader(repo.gitService())
                    .inspect(moved, new CancellationToken());
            assertEquals(before.rootCommitHash(), after.rootCommitHash(), "移动文件夹不会改变根提交");
            registry.relocate(record, after.root(), after.rootCommitHash(), after.commitCount());

            assertEquals(1, registry.records().size(), "重新定位只改这一条记录，不会新增");
            RepositoryRecord relocated = registry.records().get(0);
            assertEquals(record.repoId(), relocated.repoId(), "repoId 不变，书签、方案与缓存才能保留");
            assertEquals(moved.toRealPath().toString(), relocated.path());
            assertEquals(rootCommit, relocated.rootCommitHash());
            assertEquals(before.commitCount(), relocated.lastCommitCount(), "提交数跟着根提交一起换");
            assertEquals(record.openCount(), relocated.openCount(), "重新定位不是一次新的打开");
            // 用 inspect 返回的根目录查：Windows CI 的 %TEMP% 可能是 8.3 短路径，
            // 与 git 报出的长路径不是同一个字符串
            assertTrue(registry.findByPath(after.root()).isPresent(), "按新位置应能找到这条记录");
            assertEquals(1, registry.recentRepositories().size());
        }
    }

    @Test
    void pinningAndRenamingApplyToTheLatestRecordAndAreWrittenImmediately() throws Exception {
        Path dataRoot = temp.resolve("data");
        Path repoPath = Files.createDirectories(temp.resolve("仓库"));
        UUID repoId = UUID.randomUUID();

        try (RepositoryRegistry registry = RepositoryRegistry.open(dataRoot, CLOCK)) {
            RepositoryRecord record = RepositoryRecord.firstOpened(repoId, repoPath, null, 0,
                    OffsetDateTime.now(CLOCK));
            registry.recordOpened(record);
            // 两次操作都拿最初的快照：第二次不能把第一次的置顶覆盖掉
            registry.setPinned(record, true);
            registry.rename(record, "  新名字  ");
            registry.awaitWrites(Duration.ofSeconds(10));
        }

        try (RepositoryRegistry reopened = RepositoryRegistry.open(dataRoot, CLOCK)) {
            RepositoryRecord record = reopened.records().get(0);
            assertEquals(repoId.toString(), record.repoId());
            assertTrue(record.pinned(), "置顶要立即写进文件");
            assertEquals("新名字", record.displayName());
        }
    }

    @Test
    void missingPathsAreFoundByTheServiceLayer() throws IOException {
        try (RepositoryRegistry registry = RepositoryRegistry.open(temp.resolve("data"), CLOCK)) {
            Path alive = Files.createDirectories(temp.resolve("还在"));
            Path gone = temp.resolve("已经不在了");
            RepositoryRecord aliveRecord = recordFor(alive);
            RepositoryRecord goneRecord = recordFor(gone);
            registry.recordOpened(aliveRecord);
            registry.recordOpened(goneRecord);

            // 界面渲染时只读这一份结果，不在单元格里调 Files.isDirectory（断开的网络盘会卡住 FX 线程）
            Set<String> missing = registry.findMissingRepoIds();

            assertEquals(Set.of(goneRecord.repoId()), missing);
            assertFalse(missing.contains(aliveRecord.repoId()));
        }
    }

    @Test
    void archivedRecordsAreNotPathChecked() throws IOException {
        try (RepositoryRegistry registry = RepositoryRegistry.open(temp.resolve("data"), CLOCK)) {
            RepositoryRecord archived = recordFor(temp.resolve("已经归档")).withArchived(true);
            registry.recordOpened(archived);

            assertTrue(registry.findMissingRepoIds().isEmpty(), "归档记录不显示，不必检查它的路径");
        }
    }

    private static RepositoryRecord recordFor(Path path) {
        return RepositoryRecord.firstOpened(UUID.randomUUID(), path, null, 1, OffsetDateTime.now(CLOCK));
    }
}
