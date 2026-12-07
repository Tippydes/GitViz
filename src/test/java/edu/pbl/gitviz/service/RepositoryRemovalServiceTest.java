package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.ActiveTab;
import edu.pbl.gitviz.model.CommitBookmark;
import edu.pbl.gitviz.model.RangeType;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.persistence.BookmarkStore;
import edu.pbl.gitviz.persistence.DataDirectory;
import edu.pbl.gitviz.persistence.FilterPresetStore;
import edu.pbl.gitviz.persistence.RepositoryStore;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「从列表移除」的两条路径与崩溃后的数据一致性（§2.2.6(c)、§3.7、#20）。
 *
 * <p>三类断言值得强调：
 * <ul>
 *   <li>两种方式各自在磁盘上留下什么；</li>
 *   <li>在任意两步之间"崩溃"后都不存在指向已删仓库的孤儿书签 / 方案，残留缓存目录在下次启动时被清理；</li>
 *   <li>归档后重新打开同一路径，书签与方案随记录一起恢复。</li>
 * </ul>
 */
class RepositoryRemovalServiceTest {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-03T02:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @TempDir
    Path temp;

    @Test
    void keepingUserDataArchivesTheRecordAndDeletesOnlyTheCache() throws Exception {
        Path dataRoot = temp.resolve("data");
        Path repoPath = temp.resolve("仓库A");
        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            BookmarkService bookmarks = BookmarkService.open(persistence, registry);
            FilterPresetService presets = FilterPresetService.open(persistence, registry);
            RepositoryRemovalService removal = new RepositoryRemovalService(registry, bookmarks, presets);

            RepositoryRecord record = registerRepo(registry, repoPath);
            bookmarks.save(bookmarkFor(record.repoId()));
            savePreset(presets, record.repoId());
            writeCache(dataRoot, record.repoId(), 64);
            registry.awaitWrites(TIMEOUT);

            RepositoryRemovalService.InUse inUse = removal.inspect(record);
            assertEquals(1, inUse.bookmarkCount());
            assertEquals(1, inUse.presetCount());
            assertTrue(inUse.cacheBytes() > 0);

            RepositoryRemovalService.Result result =
                    removal.remove(record, RepositoryRemovalService.Mode.KEEP_USER_DATA);

            assertTrue(result.archived());
            assertFalse(result.recordRemoved());
            assertTrue(result.cacheRemoved(), "保留方式也要删缓存（可重建）");

            RepositoryRecord archived = registry.findById(record.repoId()).orElseThrow();
            assertTrue(archived.archived(), "记录只是归档，不能真删");
            assertTrue(registry.recentRepositories().isEmpty(), "归档后不出现在最近列表里");
            assertEquals(1, bookmarks.forRepository(record.repoId()).size(), "书签原样保留");
            assertEquals(1, presets.forRepository(record.repoId()).size(), "方案原样保留");
            assertFalse(Files.exists(cacheDir(dataRoot, record.repoId())), "缓存目录已删除");
            registry.awaitWrites(TIMEOUT);
        }
    }

    @Test
    void deletingUserDataRemovesBookmarksPresetsRecordAndCache() throws Exception {
        Path dataRoot = temp.resolve("data");
        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            BookmarkService bookmarks = BookmarkService.open(persistence, registry);
            FilterPresetService presets = FilterPresetService.open(persistence, registry);
            RepositoryRemovalService removal = new RepositoryRemovalService(registry, bookmarks, presets);

            RepositoryRecord doomed = registerRepo(registry, temp.resolve("要删的"));
            RepositoryRecord kept = registerRepo(registry, temp.resolve("留下的"));
            bookmarks.save(bookmarkFor(doomed.repoId()));
            savePreset(presets, doomed.repoId());
            writeCache(dataRoot, doomed.repoId(), 64);
            writeCache(dataRoot, kept.repoId(), 64);
            registry.awaitWrites(TIMEOUT);

            RepositoryRemovalService.Result result =
                    removal.remove(doomed, RepositoryRemovalService.Mode.DELETE_USER_DATA);

            assertEquals(1, result.bookmarksRemoved());
            assertEquals(1, result.presetsRemoved());
            assertTrue(result.recordRemoved());
            assertTrue(result.cacheRemoved());

            assertTrue(registry.findById(doomed.repoId()).isEmpty(), "记录已从列表中删掉");
            assertTrue(bookmarks.forRepository(doomed.repoId()).isEmpty());
            assertTrue(presets.forRepository(doomed.repoId()).isEmpty());
            assertFalse(Files.exists(cacheDir(dataRoot, doomed.repoId())));
            // 别的仓库完全不受影响
            assertEquals(List.of(kept.repoId()),
                    registry.recentRepositories().stream().map(RepositoryRecord::repoId).toList());
            assertTrue(Files.exists(cacheDir(dataRoot, kept.repoId())));
            registry.awaitWrites(TIMEOUT);
        }

        // 重启后也不会"复活"：单实例锁要先由上一个实例释放，所以放在 try 之外重新打开
        try (PersistenceService reopened = PersistenceService.open(dataRoot, CLOCK)) {
            assertEquals(1, RepositoryStore.load(reopened.runtime()).records().size());
            assertTrue(BookmarkStore.load(reopened.runtime()).bookmarks().isEmpty());
            assertTrue(FilterPresetStore.load(reopened.runtime()).presets().isEmpty());
        }
    }

    /**
     * 在每一步之后模拟崩溃（抛异常），检查都不存在孤儿：任何书签或方案都能找到所属仓库记录。
     */
    @Test
    void aCrashAfterAnyStepLeavesNoOrphanedUserData() throws Exception {
        for (RepositoryRemovalService.Step step : RepositoryRemovalService.Step.values()) {
            Path dataRoot = temp.resolve("data-" + step);
            String repoId;
            try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK);
                 RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
                BookmarkService bookmarks = BookmarkService.open(persistence, registry);
                FilterPresetService presets = FilterPresetService.open(persistence, registry);
                RepositoryRemovalService removal = new RepositoryRemovalService(registry, bookmarks, presets);

                RepositoryRecord record = registerRepo(registry, temp.resolve("仓库-" + step));
                repoId = record.repoId();
                bookmarks.save(bookmarkFor(repoId));
                savePreset(presets, repoId);
                writeCache(dataRoot, repoId, 64);
                registry.awaitWrites(TIMEOUT);

                assertThrows(IllegalStateException.class, () -> removal.remove(record,
                        RepositoryRemovalService.Mode.DELETE_USER_DATA, finished -> {
                            if (finished == step) {
                                throw new IllegalStateException("模拟在 " + step + " 之后崩溃");
                            }
                        }));
                registry.awaitWrites(TIMEOUT);
            }

            // 重新启动：读回来的数据里不能有指向"已经不存在的仓库"的书签或方案
            try (PersistenceService restarted = PersistenceService.open(dataRoot, CLOCK);
                 RepositoryRegistry registry = RepositoryRegistry.open(restarted)) {
                Set<String> liveRepoIds = new HashSet<>();
                for (RepositoryRecord record : RepositoryStore.load(restarted.runtime()).records()) {
                    liveRepoIds.add(record.repoId());
                }
                for (CommitBookmark bookmark : BookmarkStore.load(restarted.runtime()).bookmarks()) {
                    assertTrue(liveRepoIds.contains(bookmark.repoId()),
                            "在 " + step + " 之后崩溃留下了孤儿书签：" + bookmark.repoId());
                }
                for (var preset : FilterPresetStore.load(restarted.runtime()).presets()) {
                    assertTrue(liveRepoIds.contains(preset.repoId()),
                            "在 " + step + " 之后崩溃留下了孤儿方案：" + preset.repoId());
                }
                // 启动时的清理会把没有记录指向的缓存目录删掉（§3.6①）
                if (!liveRepoIds.contains(repoId)) {
                    assertFalse(Files.exists(cacheDir(dataRoot, repoId)),
                            "在 " + step + " 之后崩溃，残留缓存应在下次启动时被清理");
                }
                registry.awaitWrites(TIMEOUT);
            }
        }
    }

    @Test
    void reopeningAnArchivedRepositoryRestoresItsBookmarksAndPresets() throws Exception {
        Path dataRoot = temp.resolve("data");
        // 仓库所在目录名保持 ASCII：JDK 17 在非 UTF-8 的 locale 下会把中文路径编码坏，
        // ProcessBuilder 启动 git 时报 "Cannot run program "git" (in directory ...): error=2"
        // （JDK 18 起 file.encoding 默认 UTF-8，所以只在 CI 的 JDK 17 任务上暴露）
        TestRepo repo = TestRepo.init(temp.resolve("gitrepo"))
                .author("张同学", "zhang@example.com")
                .write("a.txt", "1");
        String head = repo.commit("初始提交");

        String repoId;
        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            BookmarkService bookmarks = BookmarkService.open(persistence, registry);
            FilterPresetService presets = FilterPresetService.open(persistence, registry);
            RepositoryRemovalService removal = new RepositoryRemovalService(registry, bookmarks, presets);

            RepositorySession session = registry.newLoader(repo.gitService()).load(repo.root());
            repoId = session.record().repoId();
            // 打开成功后才写仓库记录（§2.3.2 ③）：书签必须挂在这条记录上
            registry.recordOpened(session.record());
            bookmarks.save(bookmarkAt(repoId, head));
            savePreset(presets, repoId);
            writeCache(dataRoot, repoId, 64);
            registry.awaitWrites(TIMEOUT);

            removal.remove(session.record(), RepositoryRemovalService.Mode.KEEP_USER_DATA);
            assertTrue(registry.findById(repoId).orElseThrow().archived());
            registry.awaitWrites(TIMEOUT);
        }

        // 重新启动后再次打开同一路径：按路径找到这条归档记录并取消归档，书签与方案随之恢复
        try (PersistenceService restarted = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(restarted)) {
            BookmarkService bookmarks = BookmarkService.open(restarted, registry);
            FilterPresetService presets = FilterPresetService.open(restarted, registry);

            RepositorySession reopened = registry.newLoader(repo.gitService()).load(repo.root());
            // 与 MainWindow 一样：打开成功后才写记录（§2.3.2 ③），写入的就是取消归档后的那条
            registry.recordOpened(reopened.record());

            assertEquals(repoId, reopened.record().repoId(), "打开的是同一条记录，不是新建一条");
            assertFalse(reopened.record().archived(), "再次打开时自动取消归档");
            assertEquals(1, bookmarks.forRepository(repoId).size(), "书签恢复");
            assertEquals(1, presets.forRepository(repoId).size(), "筛选方案恢复");
            assertEquals(1, registry.recentRepositories().size(), "记录重新出现在最近列表里");
            registry.awaitWrites(TIMEOUT);
        }
    }

    @Test
    void loweringTheLimitArchivesTheOldestRecordsAndDeletesTheirCaches() throws Exception {
        Path dataRoot = temp.resolve("data");
        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            // 1 条置顶 + 10 条未置顶；置顶的那条最久没打开，但不应计入上限、也不该被归档
            RepositoryRecord pinned = recordAt("置顶", 0, true);
            registry.recordOpened(pinned);
            writeCache(dataRoot, pinned.repoId(), 32);
            List<RepositoryRecord> records = new ArrayList<>();
            for (int i = 1; i <= 10; i++) {
                RepositoryRecord record = recordAt("仓库" + i, i, false);
                registry.recordOpened(record);
                writeCache(dataRoot, record.repoId(), 32);
                records.add(record);
            }
            registry.awaitWrites(TIMEOUT);

            assertEquals(7, registry.archiveExcess(3), "10 条未置顶、上限调到 3：最久没打开的 7 条归档");
            registry.awaitWrites(TIMEOUT);

            for (int i = 8; i <= 10; i++) {
                RepositoryRecord recent = registry.findById(records.get(i - 1).repoId()).orElseThrow();
                assertFalse(recent.archived(), "最近打开的 3 条保持未归档：" + recent.displayName());
                assertTrue(Files.exists(cacheDir(dataRoot, recent.repoId())), "未归档的缓存保留");
            }
            for (int i = 1; i <= 7; i++) {
                RepositoryRecord archived = registry.findById(records.get(i - 1).repoId()).orElseThrow();
                assertTrue(archived.archived(), "最久没打开的要归档：" + archived.displayName());
                assertFalse(Files.exists(cacheDir(dataRoot, archived.repoId())), "归档时顺带删缓存");
            }
            assertFalse(registry.findById(pinned.repoId()).orElseThrow().archived(), "置顶的不计入上限");
            assertTrue(registry.recentRepositories(3).contains(pinned), "置顶的仍在列表里");

            // 归档只隐藏记录：书签与方案不受影响
            assertEquals(0, registry.archiveExcess(3), "重复调用是幂等的");
        }
    }

    private static RepositoryRecord registerRepo(RepositoryRegistry registry, Path path) {
        RepositoryRecord record = RepositoryRecord.firstOpened(UUID.randomUUID(),
                path.toAbsolutePath().normalize(), "a".repeat(40), 1, OffsetDateTime.now(CLOCK));
        registry.recordOpened(record);
        return registry.findById(record.repoId()).orElseThrow();
    }

    private RepositoryRecord recordAt(String name, int dayOffset, boolean pinned) {
        OffsetDateTime openedAt = OffsetDateTime.now(CLOCK).minusDays(100 - dayOffset);
        return new RepositoryRecord(UUID.randomUUID().toString(),
                temp.resolve("repos").resolve(name).toAbsolutePath().normalize().toString(), name, "a".repeat(40),
                openedAt, openedAt, 1, 5, pinned, false, ActiveTab.HISTORY, null);
    }

    private static CommitBookmark bookmarkFor(String repoId) {
        return bookmarkAt(repoId, "b".repeat(40));
    }

    private static CommitBookmark bookmarkAt(String repoId, String commitHash) {
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        return new CommitBookmark(UUID.randomUUID().toString(), repoId, commitHash,
                "初始提交", "张同学", now, "笔记", List.of("复习"), now, now);
    }

    private static void savePreset(FilterPresetService presets, String repoId) {
        presets.save(new FilterPresetService.SaveRequest(repoId, "近一周",
                new FilterSnapshot(List.of(), RangeType.LAST_7_DAYS, null, null, null, false), false, false));
    }

    /** 造一个缓存目录（内容无所谓，只要占一点字节，让"将删除的缓存大小"不为 0）。 */
    private static void writeCache(Path dataRoot, String repoId, int bytes) throws Exception {
        Path dir = cacheDir(dataRoot, repoId);
        Files.createDirectories(dir);
        Files.write(dir.resolve("meta.json"), "x".repeat(bytes).getBytes(StandardCharsets.UTF_8));
    }

    private static Path cacheDir(Path dataRoot, String repoId) {
        return new DataDirectory(dataRoot).cacheDirectory().resolve(repoId);
    }
}
