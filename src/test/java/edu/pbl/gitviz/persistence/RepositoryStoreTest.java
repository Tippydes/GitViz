package edu.pbl.gitviz.persistence;

import edu.pbl.gitviz.common.Platform;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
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
        Assumptions.assumeTrue(Platform.isWindows(), "路径不区分大小写是 Windows 的行为");
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);
        Path repo = Files.createDirectories(temp.resolve("MixedCase"));

        store.commit(store.prepareOpen(repo, null, 1));

        Path upperCase = Path.of(repo.toString().toUpperCase(Locale.ROOT));
        assertTrue(store.findByPath(upperCase).isPresent(), "大小写不同的同一路径应命中同一条记录");
    }

    @Test
    void recordsAreIndexedByRepoId() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);

        RepositoryRecord record = store.prepareOpen(temp.resolve("repo"), null, 3);
        store.commit(record);

        assertEquals(record, store.findById(record.repoId()).orElseThrow(),
                "按 repoId 应能直接命中，不必线性扫描");
        assertTrue(store.findById(UUID.randomUUID().toString()).isEmpty());
    }

    @Test
    void committingANewPathDropsTheOldPathIndex() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);
        Path oldPath = temp.resolve("旧位置");
        Path newPath = temp.resolve("新位置");

        RepositoryRecord record = store.prepareOpen(oldPath, null, 1);
        store.commit(record);
        store.commit(new RepositoryRecord(record.repoId(), newPath.toString(), record.displayName(),
                record.rootCommitHash(), record.firstOpenedAt(), record.lastOpenedAt(), record.openCount(),
                record.lastCommitCount(), record.pinned(), record.archived(), record.lastActiveTab(),
                record.defaultPresetId()));

        assertTrue(store.findByPath(oldPath).isEmpty(), "旧路径不应再指向这条记录");
        assertEquals(newPath.toString(), store.findByPath(newPath).orElseThrow().path());
    }

    @Test
    void updatingPinnedWritesImmediatelyAndSurvivesRestart() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);
        RepositoryRecord record = store.prepareOpen(temp.resolve("repo"), null, 1);
        store.commit(record);

        store.update(record.withPinned(true));
        awaitWrites();

        RepositoryStore nextRun = RepositoryStore.load(data, executor(), CLOCK);
        assertTrue(nextRun.findById(record.repoId()).orElseThrow().pinned(), "置顶要立即写进文件");
        assertEquals(1, nextRun.records().size());
    }

    @Test
    void updatingThePathMovesTheIndexAndKeepsOneRecord() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);
        Path oldPath = temp.resolve("旧位置");
        Path newPath = temp.resolve("新位置");
        RepositoryRecord record = store.prepareOpen(oldPath, "e".repeat(40), 4);
        store.commit(record);

        store.update(record.relocatedTo(newPath, record.rootCommitHash(), record.lastCommitCount()));
        awaitWrites();

        assertTrue(store.findByPath(oldPath).isEmpty(), "旧路径不应再指向这条记录");
        assertEquals(record.repoId(), store.findByPath(newPath).orElseThrow().repoId());
        assertEquals(1, store.records().size(), "重新定位只改这一条记录，不会新增");
    }

    @Test
    void updatingACorruptedRecordOnlyChangesTheFieldTheUserAskedFor() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);

        // 文件被手工改坏：路径里混进 NUL，Path.of 在两个平台都抛 InvalidPathException。
        // 这样的记录仍在列表里，用户还能置顶或改名（§3.7：坏记录不能让程序崩掉）
        RepositoryRecord broken = new RepositoryRecord(UUID.randomUUID().toString(), "坏路径\u0000repo", "坏记录",
                null, OffsetDateTime.parse("2026-10-01T09:00:00+08:00"),
                OffsetDateTime.parse("2026-10-01T09:00:00+08:00"), 1, 0, false, false, ActiveTab.HISTORY, null);
        store.commit(broken);

        // 置顶与重命名都走 update：这里不能把 InvalidPathException 甩给调用方，
        // 那会变成 JavaFX 应用线程上的未捕获异常（PR #30 三轮审查 P2）
        store.update(broken.withPinned(true));
        store.update(broken.withPinned(true).withDisplayName("改过的名字"));
        awaitWrites();

        assertEquals(1, store.records().size(), "更新同一条记录，不会新增");
        assertTrue(store.records().get(0).pinned());
        assertEquals("改过的名字", store.records().get(0).displayName());
        assertEquals("坏路径\u0000repo", store.records().get(0).path(), "路径原样保留，等用户重新定位");
    }

    @Test
    void updatingAnUnknownRecordIsRejected() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);
        RepositoryRecord unknown = store.prepareOpen(temp.resolve("repo"), null, 1);

        assertThrows(IllegalArgumentException.class, () -> store.update(unknown));
        assertTrue(store.records().isEmpty());
    }

    @Test
    void updatingOntoAnotherRecordsPathIsRejected() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);
        Path firstPath = temp.resolve("一号");
        Path secondPath = temp.resolve("二号");
        RepositoryRecord first = store.prepareOpen(firstPath, "a".repeat(40), 1);
        RepositoryRecord second = store.prepareOpen(secondPath, "b".repeat(40), 1);
        store.commit(first);
        store.commit(second);

        // §3.4.3 的 path 全局唯一由持久化层自己维护：绕过界面直接 update 也要被挡住，
        // 否则 byPathKey 会被后写入的记录顶掉，原记录再也无法按路径命中
        assertThrows(IllegalArgumentException.class,
                () -> store.update(second.relocatedTo(firstPath, second.rootCommitHash(),
                        second.lastCommitCount())));

        assertEquals(second.repoId(), store.findByPath(secondPath).orElseThrow().repoId(),
                "被拒绝的更新不能改动原记录");
        assertEquals(first.repoId(), store.findByPath(firstPath).orElseThrow().repoId(),
                "也不能顶掉另一条记录的路径索引");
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
