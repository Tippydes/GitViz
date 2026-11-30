package edu.pbl.gitviz.persistence;

import edu.pbl.gitviz.model.ActiveTab;
import edu.pbl.gitviz.model.RepositoryRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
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
import java.util.Locale;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RepositoryStoreTest {

    /** 固定时钟：记录里的时间可预测，测试结果与开发者本机的日期无关。 */
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-11-30T02:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @TempDir
    Path temp;

    private PersistenceExecutor executor;

    @AfterEach
    void closeExecutor() {
        if (executor != null) {
            executor.close(Duration.ofSeconds(5));
        }
    }

    @Test
    void roundTripKeepsEveryFieldIncludingNullsAndChinese() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);

        RepositoryRecord record = new RepositoryRecord(UUID.randomUUID().toString(),
                "D:\\pbl\\仓库 A", "仓库 A（中文名）", "a".repeat(40),
                OffsetDateTime.parse("2026-10-08T19:20:11+08:00"),
                OffsetDateTime.parse("2026-11-30T09:00:00+08:00"),
                3, 58, false, false, ActiveTab.STATS, null);
        store.commit(record);
        awaitWrites();

        String json = GitVizJson.readString(data.repositoriesFile());
        assertTrue(json.contains("\"schemaVersion\": 1"), "schemaVersion 固定为 1");
        assertTrue(json.contains("\"defaultPresetId\": null"), "null 字段也要写出，方便查看");
        assertTrue(json.contains("仓库 A（中文名）"), "中文按 UTF-8 原样保存，不转义成 \\uXXXX");
        assertTrue(json.contains("D:\\\\pbl\\\\仓库 A"), "Windows 路径里的反斜杠要正确转义");

        RepositoryStore reloaded = RepositoryStore.load(data, executor(), CLOCK);
        assertEquals(List.of(record), reloaded.records(), "保存后再读取，所有字段都应相等");
    }

    @Test
    void firstOpenCreatesTheRecordAndTheNextRunFindsItByPath() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);
        Path repo = temp.resolve("我的仓库");

        RepositoryRecord first = store.prepareOpen(repo, "b".repeat(40), 12);
        store.commit(first);
        awaitWrites();

        RepositoryStore nextRun = RepositoryStore.load(data, executor(), CLOCK);
        RepositoryRecord found = nextRun.findByPath(repo).orElseThrow();
        assertEquals(first, found);
        assertEquals(1, found.openCount());
        assertEquals(12, found.lastCommitCount());
        assertEquals("我的仓库", found.displayName(), "默认取文件夹名");
        assertEquals(ActiveTab.HISTORY, found.lastActiveTab());
        assertFalse(found.pinned());
        assertFalse(found.archived());
    }

    @Test
    void openingTheSameRepositoryTwiceKeepsOneRecordAndIncrementsOpenCount() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);
        Path repo = temp.resolve("repo");

        store.commit(store.prepareOpen(repo, "c".repeat(40), 5));
        store.commit(store.prepareOpen(repo, "c".repeat(40), 7));
        awaitWrites();

        assertEquals(1, store.records().size());
        assertEquals(2, store.records().get(0).openCount());
        assertEquals(7, store.records().get(0).lastCommitCount());
    }

    @Test
    void refreshingDoesNotChangeOpenCountOrOpenTime() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);
        Path repo = temp.resolve("repo");

        RepositoryRecord opened = store.prepareOpen(repo, "d".repeat(40), 5);
        store.commit(opened);

        RepositoryRecord refreshed = store.prepareRefresh(repo, "d".repeat(40), 9);

        assertEquals(1, refreshed.openCount());
        assertEquals(opened.lastOpenedAt(), refreshed.lastOpenedAt());
        assertEquals(9, refreshed.lastCommitCount());
    }

    @Test
    void pathLookupIgnoresCaseOnWindows() throws IOException {
        Assumptions.assumeTrue(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows"),
                "路径不区分大小写是 Windows 的行为");
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);
        Path repo = Files.createDirectories(temp.resolve("MixedCase"));

        store.commit(store.prepareOpen(repo, null, 1));

        Path upperCase = Path.of(repo.toString().toUpperCase(Locale.ROOT));
        assertTrue(store.findByPath(upperCase).isPresent(), "大小写不同的同一路径应命中同一条记录");
    }

    @Test
    void aReadOnlyStoreNeverWritesTheFile() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.readOnly(data, executor(), CLOCK);

        store.commit(store.prepareOpen(temp.resolve("repo"), null, 3));
        awaitWrites();

        assertFalse(Files.exists(data.repositoriesFile()), "只读模式不能覆盖用户的数据文件");
        assertEquals(1, store.records().size(), "内存中的记录仍然可用");
    }

    private PersistenceExecutor executor() {
        if (executor == null) {
            executor = new PersistenceExecutor();
        }
        return executor;
    }

    private void awaitWrites() {
        try {
            assertTrue(executor().awaitIdle(TIMEOUT), "等待写盘超时");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
