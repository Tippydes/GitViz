package edu.pbl.gitviz.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppLogTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @TempDir
    Path temp;

    @Test
    void writesDailyUtf8LogWithoutBomIncludingChineseAndErrors() throws IOException {
        Path logsDir = temp.resolve("logs");
        Clock clock = Clock.fixed(Instant.parse("2026-11-30T08:15:30Z"), SHANGHAI);

        try (AppLog log = AppLog.open(logsDir, clock)) {
            log.info("启动完成：共加载 3 个仓库");
            log.error("写入 repositories.json 失败", new IOException("磁盘已满"));
        }

        Path logFile = logsDir.resolve("gitviz-2026-11-30.log");
        assertTrue(Files.exists(logFile), "按天生成日志 gitviz-yyyy-MM-dd.log");
        byte[] bytes = Files.readAllBytes(logFile);
        assertFalse(bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF, "日志文件不写 BOM");

        String content = new String(bytes, StandardCharsets.UTF_8);
        assertTrue(content.contains("2026-11-30T16:15:30+08:00"), "日志包含带时区时间戳");
        assertTrue(content.contains("[INFO] 启动完成：共加载 3 个仓库"));
        assertTrue(content.contains("[ERROR] 写入 repositories.json 失败"));
        assertTrue(content.contains("java.io.IOException: 磁盘已满"));
    }

    @Test
    void rollsOverToNewDailyFileWhenClockAdvancesPastMidnight() throws IOException {
        Path logsDir = temp.resolve("logs");
        MutableClock clock = new MutableClock(Instant.parse("2026-11-30T15:59:59Z"), SHANGHAI); // 23:59:59 +08:00

        try (AppLog log = AppLog.open(logsDir, clock)) {
            log.info("跨天前");
            clock.setInstant(Instant.parse("2026-11-30T16:00:01Z")); // 2026-12-01 00:00:01 +08:00
            log.warn("跨天后");
        }

        assertTrue(Files.readString(logsDir.resolve("gitviz-2026-11-30.log"), StandardCharsets.UTF_8).contains("跨天前"));
        assertTrue(Files.readString(logsDir.resolve("gitviz-2026-12-01.log"), StandardCharsets.UTF_8).contains("跨天后"));
    }

    @Test
    void prunesLogsOlderThanSevenDaysOnOpenAndKeepsRecentSevenDaysAndOtherFiles() throws IOException {
        Path logsDir = Files.createDirectories(temp.resolve("logs"));
        Path tooOld = Files.writeString(logsDir.resolve("gitviz-2026-11-23.log"), "第 8 天前", StandardCharsets.UTF_8);
        Path seventhDay = Files.writeString(logsDir.resolve("gitviz-2026-11-24.log"), "第 7 天", StandardCharsets.UTF_8);
        Path yesterday = Files.writeString(logsDir.resolve("gitviz-2026-11-29.log"), "昨天", StandardCharsets.UTF_8);
        Path malformedDate = Files.writeString(logsDir.resolve("gitviz-2026-02-30.log"), "非法日期", StandardCharsets.UTF_8);
        Path unrelated = Files.writeString(logsDir.resolve("notes.txt"), "其他文件", StandardCharsets.UTF_8);

        Clock today = Clock.fixed(Instant.parse("2026-11-30T04:00:00Z"), SHANGHAI);
        try (AppLog log = AppLog.open(logsDir, today)) {
            log.info("今天");
        }

        assertFalse(Files.exists(tooOld), "超过 7 天的旧日志应被清理");
        assertTrue(Files.exists(seventhDay), "7 天窗口边界（第 7 天）应保留");
        assertTrue(Files.exists(yesterday));
        assertTrue(Files.exists(logsDir.resolve("gitviz-2026-11-30.log")));
        assertTrue(Files.exists(malformedDate), "日期格式异常的文件不误删");
        assertTrue(Files.exists(unrelated), "非程序日志不误删");
    }

    @Test
    void unwritableLogsDirectoryAndDisabledModeNeverThrow() throws IOException {
        Path fileInsteadOfDir = Files.writeString(temp.resolve("logs"), "not a directory", StandardCharsets.UTF_8);
        Clock clock = Clock.fixed(Instant.parse("2026-11-30T04:00:00Z"), SHANGHAI);

        assertDoesNotThrow(() -> {
            try (AppLog log = AppLog.open(fileInsteadOfDir, clock)) {
                log.info("目录不可写时降级");
                log.error("记录错误", new IOException("模拟"));
            }
        });
        assertDoesNotThrow(() -> {
            try (AppLog disabled = AppLog.disabled()) {
                disabled.warn("只读模式告警");
            }
        });
    }

    private static final class MutableClock extends Clock {

        private final AtomicReference<Instant> instant;
        private final ZoneId zone;

        MutableClock(Instant initial, ZoneId zone) {
            this.instant = new AtomicReference<>(initial);
            this.zone = zone;
        }

        void setInstant(Instant next) {
            instant.set(next);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(instant.get(), zone);
        }

        @Override
        public Instant instant() {
            return instant.get();
        }
    }
}
