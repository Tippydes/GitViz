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
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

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

        assertEquals(record.repoId(), store.findByPathResolved(link).orElseThrow().repoId(),
                "后台查找（打开仓库、重新定位的检查）当场解析真实路径，按链接写法也要命中");

        store.refreshRealKeyIndex();
        assertEquals(record.repoId(), store.findByPath(target.toRealPath()).orElseThrow().repoId(),
                "后台刷新过别名索引后，界面线程按真实路径查找也能命中（链接写法由记录自身的路径键覆盖）");
    }

    @Test
    void aRecordWrittenWithALinkPathIsFoundWithoutRewritingAndWrittenBackOnTheNextOpen() throws IOException {
        // AC1 / AC5（#31 复审）：老记录存的是链接写法时，
        //   1. 读取要能命中，且不重写文件、不升 schemaVersion；
        //   2. 下次打开成功后自然写成真实路径，openCount 累加到同一条记录，记录数保持 1。
        Path target = Files.createDirectories(temp.resolve("真实仓库"));
        Path link = linkTo(temp.resolve("链接仓库"), target);
        Path real = target.toRealPath();
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);

        RepositoryRecord old = new RepositoryRecord(UUID.randomUUID().toString(), link.toString(), "真实仓库",
                "a".repeat(40), OffsetDateTime.parse("2026-10-01T09:00:00+08:00"),
                OffsetDateTime.parse("2026-10-01T09:00:00+08:00"), 1, 5, false, false, ActiveTab.HISTORY, null);
        store.commit(old);
        awaitWrites();
        String before = Files.readString(data.repositoriesFile(), StandardCharsets.UTF_8);

        assertEquals(old.repoId(), store.findByPathResolved(real).orElseThrow().repoId(),
                "按真实路径打开时命中老记录");
        assertEquals(old.repoId(), store.findByPath(link).orElseThrow().repoId(), "原来那种写法仍然命中");
        store.refreshRealKeyIndex();
        assertEquals(old.repoId(), store.findByPath(real).orElseThrow().repoId(),
                "后台刷新别名索引后，界面线程按真实路径也能命中");
        awaitWrites();
        assertEquals(before, Files.readString(data.repositoriesFile(), StandardCharsets.UTF_8),
                "读取老记录不重写文件，也不升 schemaVersion");

        RepositoryRecord reopened = store.prepareOpen(real, old.rootCommitHash(), old.lastCommitCount());
        assertEquals(old.repoId(), reopened.repoId(), "再次打开仍落到同一条记录");
        assertEquals(old.openCount() + 1, reopened.openCount(), "openCount 累加到同一条");
        store.commit(reopened);
        awaitWrites();

        RepositoryStore reloaded = RepositoryStore.load(data, executor(), CLOCK);
        assertEquals(1, reloaded.records().size(), "同一个仓库始终只有一条记录");
        RepositoryRecord stored = reloaded.records().get(0);
        assertEquals(real.toString(), stored.path(), "成功打开后自然写成真实路径");
        assertEquals(2, stored.openCount());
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
        // 界面线程的占用检查只查内存：启动后的后台刷新把链接写法的记录也登记进别名索引。
        // 新路径用解析过的真实路径——界面拿到的就是 RepositoryLocation.root()（后台已经解析过），
        // 若传 8.3 短名，比对需要磁盘，那就不是这条内存路径能解决的（那条路由后台预查负责）
        store.refreshRealKeyIndex();

        assertThrows(IllegalArgumentException.class,
                () -> store.update(other.relocatedTo(target.toRealPath(), "b".repeat(40), 2)));
        assertEquals(2, store.records().size(), "被拒绝的重新定位不能新增记录");
    }

    @Test
    void pinningARecordWrittenAsALinkKeepsItsRealPathOccupancyGuard() throws IOException {
        // #31 复审 P1：置顶 / 改名不改 path，不能把已经登记的真实路径别名清掉，
        // 否则此后“这个位置已被占用”的检查会漏判链接写法的老记录
        Path target = Files.createDirectories(temp.resolve("真实仓库"));
        Path link = linkTo(temp.resolve("链接仓库"), target);
        Path real = target.toRealPath();
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);
        RepositoryRecord occupant = new RepositoryRecord(UUID.randomUUID().toString(), link.toString(), "真实仓库",
                "a".repeat(40), OffsetDateTime.parse("2026-10-01T09:00:00+08:00"),
                OffsetDateTime.parse("2026-10-01T09:00:00+08:00"), 1, 5, false, false, ActiveTab.HISTORY, null);
        store.commit(occupant);
        store.refreshRealKeyIndex();

        store.update(occupant.withPinned(true));
        assertTrue(store.findByPath(real).orElseThrow().pinned(), "路径没变时别名值要换成新记录");

        // 再刷新一次：解析结果是刷新开始时的快照，但锁内必须改指当前记录，不能把置顶状态盖回去
        store.refreshRealKeyIndex();
        assertTrue(store.findByPath(real).orElseThrow().pinned(), "刷新不能把别名指回旧快照");

        RepositoryRecord other = store.prepareOpen(temp.resolve("另一个仓库"), "b".repeat(40), 2);
        store.commit(other);
        assertThrows(IllegalArgumentException.class,
                () -> store.update(other.relocatedTo(real, "b".repeat(40), 2)),
                "链接记录置顶后，其真实路径仍算被占用");
        assertEquals(2, store.records().size(), "被拒绝的重新定位不能新增记录");
    }

    @Test
    void refreshingTheRealKeyIndexDoesNotResurrectAnOldPathAfterRelocation() throws IOException {
        // #31 复审 P1：路径改过之后旧别名要立即消失，后台刷新也不能从旧快照把它写回来
        Path oldDir = Files.createDirectories(temp.resolve("旧位置"));
        Path newDir = Files.createDirectories(temp.resolve("新位置"));
        Path oldReal = oldDir.toRealPath();
        Path newReal = newDir.toRealPath();
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);
        RepositoryRecord record = store.prepareOpen(oldDir, "c".repeat(40), 1);
        store.commit(record);
        store.refreshRealKeyIndex();
        assertTrue(store.findByPath(oldReal).isPresent(), "刷新后旧路径应命中");

        store.update(record.relocatedTo(newReal, "c".repeat(40), 1));
        assertTrue(store.findByPath(oldReal).isEmpty(), "路径变了，旧别名要立即丢弃");

        store.refreshRealKeyIndex();
        assertTrue(store.findByPath(oldReal).isEmpty(), "后台刷新不能把旧路径别名写回来");
        assertEquals(record.repoId(), store.findByPath(newReal).orElseThrow().repoId());
        assertEquals(1, store.records().size());
    }

    @Test
    void aCompletedAliasIndexFindsLegacyLinkRecordsWithoutScanningTheTable() throws IOException {
        // #31 三轮复审：后台刷新跑完后别名表已覆盖全部可解析记录，findByPathResolved 不再逐条扫描。
        // 这里断言“跳过扫描之后仍然命中”——AC3/AC5 的老数据命中能力不能因此丢掉
        Path target = Files.createDirectories(temp.resolve("真实仓库"));
        Path link = linkTo(temp.resolve("链接仓库"), target);
        Path real = target.toRealPath();
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);
        RepositoryRecord legacy = new RepositoryRecord(UUID.randomUUID().toString(), link.toString(), "真实仓库",
                "a".repeat(40), OffsetDateTime.parse("2026-10-01T09:00:00+08:00"),
                OffsetDateTime.parse("2026-10-01T09:00:00+08:00"), 1, 5, false, false, ActiveTab.HISTORY, null);
        store.commit(legacy);
        store.refreshRealKeyIndex();

        assertEquals(legacy.repoId(), store.findByPathResolved(real).orElseThrow().repoId(),
                "别名表已完整，按真实路径仍要命中链接写法的老记录");
        assertEquals(legacy.repoId(), store.findByPathResolved(link).orElseThrow().repoId(),
                "按记录里的链接写法同样命中");
    }

    @Test
    void aNewRecordInvalidatesTheAliasIndexSoTheScanFallbackStillCatchesLegacyData() throws IOException {
        // 写入新记录会打破“索引已完整”：那一刻起 findByPathResolved 必须退回逐条扫描，
        // 否则链接写法的老记录要等到下次后台刷新才找得到（#31 三轮复审）
        Path target = Files.createDirectories(temp.resolve("真实仓库"));
        Path link = linkTo(temp.resolve("链接仓库"), target);
        Path real = target.toRealPath();
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);
        RepositoryRecord legacy = new RepositoryRecord(UUID.randomUUID().toString(), link.toString(), "真实仓库",
                "a".repeat(40), OffsetDateTime.parse("2026-10-01T09:00:00+08:00"),
                OffsetDateTime.parse("2026-10-01T09:00:00+08:00"), 1, 5, false, false, ActiveTab.HISTORY, null);
        store.commit(legacy);
        store.refreshRealKeyIndex();

        RepositoryRecord fresh = store.prepareOpen(temp.resolve("另一个仓库"), "b".repeat(40), 2);
        store.commit(fresh);

        assertEquals(legacy.repoId(), store.findByPathResolved(real).orElseThrow().repoId(),
                "索引失效后要退回扫描，老记录照样命中");
        assertEquals(fresh.repoId(), store.findByPathResolved(temp.resolve("另一个仓库")).orElseThrow().repoId(),
                "新记录自己的路径由内存键覆盖，不需要扫描");
    }

    @Test
    void resolvingAPathWalksUpToTheDeepestExistingAncestor() throws IOException {
        // AC3 的核心机制（#31 复审）：整条路径 toRealPath() 失败不能直接判定“查不到”，
        // 要取最深存在的祖先再拼回剩下的相对段，否则 P9 拿不到“重新定位…”。
        // 这条不依赖符号链接，任何平台都会真的跑；链接 / 8.3 短名的端到端写法见下一个用例
        Path parent = Files.createDirectories(temp.resolve("父目录"));
        Path leaf = Files.createDirectory(parent.resolve("仓库"));
        Path realParent = parent.toRealPath();

        assertEquals(leaf.toRealPath(), RepositoryStore.resolveRealPath(leaf).orElseThrow(),
                "路径存在时就是 toRealPath 的结果");
        Files.delete(leaf);
        assertEquals(realParent.resolve("仓库"), RepositoryStore.resolveRealPath(leaf).orElseThrow(),
                "叶目录已删除：用存在的父目录解析后拼回目录名");
        assertEquals(realParent.resolve("仓库").resolve("子目录"),
                RepositoryStore.resolveRealPath(leaf.resolve("子目录")).orElseThrow(),
                "多级缺失同样逐段拼回");
    }

    @Test
    void aRecordWhoseLeafIsGoneIsStillFoundThroughItsExistingParent() throws IOException {
        // AC3（#31 复审）：失效记录的叶目录被删掉，只有父目录还是链接 / 8.3 短名时，
        // 按真实路径逐段解析仍要命中，否则 P9 不会给出“重新定位…”
        Path realParent = Files.createDirectories(temp.resolve("真实父目录"));
        Path linkParent = linkTo(temp.resolve("链接父目录"), realParent);
        Path realLeaf = Files.createDirectory(realParent.resolve("仓库"));
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);

        // 记录里存的是链接写法（老数据），随后叶目录被删掉
        RepositoryRecord old = new RepositoryRecord(UUID.randomUUID().toString(),
                linkParent.resolve("仓库").toString(), "仓库", "a".repeat(40),
                OffsetDateTime.parse("2026-10-01T09:00:00+08:00"),
                OffsetDateTime.parse("2026-10-01T09:00:00+08:00"), 1, 5, false, false, ActiveTab.HISTORY, null);
        store.commit(old);
        assertEquals(realLeaf.toRealPath().getParent(), realParent.toRealPath(), "前提：链接指向真实父目录");
        Files.delete(realLeaf);

        assertEquals(old.repoId(), store.findByPathResolved(realParent.resolve("仓库")).orElseThrow().repoId(),
                "按真实路径也（父目录还在）命中失效记录");
        assertEquals(old.repoId(), store.findByPathResolved(linkParent.resolve("仓库")).orElseThrow().repoId(),
                "按链接写法也命中失效记录");
    }

    /**
     * 创建一个指向目录的链接：先试符号链接，没有权限时在 Windows 上退回目录联接（junction）。
     * 目录联接不需要管理员权限或开发者模式，正是 #31 复审建议的手工验证方式，这里直接自动化。
     *
     * <p>Windows 上两种都建不出来时<b>让用例失败</b>，不再静默跳过：那几条链接用例是 AC1/AC3/AC4/AC5
     * 的唯一自动化覆盖，跳过会让“0 skipped”的结论名不副实（#31 三轮复审）。其他平台（受限容器里
     * 确实没有创建链接的权限）才跳过。
     */
    private static Path linkTo(Path link, Path target) {
        try {
            return Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException symbolLinkFailed) {
            if (Platform.isWindows() && createJunction(link, target)) {
                return link;
            }
            if (Platform.isWindows()) {
                fail("Windows 上符号链接与 junction 都建不出来，链接用例无法执行（不应静默跳过）："
                        + symbolLinkFailed);
            }
            Assumptions.assumeTrue(false, "当前环境不能创建链接，跳过：" + symbolLinkFailed.getMessage());
            return link;
        }
    }

    /** Windows 的 {@code mklink /J}：普通用户也能建的目录联接。 */
    private static boolean createJunction(Path link, Path target) {
        try {
            Process process = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
                    .redirectErrorStream(true)
                    .start();
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return false;
            }
            return process.exitValue() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Test
    void aRecordWithAnUnparseablePathIsRejectedAtConstructionLikeTheLoader() {
        // 双端一致（§3.4.1、#31 复审）：写不出加载端读不回来的记录。
        // 手工改坏的 path（混进 NUL）由加载端 decodeRecord 报“无效”并跳过，不会进到内存，
        // 所以这里也不需要“留住坏记录让用户置顶”的分支
        assertNotNull(RepositoryRecord.pathProblem("坏路径\u0000repo"));
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> new RepositoryRecord(UUID.randomUUID().toString(), "坏路径\u0000repo", "坏记录",
                        null, OffsetDateTime.parse("2026-10-01T09:00:00+08:00"),
                        OffsetDateTime.parse("2026-10-01T09:00:00+08:00"), 1, 0, false, false,
                        ActiveTab.HISTORY, null));
        assertTrue(error.getMessage().contains("无法解析"));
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

    @Test
    void removeDeletesTheRecordItsIndexesAndTheFileEntry() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        RepositoryStore store = RepositoryStore.load(data, executor(), CLOCK);
        Path keptPath = temp.resolve("保留").toAbsolutePath().normalize();
        Path removedPath = temp.resolve("移除").toAbsolutePath().normalize();
        RepositoryRecord kept = recordAt(keptPath, "保留");
        RepositoryRecord removed = recordAt(removedPath, "移除");
        store.commit(kept);
        store.commit(removed);
        awaitWrites();

        assertTrue(store.remove(removed.repoId()));
        awaitWrites();

        // 内存索引与列表同时消失：按 id 与按路径都查不到，也无法再用它打开
        assertEquals(List.of(kept), store.records());
        assertTrue(store.findById(removed.repoId()).isEmpty());
        assertTrue(store.findByPath(removedPath).isEmpty());

        String json = GitVizJson.readString(data.repositoriesFile());
        assertFalse(json.contains("移除"), "文件里不应再出现被删掉的记录");
        assertTrue(json.contains("保留"));

        // 重新加载后仍是同一条，说明写盘是原子的、没有被半删状态污染
        RepositoryStore reloaded = RepositoryStore.load(data, executor(), CLOCK);
        assertEquals(List.of(kept), reloaded.records());
        assertFalse(store.remove(removed.repoId()), "已经不存在的记录再删一次返回 false");
    }

    private RepositoryRecord recordAt(Path path, String name) {
        return new RepositoryRecord(UUID.randomUUID().toString(), path.toString(), name, "a".repeat(40),
                OffsetDateTime.now(CLOCK), OffsetDateTime.now(CLOCK), 1, 1, false, false, ActiveTab.HISTORY, null);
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
