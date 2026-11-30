package edu.pbl.gitviz.persistence;

import edu.pbl.gitviz.model.PersistenceNotice;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PersistenceRuntimeTest {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-11-30T08:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @TempDir
    Path temp;

    @Test
    void initializesDirectoryCleansTempFilesOpensLogAndReleasesLockOnClose() throws Exception {
        Path dataRoot = temp.resolve("data");
        Path cacheDir = Files.createDirectories(dataRoot.resolve("cache").resolve("repo-1"));
        Path stale = Files.writeString(cacheDir.resolve("commits.csv.tmp"), "半成品", StandardCharsets.UTF_8);

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            assertFalse(runtime.isReadOnly());
            assertTrue(runtime.notices().isEmpty());
            assertFalse(Files.exists(stale), "可写启动时应清理残留 .tmp");
            assertTrue(Files.exists(runtime.dataDirectory().lockFile()));
            assertTrue(Files.exists(runtime.dataDirectory().logsDirectory().resolve("gitviz-2026-11-30.log")));
        }

        try (PersistenceRuntime reopened = PersistenceRuntime.open(dataRoot, CLOCK)) {
            assertFalse(reopened.isReadOnly(), "关闭前一个运行时后，新实例应能再次拿到锁");
        }
    }

    @Test
    void rejectsSecondInstanceWithoutTouchingRunningTempFiles() throws Exception {
        Path dataRoot = temp.resolve("data");
        try (PersistenceRuntime first = PersistenceRuntime.open(dataRoot, CLOCK)) {
            Path inProgressTemp = Files.writeString(dataRoot.resolve("repositories.json.tmp"), "正在写入",
                    StandardCharsets.UTF_8);

            assertThrows(InstanceAlreadyRunningException.class, () -> PersistenceRuntime.open(dataRoot, CLOCK));
            assertTrue(Files.exists(inProgressTemp), "第二个实例被拒绝时，不能误删第一个实例正在写的 .tmp");
            assertFalse(first.isReadOnly());
        }
    }

    @Test
    void entersReadOnlyModeWhenDataDirectoryCannotBeCreated() throws Exception {
        Path fileInsteadOfDir = Files.writeString(temp.resolve("not-a-dir"), "x", StandardCharsets.UTF_8);

        try (PersistenceRuntime runtime = PersistenceRuntime.open(fileInsteadOfDir, CLOCK)) {
            assertTrue(runtime.isReadOnly());
            assertEquals(1, runtime.notices().size());
            PersistenceNotice notice = runtime.notices().get(0);
            assertEquals(PersistenceNotice.Kind.READ_ONLY_MODE, notice.kind());
            assertTrue(notice.persistent());
            assertTrue(notice.offerOpenDataDirectory());

            runtime.submitWrite(fileInsteadOfDir.resolve("repositories.json"), "{}");
            assertTrue(runtime.awaitWrites(TIMEOUT));
        }
    }

    @Test
    void entersReadOnlyModeWhenWriteProbeFailsAndSkipsDiskWrites() throws Exception {
        Path dataRoot = Files.createDirectories(temp.resolve("data"));
        Path existingFile = Files.writeString(dataRoot.resolve("repositories.json"), "{\"schemaVersion\":1}",
                StandardCharsets.UTF_8);

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK,
                data -> { throw new IOException("目录被写保护"); }, new AtomicFileWriter())) {
            assertTrue(runtime.isReadOnly());
            assertEquals(PersistenceNotice.Kind.READ_ONLY_MODE, runtime.notices().get(0).kind());

            // 探测失败进入只读模式后已释放锁，另一个只读实例不会被误拦
            try (PersistenceRuntime secondReadOnly = PersistenceRuntime.open(dataRoot, CLOCK,
                    data -> { throw new IOException("目录被写保护"); }, new AtomicFileWriter())) {
                assertTrue(secondReadOnly.isReadOnly());
            }

            runtime.submitWrite(existingFile, "{\"schemaVersion\":1,\"repositories\":[]}");
            assertTrue(runtime.awaitWrites(TIMEOUT));
        }

        assertEquals("{\"schemaVersion\":1}", Files.readString(existingFile, StandardCharsets.UTF_8),
                "只读模式下不能覆盖已有文件");
    }

    @Test
    void entersReadOnlyModeWhenLockFileCannotBeOpenedDueToIoError() throws Exception {
        Path dataRoot = Files.createDirectories(temp.resolve("data"));
        // 用同名目录占位 app.lock，触发 FileChannel.open 抛出 IOException，验证回退到只读模式而非误报程序已在运行
        Files.createDirectories(dataRoot.resolve("app.lock"));

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            assertTrue(runtime.isReadOnly());
            assertEquals(PersistenceNotice.Kind.READ_ONLY_MODE, runtime.notices().get(0).kind());
        }
    }

    @Test
    void executorWriteFailureDoesNotCrashAndLogsAndEmitsNotice() throws Exception {
        Path dataRoot = temp.resolve("data");
        List<PersistenceNotice> received = new CopyOnWriteArrayList<>();

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            runtime.addNoticeListener(received::add);
            Path blocked = Files.createDirectories(dataRoot.resolve("blocked.json"));
            Path valid = dataRoot.resolve("valid.json");

            runtime.submitWrite(blocked, "写不进去");
            runtime.submitWrite(valid, "后续写盘正常");
            assertTrue(runtime.awaitWrites(TIMEOUT));

            assertEquals("后续写盘正常", Files.readString(valid, StandardCharsets.UTF_8));
            assertEquals(1, received.size());
            assertEquals(PersistenceNotice.Kind.WRITE_FAILED, received.get(0).kind());
            assertTrue(received.get(0).offerOpenDataDirectory());
        }

        String logText = Files.readString(dataRoot.resolve("logs").resolve("gitviz-2026-11-30.log"),
                StandardCharsets.UTF_8);
        assertTrue(logText.contains("[ERROR]"), "写盘失败应记录到运行日志");
    }
}
