package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.ActiveTab;
import edu.pbl.gitviz.model.PersistenceNotice;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.persistence.AtomicFileWriter;
import edu.pbl.gitviz.persistence.DataDirectory;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.testutil.TestRepo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
    void recentRepositoriesExcludeArchivedOnes() throws Exception {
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
    void dataDirectoryIsCreatedOnFirstRun() throws Exception {
        Path dataRoot = temp.resolve("data");

        try (RepositoryRegistry registry = RepositoryRegistry.open(dataRoot, CLOCK)) {
            assertTrue(Files.isDirectory(registry.dataDirectory()), "首次启动应创建数据目录");
            assertTrue(registry.recentRepositories().isEmpty());
        }
    }

    @Test
    void aBrokenDataFileIsQuarantinedAndRestoredFromBackupWhenAvailable() throws Exception {
        Path dataRoot = temp.resolve("data");
        Path repoA = Files.createDirectories(temp.resolve("仓库A"));
        try (PersistenceService ps = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry first = RepositoryRegistry.open(ps)) {
            first.recordOpened(recordFor(repoA));
            assertTrue(ps.awaitWrites(Duration.ofSeconds(10)));
        }
        // 第二次写入会生成 .bak；随后我们故意把主文件破坏
        try (PersistenceService ps = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry second = RepositoryRegistry.open(ps)) {
            second.recordOpened(recordFor(Files.createDirectories(temp.resolve("仓库B"))));
            assertTrue(ps.awaitWrites(Duration.ofSeconds(10)));
        }

        Path file = new DataDirectory(dataRoot).repositoriesFile();
        String broken = "{ 这不是合法 JSON";
        Files.writeString(file, broken, StandardCharsets.UTF_8);

        try (PersistenceService ps = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry recovered = RepositoryRegistry.open(ps)) {
            assertEquals(1, recovered.recentRepositories().size(), "应从 .bak 恢复上一个完整版本（1 条记录）");
            assertEquals("仓库A", recovered.recentRepositories().get(0).displayName());
            assertEquals(PersistenceNotice.Kind.RECOVERED_OR_REPAIRED, ps.notices().get(0).kind());
            assertTrue(ps.awaitWrites(Duration.ofSeconds(10)));
        }

        try (Stream<Path> files = Files.list(dataRoot)) {
            List<Path> corrupt = files
                    .filter(p -> p.getFileName().toString().startsWith("repositories.json.corrupt-"))
                    .toList();
            assertEquals(1, corrupt.size());
            assertEquals(broken, Files.readString(corrupt.get(0), StandardCharsets.UTF_8));
        }
    }

    @Test
    void aBrokenDataFileWithoutBackupIsQuarantinedBeforeSubsequentWrites() throws Exception {
        Path dataRoot = temp.resolve("data");
        Files.createDirectories(dataRoot);
        Path file = new DataDirectory(dataRoot).repositoriesFile();
        String original = "{ 这不是合法 JSON";
        Files.writeString(file, original, StandardCharsets.UTF_8);

        try (PersistenceService ps = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(ps)) {
            assertTrue(registry.recentRepositories().isEmpty());
            assertEquals(PersistenceNotice.Kind.RECOVERED_OR_REPAIRED, ps.notices().get(0).kind());

            registry.recordOpened(recordFor(Files.createDirectories(temp.resolve("仓库C"))));
            assertTrue(ps.awaitWrites(Duration.ofSeconds(10)));
        }

        assertTrue(Files.exists(file), "隔离损坏文件后，新保存的数据应正常写入");
        assertFalseExistsBackup(AtomicFileWriter.backupFileFor(file));
        try (Stream<Path> files = Files.list(dataRoot)) {
            List<Path> corrupt = files
                    .filter(p -> p.getFileName().toString().startsWith("repositories.json.corrupt-"))
                    .toList();
            assertEquals(1, corrupt.size(), "损坏的原文件必须保留在 .corrupt-<时间戳> 中不丢失");
            assertEquals(original, Files.readString(corrupt.get(0), StandardCharsets.UTF_8));
        }
    }

    private static void assertFalseExistsBackup(Path backup) {
        org.junit.jupiter.api.Assertions.assertFalse(Files.exists(backup));
    }

    @Test
    void filteringStillFindsRecordsBeyondTheVisibleLimit() throws Exception {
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
            // 界面线程的查找只比内存键：参数必须是解析过的真实路径（会话根目录、最近记录里的路径
            // 都是），这正是界面实际传入的形态；用户手输 8.3 短名那条路由后台预查负责
            // （RepositoryStoreTest 与 LoadTask 的已知记录预查），不在界面线程解析
            assertTrue(registry.findByPath(after.root()).isPresent(), "按新位置的真实路径应能找到这条记录");
            // Windows CI 的 %TEMP% 是 RUNNER~1 短路径：findByPath 只比内存键，必须由后台预查
            // （findKnownRecord 会解析真实路径）覆盖“短名写法也能命中同一条记录”（#31 AC7）
            assertTrue(registry.findKnownRecord(moved).isPresent(),
                    "按移动后的路径做后台预查也要命中这条记录（含 8.3 短名）");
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
    void missingPathsAreFoundByTheServiceLayer() throws Exception {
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
    void archivedRecordsAreNotPathChecked() throws Exception {
        try (RepositoryRegistry registry = RepositoryRegistry.open(temp.resolve("data"), CLOCK)) {
            RepositoryRecord archived = recordFor(temp.resolve("已经归档")).withArchived(true);
            registry.recordOpened(archived);

            assertTrue(registry.findMissingRepoIds().isEmpty(), "归档记录不显示，不必检查它的路径");
        }
    }

    @Test
    void unwritableDataRootStillStartsInMemoryWithoutCrashing() throws Exception {
        Path fileAsDir = Files.writeString(temp.resolve("not-a-dir"), "x", StandardCharsets.UTF_8);
        try (RepositoryRegistry registry = RepositoryRegistry.open(fileAsDir, CLOCK)) {
            registry.recordOpened(recordFor(Files.createDirectories(temp.resolve("仓库D"))));
            assertEquals(1, registry.recentRepositories().size());
        }
    }

    @Test
    void secondStandaloneRegistryOnSameDirectoryIsRejected() throws Exception {
        Path dataRoot = temp.resolve("data");
        try (RepositoryRegistry first = RepositoryRegistry.open(dataRoot, CLOCK)) {
            assertEquals(dataRoot.toAbsolutePath().normalize(), first.dataDirectory());
            assertThrows(AppAlreadyRunningException.class, () -> RepositoryRegistry.open(dataRoot, CLOCK));
        }
    }

    @Test
    void lastActiveTabPersistsAcrossRestartAndRestoresOnReopenForNormalAndEmptyRepos() throws Exception {
        Path dataRoot = temp.resolve("data");
        TestRepo normalRepo = TestRepo.init(temp.resolve("normal"));
        normalRepo.write("a.txt", "1\n").commit("初始化");
        TestRepo emptyRepo = TestRepo.init(temp.resolve("empty"));

        String normalId;
        String emptyId;
        try (RepositoryRegistry registry = RepositoryRegistry.open(dataRoot, CLOCK)) {
            RepositoryLoader loader = registry.newLoader(normalRepo.gitService());
            RepositorySession normalSession = loader.load(normalRepo.root());
            assertEquals(ActiveTab.HISTORY, normalSession.record().lastActiveTab());
            registry.recordOpened(normalSession.record());
            normalId = normalSession.record().repoId();

            RepositorySession emptySession = loader.load(emptyRepo.root());
            registry.recordOpened(emptySession.record());
            emptyId = emptySession.record().repoId();

            // 模拟切到统计页后返回首页/切换仓库/关窗（写入 STATS）；也验证 BOOKMARKS 能正常往返持久化
            assertEquals(Optional.of(ActiveTab.STATS),
                    registry.updateLastActiveTab(normalId, ActiveTab.STATS).map(RepositoryRecord::lastActiveTab));
            assertEquals(Optional.of(ActiveTab.STATS),
                    registry.updateLastActiveTab(emptyId, ActiveTab.STATS).map(RepositoryRecord::lastActiveTab));
            // 同值重复调用保持幂等
            assertEquals(Optional.of(ActiveTab.STATS),
                    registry.updateLastActiveTab(normalId, ActiveTab.STATS).map(RepositoryRecord::lastActiveTab));
            assertTrue(registry.updateLastActiveTab(UUID.randomUUID().toString(), ActiveTab.STATS).isEmpty());
            registry.awaitWrites(Duration.ofSeconds(10));
        }

        // 重启应用后重新打开两个仓库：记录中的 lastActiveTab 仍为 STATS（T03）
        try (RepositoryRegistry reopened = RepositoryRegistry.open(dataRoot, CLOCK)) {
            RepositoryLoader loader = reopened.newLoader(normalRepo.gitService());
            RepositorySession normalReopened = loader.load(normalRepo.root());
            RepositorySession emptyReopened = loader.load(emptyRepo.root());

            assertEquals(ActiveTab.STATS, normalReopened.record().lastActiveTab());
            assertEquals(ActiveTab.STATS, emptyReopened.record().lastActiveTab());

            // 停在 BOOKMARKS（或由新版本写入）也能持久化并在覆写为 HISTORY 后更新
            reopened.updateLastActiveTab(normalId, ActiveTab.BOOKMARKS);
            reopened.awaitWrites(Duration.ofSeconds(10));
        }

        try (RepositoryRegistry checkBookmarks = RepositoryRegistry.open(dataRoot, CLOCK)) {
            assertEquals(ActiveTab.BOOKMARKS, checkBookmarks.findById(normalId).orElseThrow().lastActiveTab());
            checkBookmarks.updateLastActiveTab(normalId, ActiveTab.HISTORY);
            checkBookmarks.awaitWrites(Duration.ofSeconds(10));
        }

        try (RepositoryRegistry checkHistory = RepositoryRegistry.open(dataRoot, CLOCK)) {
            assertEquals(ActiveTab.HISTORY, checkHistory.findById(normalId).orElseThrow().lastActiveTab());
        }
    }

    private static RepositoryRecord recordFor(Path path) {
        return RepositoryRecord.firstOpened(UUID.randomUUID(), path, "a".repeat(40), 1, OffsetDateTime.now(CLOCK));
    }
}
