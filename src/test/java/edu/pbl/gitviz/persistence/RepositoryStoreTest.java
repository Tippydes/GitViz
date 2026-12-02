package edu.pbl.gitviz.persistence;

import com.google.gson.JsonObject;
import edu.pbl.gitviz.common.Platform;
import edu.pbl.gitviz.model.ActiveTab;
import edu.pbl.gitviz.model.PersistenceNotice;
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
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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

        Path repoPath = temp.resolve("仓库 A").toAbsolutePath().normalize();
        RepositoryRecord record = new RepositoryRecord(UUID.randomUUID().toString(),
                repoPath.toString(), "仓库 A（中文名）", "a".repeat(40),
                OffsetDateTime.parse("2026-10-08T19:20:11+08:00"),
                OffsetDateTime.parse("2026-11-30T09:00:00+08:00"),
                3, 58, false, false, ActiveTab.STATS, null);
        store.commit(record);
        awaitWrites();

        String json = GitVizJson.readString(data.repositoriesFile());
        assertTrue(json.contains("\"schemaVersion\": 1"), "schemaVersion 固定为 1");
        assertTrue(json.contains("\"defaultPresetId\": null"), "null 字段也要写出，方便查看");
        assertTrue(json.contains("仓库 A（中文名）"), "中文按 UTF-8 原样保存，不转义成 \\uXXXX");
        assertTrue(GitVizJson.toJson(Map.of("path", "D:\\pbl\\仓库 A")).contains("D:\\\\pbl\\\\仓库 A"),
                "Windows 路径里的反斜杠要正确转义");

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

        store.commit(store.prepareOpen(repo, "a".repeat(40), 1));

        Path upperCase = Path.of(repo.toString().toUpperCase(Locale.ROOT));
        assertTrue(store.findByPath(upperCase).isPresent(), "大小写不同的同一路径应命中同一条记录");
    }

    @Test
    void recordsAreIndexedByRepoId() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);

        RepositoryRecord record = store.prepareOpen(temp.resolve("repo"), "a".repeat(40), 3);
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

        RepositoryRecord record = store.prepareOpen(oldPath, "a".repeat(40), 1);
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
        RepositoryRecord record = store.prepareOpen(temp.resolve("repo"), "a".repeat(40), 1);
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
    void aSymbolicLinkAndItsTargetShareOneRecord() throws IOException {
        // §3.4.3：同一个仓库经链接与真实路径各打开一次，也只能有一条记录（#31）
        Path target = Files.createDirectories(temp.resolve("真实仓库"));
        Path link = linkTo(temp.resolve("链接仓库"), target);
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);

        RepositoryRecord record = store.prepareOpen(target, "a".repeat(40), 1);
        store.commit(record);

        assertEquals(RepositoryStore.pathKey(target), RepositoryStore.pathKey(link),
                "两种写法的路径比较键必须相同");
        assertEquals(record.repoId(), store.findByPath(link).orElseThrow().repoId(),
                "按链接路径也要命中同一条记录");
    }

    @Test
    void aRecordWrittenWithALinkPathIsFoundByItsRealPath() throws IOException {
        // 老数据兼容：早期版本可能把链接写法写进了 repositories.json，按真实路径打开时不能新建第二条
        Path target = Files.createDirectories(temp.resolve("真实仓库"));
        Path link = linkTo(temp.resolve("链接仓库"), target);
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);

        RepositoryRecord old = new RepositoryRecord(UUID.randomUUID().toString(), link.toString(), "真实仓库",
                "a".repeat(40), OffsetDateTime.parse("2026-10-01T09:00:00+08:00"),
                OffsetDateTime.parse("2026-10-01T09:00:00+08:00"), 1, 5, false, false, ActiveTab.HISTORY, null);
        store.commit(old);

        assertEquals(old.repoId(), store.findByPath(target).orElseThrow().repoId());
        assertEquals(old.repoId(), store.findByPath(link).orElseThrow().repoId(), "原来那种写法仍然命中");
    }

    @Test
    void relocatingOntoALocationRecordedAsALinkIsRejected() throws IOException {
        // 重新定位时"这个位置已经被另一条记录占用"的检查也要能识破链接写法（#31 验收第 4 条）
        Path target = Files.createDirectories(temp.resolve("真实仓库"));
        Path link = linkTo(temp.resolve("链接仓库"), target);
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);
        RepositoryRecord occupant = new RepositoryRecord(UUID.randomUUID().toString(), link.toString(), "真实仓库",
                "a".repeat(40), OffsetDateTime.parse("2026-10-01T09:00:00+08:00"),
                OffsetDateTime.parse("2026-10-01T09:00:00+08:00"), 1, 5, false, false, ActiveTab.HISTORY, null);
        RepositoryRecord other = store.prepareOpen(temp.resolve("另一个仓库"), "b".repeat(40), 2);
        store.commit(occupant);
        store.commit(other);

        assertThrows(IllegalArgumentException.class,
                () -> store.update(other.relocatedTo(target, "b".repeat(40), 2)));
        assertEquals(2, store.records().size(), "被拒绝的重新定位不能新增记录");
    }

    @Test
    void pathKeyFallsBackWhenThePathNoLongerExists() {
        // 失效记录（断开的网络盘、已删除的文件夹）也要能算出键：回退到绝对化 + normalize，不抛异常
        Path missing = temp.resolve("不存在的仓库");
        String expected = missing.toAbsolutePath().normalize().toString();
        if (Platform.isWindows()) {
            expected = expected.toLowerCase(Locale.ROOT);
        }

        assertEquals(expected, RepositoryStore.pathKey(missing));
    }

    /** 创建指向目录的符号链接；Windows 没有管理员权限或开发者模式时跳过整个测试。 */
    private static Path linkTo(Path link, Path target) {
        try {
            return Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            Assumptions.assumeTrue(false, "当前环境不能创建符号链接，跳过：" + e.getMessage());
            return link;
        }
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
        RepositoryRecord unknown = store.prepareOpen(temp.resolve("repo"), "a".repeat(40), 1);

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

    @Test
    void skipsRecordMissingPrimaryKeyOrWrongTypeAfterCopyingCorruptSnapshotAndRepairsEnumAndPreset()
            throws Exception {
        Path dataRoot = temp.resolve("data-partial");
        Files.createDirectories(dataRoot);
        String validId = UUID.randomUUID().toString();
        String validPath = temp.resolve("正常仓库").toString().replace("\\", "\\\\");
        String secondPath = temp.resolve("枚举修复仓库").toString().replace("\\", "\\\\");
        String secondId = UUID.randomUUID().toString();

        String raw = """
                {
                  "schemaVersion": 1,
                  "repositories": [
                    {
                      "path": "D:\\\\missing-id",
                      "displayName": "缺主键",
                      "rootCommitHash": null,
                      "firstOpenedAt": "2026-10-08T19:20:11+08:00",
                      "lastOpenedAt": "2026-11-01T21:52:18+08:00",
                      "openCount": 1,
                      "lastCommitCount": 0,
                      "pinned": false,
                      "archived": false,
                      "lastActiveTab": "HISTORY",
                      "defaultPresetId": null
                    },
                    {
                      "repoId": "%s",
                      "path": "%s",
                      "displayName": "类型错误",
                      "rootCommitHash": null,
                      "firstOpenedAt": "2026-10-08T19:20:11+08:00",
                      "lastOpenedAt": "2026-11-01T21:52:18+08:00",
                      "openCount": "不是数字",
                      "lastCommitCount": 0,
                      "pinned": false,
                      "archived": false,
                      "lastActiveTab": "HISTORY",
                      "defaultPresetId": null
                    },
                    {
                      "repoId": "%s",
                      "path": "%s",
                      "displayName": "正常仓库",
                      "rootCommitHash": "%s",
                      "firstOpenedAt": "2026-10-08T19:20:11+08:00",
                      "lastOpenedAt": "2026-11-01T21:52:18+08:00",
                      "openCount": 2,
                      "lastCommitCount": 5,
                      "pinned": true,
                      "archived": false,
                      "lastActiveTab": "UNKNOWN_TAB",
                      "defaultPresetId": "invalid-uuid"
                    },
                    {
                      "repoId": "%s",
                      "path": "%s",
                      "displayName": "重复主键应被跳过",
                      "rootCommitHash": null,
                      "firstOpenedAt": "2026-10-08T19:20:11+08:00",
                      "lastOpenedAt": "2026-11-01T21:52:18+08:00",
                      "openCount": 1,
                      "lastCommitCount": 0,
                      "pinned": false,
                      "archived": false,
                      "lastActiveTab": "HISTORY",
                      "defaultPresetId": null
                    },
                    {
                      "repoId": "%s",
                      "path": "%s",
                      "displayName": "时间倒挂应被跳过",
                      "rootCommitHash": null,
                      "firstOpenedAt": "2026-11-05T19:20:11+08:00",
                      "lastOpenedAt": "2026-11-01T21:52:18+08:00",
                      "openCount": 1,
                      "lastCommitCount": 0,
                      "pinned": false,
                      "archived": false,
                      "lastActiveTab": "HISTORY",
                      "defaultPresetId": null
                    }
                  ]
                }
                """.formatted(secondId, secondPath, validId, validPath, "a".repeat(40),
                validId, temp.resolve("另一个路径").toString().replace("\\", "\\\\"),
                UUID.randomUUID().toString(), temp.resolve("倒挂路径").toString().replace("\\", "\\\\"));
        Path file = new DataDirectory(dataRoot).repositoriesFile();
        Files.writeString(file, raw, StandardCharsets.UTF_8);

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            RepositoryStore store = RepositoryStore.load(runtime);

            assertEquals(1, store.records().size(), "应只跳过缺失主键或类型错误的记录，保留有效记录");
            RepositoryRecord kept = store.records().get(0);
            assertEquals(validId, kept.repoId());
            assertEquals(ActiveTab.HISTORY, kept.lastActiveTab(), "未知枚举回退默认 HISTORY");
            assertNull(kept.defaultPresetId(), "无效 defaultPresetId 修复为 null");

            List<Path> corruptCopies = findCorruptCopies(dataRoot);
            assertEquals(1, corruptCopies.size(), "跳过记录前必须先把原文件复制为 .corrupt-<时间戳>");
            assertEquals(raw, Files.readString(corruptCopies.get(0), StandardCharsets.UTF_8));
            assertEquals(PersistenceNotice.Kind.RECOVERED_OR_REPAIRED, runtime.notices().get(0).kind());
        }

        String logText = Files.readString(dataRoot.resolve("logs").resolve("gitviz-2026-11-30.log"),
                StandardCharsets.UTF_8);
        assertTrue(logText.contains("字段已恢复默认"), "列表模式下修复 lastActiveTab / defaultPresetId 也应记录日志");
    }

    @Test
    void upgradesAndDowngradesRepositoryStoreWithConstructedSchemaVersions() throws Exception {
        Path dataRoot = temp.resolve("data-version");
        Files.createDirectories(dataRoot);
        String id = UUID.randomUUID().toString();
        String repoPath = temp.resolve("版本仓库").toString().replace("\\", "\\\\");
        String v1Json = """
                {
                  "schemaVersion": 1,
                  "repositories": [
                    {
                      "repoId": "%s",
                      "path": "%s",
                      "displayName": "版本仓库",
                      "rootCommitHash": null,
                      "firstOpenedAt": "2026-10-08T19:20:11+08:00",
                      "lastOpenedAt": "2026-11-01T21:52:18+08:00",
                      "openCount": 1,
                      "lastCommitCount": 0,
                      "pinned": false,
                      "archived": false,
                      "lastActiveTab": "STATS",
                      "defaultPresetId": null
                    }
                  ]
                }
                """.formatted(id, repoPath);
        Path file = new DataDirectory(dataRoot).repositoriesFile();
        Files.writeString(file, v1Json, StandardCharsets.UTF_8);

        Map<Integer, SchemaMigration> migrations = Map.of(1, doc -> {
            JsonObject copy = doc.deepCopy();
            copy.addProperty("migratedFromV1", true);
            return copy;
        });

        // 升级路径：v1 -> v2，先复制 .v1.bak 再迁移并写回
        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            RepositoryStore upgraded = RepositoryStore.load(runtime, 2, migrations);
            assertTrue(runtime.awaitWrites(TIMEOUT));
            assertEquals(1, upgraded.records().size());
            assertTrue(Files.exists(file.resolveSibling("repositories.json.v1.bak")));
            assertTrue(Files.readString(file, StandardCharsets.UTF_8).contains("\"schemaVersion\": 2"));
        }

        // 降级路径：当前支持 v1，读取 v2 文件时尽力读取，本次运行不写回且发出持久提示
        String v2Disk = Files.readString(file, StandardCharsets.UTF_8);
        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            RepositoryStore downgraded = RepositoryStore.load(runtime, 1, Map.of());
            assertEquals(1, downgraded.records().size());
            downgraded.commit(downgraded.prepareOpen(temp.resolve("新增不写回"), "a".repeat(40), 1));
            assertTrue(runtime.awaitWrites(TIMEOUT));

            assertEquals(2, downgraded.records().size(), "内存中允许继续使用");
            assertEquals(v2Disk, Files.readString(file, StandardCharsets.UTF_8), "高版本文件本次运行不能写回");
            assertEquals(PersistenceNotice.Kind.HIGHER_SCHEMA_VERSION, runtime.notices().get(0).kind());
            assertTrue(runtime.notices().get(0).persistent());
        }
    }

    @Test
    void skipsUnnormalizedPathAndRootCommitMismatchAfterCopyingCorruptSnapshot() throws Exception {
        Path dataRoot = temp.resolve("data-table11");
        Files.createDirectories(dataRoot);
        Path file = new DataDirectory(dataRoot).repositoriesFile();
        String unnormalizedPath = temp.resolve("sub").resolve("..").resolve("未规范化")
                .toAbsolutePath().toString().replace("\\", "\\\\");
        String validEmptyPath = temp.resolve("空仓库").toAbsolutePath().normalize().toString().replace("\\", "\\\\");
        String json = """
                {
                  "schemaVersion": 1,
                  "repositories": [
                    {
                      "repoId": "%s",
                      "path": "%s",
                      "displayName": "路径未规范化应跳过",
                      "rootCommitHash": null,
                      "firstOpenedAt": "2026-10-08T19:20:11+08:00",
                      "lastOpenedAt": "2026-11-01T21:52:18+08:00",
                      "openCount": 1,
                      "lastCommitCount": 0,
                      "pinned": false,
                      "archived": false,
                      "lastActiveTab": "HISTORY",
                      "defaultPresetId": null
                    },
                    {
                      "repoId": "%s",
                      "path": "%s",
                      "displayName": "有提交缺根哈希应跳过",
                      "rootCommitHash": null,
                      "firstOpenedAt": "2026-10-08T19:20:11+08:00",
                      "lastOpenedAt": "2026-11-01T21:52:18+08:00",
                      "openCount": 1,
                      "lastCommitCount": 3,
                      "pinned": false,
                      "archived": false,
                      "lastActiveTab": "HISTORY",
                      "defaultPresetId": null
                    },
                    {
                      "repoId": "%s",
                      "path": "%s",
                      "displayName": "空仓库带哈希应跳过",
                      "rootCommitHash": "%s",
                      "firstOpenedAt": "2026-10-08T19:20:11+08:00",
                      "lastOpenedAt": "2026-11-01T21:52:18+08:00",
                      "openCount": 1,
                      "lastCommitCount": 0,
                      "pinned": false,
                      "archived": false,
                      "lastActiveTab": "HISTORY",
                      "defaultPresetId": null
                    },
                    {
                      "repoId": "%s",
                      "path": "%s",
                      "displayName": "合法空仓库",
                      "rootCommitHash": null,
                      "firstOpenedAt": "2026-10-08T19:20:11+08:00",
                      "lastOpenedAt": "2026-11-01T21:52:18+08:00",
                      "openCount": 1,
                      "lastCommitCount": 0,
                      "pinned": false,
                      "archived": false,
                      "lastActiveTab": "HISTORY",
                      "defaultPresetId": null
                    }
                  ]
                }
                """.formatted(
                UUID.randomUUID(), unnormalizedPath,
                UUID.randomUUID(), temp.resolve("缺根哈希").toAbsolutePath().normalize().toString().replace("\\", "\\\\"),
                UUID.randomUUID(), temp.resolve("空仓多余哈希").toAbsolutePath().normalize().toString().replace("\\", "\\\\"),
                "c".repeat(40),
                UUID.randomUUID(), validEmptyPath);
        Files.writeString(file, json, StandardCharsets.UTF_8);

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            RepositoryStore store = RepositoryStore.load(runtime);

            assertEquals(1, store.records().size(), "仅保留符合表 11 全部约束的合法记录");
            assertEquals("合法空仓库", store.records().get(0).displayName());
            assertEquals(1, findCorruptCopies(dataRoot).size());
        }
    }

    @Test
    void skipsMissingLastActiveTabAndRelativePathAndRecoversEmptyWhenBothMainAndBackupCorrupt() throws Exception {
        Path dataRoot = temp.resolve("data-strict");
        Files.createDirectories(dataRoot);
        Path file = new DataDirectory(dataRoot).repositoriesFile();
        String partialInvalid = """
                {
                  "schemaVersion": 1,
                  "repositories": [
                    {
                      "repoId": "%s",
                      "path": "relative/repo",
                      "displayName": "相对路径应跳过",
                      "rootCommitHash": null,
                      "firstOpenedAt": "2026-10-08T19:20:11+08:00",
                      "lastOpenedAt": "2026-11-01T21:52:18+08:00",
                      "openCount": 1,
                      "lastCommitCount": 0,
                      "pinned": false,
                      "archived": false,
                      "lastActiveTab": "HISTORY",
                      "defaultPresetId": null
                    },
                    {
                      "repoId": "%s",
                      "path": "%s",
                      "displayName": "缺少lastActiveTab应跳过",
                      "rootCommitHash": null,
                      "firstOpenedAt": "2026-10-08T19:20:11+08:00",
                      "lastOpenedAt": "2026-11-01T21:52:18+08:00",
                      "openCount": 1,
                      "lastCommitCount": 0,
                      "pinned": false,
                      "archived": false,
                      "defaultPresetId": null
                    }
                  ]
                }
                """.formatted(UUID.randomUUID(), UUID.randomUUID(),
                temp.resolve("有效绝对路径").toString().replace("\\", "\\\\"));
        Files.writeString(file, partialInvalid, StandardCharsets.UTF_8);

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            RepositoryStore store = RepositoryStore.load(runtime);
            assertTrue(store.records().isEmpty(), "相对路径与缺失必填枚举键的记录均应跳过");
            assertEquals(1, findCorruptCopies(dataRoot).size());
        }

        // 进一步测试：主文件与 .bak 都截断损坏时，仓库存储仍安全回到空列表启动
        Files.writeString(file, "{ 截断主文件", StandardCharsets.UTF_8);
        Files.writeString(AtomicFileWriter.backupFileFor(file), "{ 截断备份", StandardCharsets.UTF_8);

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            RepositoryStore fallback = RepositoryStore.load(runtime);
            assertTrue(fallback.records().isEmpty());
            assertEquals(PersistenceNotice.Kind.RECOVERED_OR_REPAIRED, runtime.notices().get(0).kind());
        }
    }

    private static List<Path> findCorruptCopies(Path dir) throws IOException {
        try (Stream<Path> entries = Files.list(dir)) {
            return entries
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().startsWith("repositories.json.corrupt-"))
                    .toList();
        }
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
