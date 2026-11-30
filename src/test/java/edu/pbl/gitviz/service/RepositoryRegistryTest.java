package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.persistence.DataDirectory;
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
import java.util.UUID;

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
    void aBrokenDataFileStillLetsTheProgramStart() throws Exception {
        Path dataRoot = temp.resolve("data");
        Files.createDirectories(dataRoot);
        Files.writeString(new DataDirectory(dataRoot).repositoriesFile(), "{ 这不是合法 JSON");

        try (RepositoryRegistry registry = RepositoryRegistry.open(dataRoot, CLOCK)) {
            assertTrue(registry.recentRepositories().isEmpty(), "读不出来时先以空列表启动，完整恢复见 #5");
        }
    }

    @Test
    void aBrokenDataFileIsNeverOverwrittenByALaterOpen() throws Exception {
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
        Path fileAsDir = Files.writeString(temp.resolve("not-a-dir"), "x");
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
        return RepositoryRecord.firstOpened(UUID.randomUUID(), path, null, 1, OffsetDateTime.now(CLOCK));
    }
}
