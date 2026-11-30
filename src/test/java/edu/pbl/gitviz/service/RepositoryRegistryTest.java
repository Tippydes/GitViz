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
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

            RepositoryRecord a = registry.prepareOpen(first, null, 1);
            registry.recordOpened(a);
            RepositoryRecord b = registry.prepareOpen(second, null, 1);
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
}
