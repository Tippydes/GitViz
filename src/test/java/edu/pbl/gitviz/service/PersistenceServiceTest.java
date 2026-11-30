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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PersistenceServiceTest {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-11-30T08:00:00Z"), ZoneId.of("Asia/Shanghai"));

    @TempDir
    Path temp;

    @Test
    void secondInstanceThrowsAppAlreadyRunningExceptionUntilFirstCloses() throws Exception {
        Path dataRoot = temp.resolve("data");

        try (PersistenceService first = PersistenceService.open(dataRoot, CLOCK)) {
            assertFalse(first.isReadOnly());
            assertEquals(dataRoot.toAbsolutePath().normalize(), first.dataDirectory());
            assertThrows(AppAlreadyRunningException.class, () -> PersistenceService.open(dataRoot, CLOCK));
        }

        try (PersistenceService reopened = PersistenceService.open(dataRoot, CLOCK)) {
            assertFalse(reopened.isReadOnly());
        }
    }

    @Test
    void readOnlyModeKeepsExistingRepositoriesUsableInMemoryWithoutWritingToDisk() throws Exception {
        Path dataRoot = temp.resolve("data");
        Path existingRepo = Files.createDirectories(temp.resolve("已有仓库"));
        Path newRepo = Files.createDirectories(temp.resolve("新增仓库"));

        // 先正常启动并写入一条仓库记录
        try (PersistenceService first = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(first)) {
            RepositoryRecord record = RepositoryRecord.firstOpened(
                    UUID.randomUUID(), existingRepo, null, 3, OffsetDateTime.now(CLOCK));
            registry.recordOpened(record);
            assertTrue(first.awaitWrites(Duration.ofSeconds(10)));
        }

        Path repoFile = new DataDirectory(dataRoot).repositoriesFile();
        String savedJson = Files.readString(repoFile, StandardCharsets.UTF_8);

        // 下次启动时写入探测失败 → 进入只读模式，但已有数据仍可用，本次修改只在内存中有效
        try (PersistenceService readOnly = PersistenceService.open(dataRoot, CLOCK,
                data -> { throw new IOException("只读磁盘"); }, new AtomicFileWriter());
             RepositoryRegistry registry = RepositoryRegistry.open(readOnly)) {
            assertTrue(readOnly.isReadOnly());
            assertEquals(PersistenceNotice.Kind.READ_ONLY_MODE, readOnly.notices().get(0).kind());
            assertEquals(1, registry.recentRepositories().size());
            assertEquals("已有仓库", registry.recentRepositories().get(0).displayName());

            RepositoryRecord extra = RepositoryRecord.firstOpened(
                    UUID.randomUUID(), newRepo, null, 1, OffsetDateTime.now(CLOCK));
            registry.recordOpened(extra);
            assertEquals(2, registry.recentRepositories().size(), "本次运行中的修改应在内存中生效");
            assertTrue(readOnly.awaitWrites(Duration.ofSeconds(10)));
        }

        assertEquals(savedJson, Files.readString(repoFile, StandardCharsets.UTF_8),
                "只读模式下退出后，磁盘上的 repositories.json 必须保持原样");
    }

    @Test
    void borrowingSharedPersistenceServiceDoesNotCloseItWhenRegistryCloses() throws Exception {
        Path dataRoot = temp.resolve("data");
        try (PersistenceService shared = PersistenceService.open(dataRoot, CLOCK)) {
            RepositoryRegistry borrowed = RepositoryRegistry.open(shared);
            borrowed.close();

            // 共享生命周期仍应处于锁定状态，第二个实例仍被阻止
            assertThrows(AppAlreadyRunningException.class, () -> PersistenceService.open(dataRoot, CLOCK));
        }
    }
}
