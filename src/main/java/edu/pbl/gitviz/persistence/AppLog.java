package edu.pbl.gitviz.persistence;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 运行日志（§3.2 表 7）：写入 {@code logs/gitviz-yyyy-MM-dd.log}，每天一个文件，保留 7 天。
 *
 * <p>纯文本 UTF-8（无 BOM）；日志目录不可用或只读模式下不抛出异常、不阻塞主流程。
 */
public final class AppLog implements AutoCloseable {

    /** 保留最近 7 个自然日的日志文件（含今天）。 */
    static final int RETENTION_DAYS = 7;

    private static final String FILE_PREFIX = "gitviz-";
    private static final String FILE_SUFFIX = ".log";
    private static final Pattern LOG_FILE_PATTERN = Pattern.compile("^gitviz-(\\d{4}-\\d{2}-\\d{2})\\.log$");

    private final Path logsDirectory;
    private final Clock clock;
    private final Object lock = new Object();

    private boolean writable;
    private LocalDate currentDate;
    private BufferedWriter writer;

    private AppLog(Path logsDirectory, Clock clock, boolean writable) {
        this.logsDirectory = logsDirectory;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.writable = writable;
    }

    /** 打开日志目录并清理超过 7 天的旧日志；目录无法创建时不抛异常，降级为只读不落盘。 */
    public static AppLog open(Path logsDirectory, Clock clock) {
        Objects.requireNonNull(logsDirectory, "logsDirectory");
        Objects.requireNonNull(clock, "clock");
        boolean writable = prepareDirectory(logsDirectory);
        if (writable) {
            pruneExpiredLogs(logsDirectory, LocalDate.now(clock));
        }
        return new AppLog(logsDirectory, clock, writable);
    }

    /** 禁用文件落盘的日志器（只读模式使用）。 */
    public static AppLog disabled() {
        return new AppLog(null, Clock.systemDefaultZone(), false);
    }

    public void info(String message) {
        write("INFO", message, null);
    }

    public void warn(String message) {
        write("WARN", message, null);
    }

    public void warn(String message, Throwable error) {
        write("WARN", message, error);
    }

    public void error(String message, Throwable error) {
        write("ERROR", message, error);
    }

    @Override
    public void close() {
        synchronized (lock) {
            closeWriterQuietly();
            writable = false;
        }
    }

    private void write(String level, String message, Throwable error) {
        OffsetDateTime now = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        synchronized (lock) {
            if (!writable) {
                return;
            }
            String line = formatEntry(now, level, message, error);
            try {
                ensureWriterFor(now.toLocalDate());
                writer.write(line);
                writer.flush();
            } catch (IOException e) {
                writable = false;
                closeWriterQuietly();
                System.err.println("写入运行日志失败，已停用文件日志：" + e.getMessage());
            }
        }
    }

    private void ensureWriterFor(LocalDate date) throws IOException {
        if (writer != null && date.equals(currentDate)) {
            return;
        }
        closeWriterQuietly();
        pruneExpiredLogs(logsDirectory, date);
        Path file = logsDirectory.resolve(FILE_PREFIX + date + FILE_SUFFIX);
        writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        currentDate = date;
    }

    private static void pruneExpiredLogs(Path logsDirectory, LocalDate today) {
        LocalDate cutoff = today.minusDays(RETENTION_DAYS - 1L);
        try (Stream<Path> entries = Files.list(logsDirectory)) {
            entries.filter(Files::isRegularFile).forEach(file -> {
                LocalDate fileDate = parseLogDate(file.getFileName().toString());
                if (fileDate != null && fileDate.isBefore(cutoff)) {
                    try {
                        Files.deleteIfExists(file);
                    } catch (IOException ignored) {
                        // 个别日志被占用时跳过，不阻塞启动
                    }
                }
            });
        } catch (IOException ignored) {
            // 列举失败不影响主流程
        }
    }

    private static LocalDate parseLogDate(String fileName) {
        Matcher matcher = LOG_FILE_PATTERN.matcher(fileName);
        if (!matcher.matches()) {
            return null;
        }
        try {
            return LocalDate.parse(matcher.group(1));
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private void closeWriterQuietly() {
        if (writer != null) {
            try {
                writer.close();
            } catch (IOException ignored) {
                // 关闭日志失败不影响退出
            } finally {
                writer = null;
                currentDate = null;
            }
        }
    }

    private static boolean prepareDirectory(Path logsDirectory) {
        try {
            Files.createDirectories(logsDirectory);
            return Files.isDirectory(logsDirectory);
        } catch (IOException e) {
            return false;
        }
    }

    private static String formatEntry(OffsetDateTime timestamp, String level, String message, Throwable error) {
        StringBuilder sb = new StringBuilder();
        sb.append(timestamp).append(" [").append(level).append("] ")
                .append(message == null ? "" : message).append(System.lineSeparator());
        if (error != null) {
            StringWriter sw = new StringWriter();
            error.printStackTrace(new PrintWriter(sw));
            sb.append(sw);
        }
        return sb.toString();
    }
}
