package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.PersistenceNotice;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.persistence.AtomicFileWriter;
import edu.pbl.gitviz.persistence.DataDirectory;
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
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    private static RepositoryRecord recordFor(Path path) {
        return RepositoryRecord.firstOpened(UUID.randomUUID(), path, "a".repeat(40), 1, OffsetDateTime.now(CLOCK));
    }
}
