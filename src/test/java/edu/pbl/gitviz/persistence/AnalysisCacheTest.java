package edu.pbl.gitviz.persistence;

import edu.pbl.gitviz.model.AuthorTime;
import edu.pbl.gitviz.model.ChangeType;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.FileChange;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 分析缓存（§3.4.6～§3.4.8）：文件格式、判定顺序、读取校验与写入顺序。
 *
 * <p>全部在 {@code @TempDir} 里进行，不触碰真实的 {@code ~/.gitviz}。
 */
class AnalysisCacheTest {

    private static final String HEAD = "3f2a9c1e8b04d6a73c5f19e2b8d40a6c7e1f3b95";
    private static final Clock CLOCK = Clock.fixed(OffsetDateTime.parse("2026-11-01T21:52:17+08:00").toInstant(),
            ZoneId.of("+08:00"));

    @TempDir
    Path temp;

    private DataDirectory data;
    private PersistenceExecutor executor;
    private AnalysisCache cache;
    private String repoId;

    @BeforeEach
    void createCache() throws IOException {
        data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        executor = new PersistenceExecutor();
        cache = new AnalysisCache(data, CLOCK, executor);
        repoId = UUID.randomUUID().toString();
    }

    @AfterEach
    void closeExecutor() {
        executor.close(Duration.ofSeconds(5));
    }

    @Test
    void writesTheThreeFilesAndReadsTheSameCommitsBack() {
        List<CommitRecord> commits = List.of(
                commit("f".repeat(40), "完成提交详情页差异高亮",
                        change("src/main/java/A.java", ChangeType.M, 8, 3)),
                commit("e".repeat(40), "修复空仓库打开时报错的问题",
                        change("文档/说明.md", ChangeType.A, 4, 0)));

        assertEquals(AnalysisCache.WriteOutcome.WRITTEN, cache.write(request(commits), () -> false));

        Path dir = data.cacheDirectory(repoId);
        assertTrue(Files.isRegularFile(dir.resolve(AnalysisCache.META_FILE)));
        assertTrue(Files.isRegularFile(dir.resolve(AnalysisCache.COMMITS_FILE)));
        assertTrue(Files.isRegularFile(dir.resolve(AnalysisCache.CHANGES_FILE)));

        AnalysisCache.Lookup lookup = cache.inspect(repoId, HEAD);
        assertEquals(AnalysisCache.Lookup.Kind.HIT, lookup.kind());
        assertEquals(2, lookup.meta().commitCount());
        assertEquals(2, lookup.meta().fileChangeCount());
        assertEquals(CacheMeta.BuildMode.FULL, lookup.meta().buildMode(), "本 ticket 只做全量构建");
        assertEquals("2.45.1", lookup.meta().gitVersion());

        assertEquals(commits, assertDoesNotThrowRead());
    }

    @Test
    void csvFilesStartWithBomAndUseCrlfSoExcelShowsChineseCorrectly() throws IOException {
        cache.write(request(List.of(commit("a".repeat(40), "初始化",
                change("a.txt", ChangeType.A, 1, 0)))), () -> false);

        for (String name : List.of(AnalysisCache.COMMITS_FILE, AnalysisCache.CHANGES_FILE)) {
            byte[] bytes = Files.readAllBytes(data.cacheDirectory(repoId).resolve(name));
            // UTF-8 BOM：Excel 靠它认出编码，否则中文是乱码（§3.4.1）
            assertEquals((byte) 0xEF, bytes[0], name + " 缺少 BOM");
            assertEquals((byte) 0xBB, bytes[1], name + " 缺少 BOM");
            assertEquals((byte) 0xBF, bytes[2], name + " 缺少 BOM");
            String text = new String(bytes, StandardCharsets.UTF_8);
            assertTrue(text.contains("\r\n"), name + " 要用 CRLF 换行");
            assertEquals("", text.substring(0, 1).equals("\uFEFF") ? "" : "缺 BOM");
        }
    }

    @Test
    void subjectsWithCommasQuotesAndEmojiSurviveTheRoundTrip() {
        // RFC 4180 的转义：逗号、双引号、Emoji 与中文都要原样回来（§3.8 CSV 转义）
        List<CommitRecord> commits = List.of(commit("b".repeat(40), "修复 \"登录页\", 调整样式 🎉 并补充文档",
                change("src/中文,目录/文件\"名\".java", ChangeType.R, 12, 5)));

        cache.write(request(commits), () -> false);

        CommitRecord read = readOne();
        assertEquals("修复 \"登录页\", 调整样式 🎉 并补充文档", read.subject());
        assertEquals("src/中文,目录/文件\"名\".java", read.fileChanges().get(0).path());
        assertEquals("旧/路径,文件.java", read.fileChanges().get(0).oldPath());
        assertEquals(ChangeType.R, read.fileChanges().get(0).changeType());
    }

    @Test
    void aCsvWithoutBomIsStillReadable() throws IOException {
        List<CommitRecord> commits = List.of(commit("c".repeat(40), "没有 BOM 的文件",
                change("a.txt", ChangeType.M, 1, 1)));
        cache.write(request(commits), () -> false);

        Path file = data.cacheDirectory(repoId).resolve(AnalysisCache.COMMITS_FILE);
        String text = Files.readString(file, StandardCharsets.UTF_8);
        Files.writeString(file, text.substring(1), StandardCharsets.UTF_8);

        assertEquals("没有 BOM 的文件", readOne().subject());
    }

    @Test
    void commitsWithoutAuthorTimeKeepBothColumnsEmpty() {
        // 1970 年以前：git 给不出时间，两列同时为空（§3.4.7）
        CommitRecord unknown = new CommitRecord("d".repeat(40), List.of(), "张同学", "zhang@example.com",
                Optional.empty(), "1960 年的提交", List.of());

        cache.write(request(List.of(unknown)), () -> false);

        CommitRecord read = readOne();
        assertTrue(read.authorTime().isEmpty());
        assertEquals("1960 年的提交", read.subject());
    }

    @Test
    void tooLongSubjectsAndAuthorNamesAreTruncated() {
        CommitRecord longCommit = new CommitRecord("a".repeat(40), List.of(), "名".repeat(300), "z@example.com",
                Optional.of(new AuthorTime(1_793_540_412L, 480)), "说".repeat(1200), List.of());

        cache.write(request(List.of(longCommit)), () -> false);

        CommitRecord read = readOne();
        assertEquals(255, read.authorName().length(), "author_name 最长 255（§3.4.7）");
        assertEquals(1000, read.subject().length(), "subject 最长 1000（§3.4.7）");
    }

    @Test
    void truncatingNeverSplitsAnEmojiInHalf() {
        // Emoji 占两个 char：按 1000 截断时不能把代理对切成半个字符，否则文件里就成了坏字节
        String subject = "a".repeat(999) + "🎉" + "b".repeat(10);

        String truncated = AnalysisCache.truncate(subject, 1000);

        assertEquals(999, truncated.length());
        assertEquals(subject.substring(0, 999), truncated);
    }

    @Test
    void aDeletedCommitRowMakesTheCacheUnusable() throws IOException {
        cache.write(request(twoCommits()), () -> false);
        removeLastDataRow(data.cacheDirectory(repoId).resolve(AnalysisCache.COMMITS_FILE));

        assertThrows(CacheCorruptedException.class, () -> cache.read(repoId));
    }

    @Test
    void aNonBooleanBinaryFlagIsRejected() throws IOException {
        cache.write(request(twoCommits()), () -> false);
        Path changes = data.cacheDirectory(repoId).resolve(AnalysisCache.CHANGES_FILE);
        // Boolean.parseBoolean("yes") 会悄悄给出 false，界面就把文本文件标成"二进制"或反过来
        replaceInFile(changes, ",false", ",yes");

        CacheCorruptedException error = assertThrows(CacheCorruptedException.class, () -> cache.read(repoId));
        assertTrue(error.getMessage().contains("binary"), error.getMessage());
    }

    @Test
    void aChangeTypeThatIsNotASingleEnumLetterIsRejected() throws IOException {
        cache.write(request(twoCommits()), () -> false);
        Path changes = data.cacheDirectory(repoId).resolve(AnalysisCache.CHANGES_FILE);
        // 缓存里写的是枚举名；git 的原始状态字段 R100 不该出现在这里（相似度分数不保存，§3.4.8）
        replaceInFile(changes, ",M,", ",R100,");

        CacheCorruptedException error = assertThrows(CacheCorruptedException.class, () -> cache.read(repoId));
        assertTrue(error.getMessage().contains("change_type"), error.getMessage());
    }

    @Test
    void aTamperedSummaryColumnIsRejected() throws IOException {
        cache.write(request(twoCommits()), () -> false);
        Path commits = data.cacheDirectory(repoId).resolve(AnalysisCache.COMMITS_FILE);
        // 文件列表里只有 1 个文件，汇总列却说改了 9 个：界面上的"改了 N 个文件"会与列表矛盾
        replaceInFile(commits, "第二条,1,2,1", "第二条,9,2,1");

        CacheCorruptedException error = assertThrows(CacheCorruptedException.class, () -> cache.read(repoId));
        assertTrue(error.getMessage().contains("files_changed"), error.getMessage());
    }

    @Test
    void aDuplicatePathInTheSameCommitIsRejected() throws IOException {
        cache.write(request(twoCommits()), () -> false);
        Path changes = data.cacheDirectory(repoId).resolve(AnalysisCache.CHANGES_FILE);
        String row = "f".repeat(40) + ",b.txt,,M,2,1,false\r\n";
        Files.writeString(changes, Files.readString(changes, StandardCharsets.UTF_8) + row,
                StandardCharsets.UTF_8);

        // (commit_hash, path) 联合唯一（§3.4.8 表 16）：重复行说明文件被改坏了
        CacheCorruptedException error = assertThrows(CacheCorruptedException.class, () -> cache.read(repoId));
        assertTrue(error.getMessage().contains("重复的文件变更"), error.getMessage());
    }

    @Test
    void anOrphanFileChangeMakesTheCacheUnusable() throws IOException {
        cache.write(request(twoCommits()), () -> false);
        Path dir = data.cacheDirectory(repoId);
        // 加一条指向不存在提交的变更行（§3.3.3 第 5 步）
        Files.writeString(dir.resolve(AnalysisCache.CHANGES_FILE),
                Files.readString(dir.resolve(AnalysisCache.CHANGES_FILE), StandardCharsets.UTF_8)
                        + "9".repeat(40) + ",孤儿.txt,,A,1,0,false\r\n", StandardCharsets.UTF_8);
        // 行数要与 meta 一致（3 行），否则先被上面的行数校验挡下，测不到孤儿行这一条
        writeMeta(new CacheMeta(1, repoId, "refs/heads/main", HEAD, 2, 3, "2.45.1",
                OffsetDateTime.now(CLOCK), CacheMeta.BuildMode.FULL));

        CacheCorruptedException error = assertThrows(CacheCorruptedException.class, () -> cache.read(repoId));
        assertTrue(error.getMessage().contains("找不到所属提交"), error.getMessage());
    }

    @Test
    void aMissingMetaFileMeansNoCacheAtAll() throws IOException {
        cache.write(request(twoCommits()), () -> false);
        Files.delete(data.cacheDirectory(repoId).resolve(AnalysisCache.META_FILE));

        // meta.json 是"缓存完整"的标记：没有它，剩下的 CSV 一律不认（§2.3.2②）
        assertEquals(AnalysisCache.Lookup.Kind.MISSING, cache.inspect(repoId, HEAD).kind());
        assertThrows(CacheCorruptedException.class, () -> cache.read(repoId));
    }

    @Test
    void aDifferentSchemaVersionIsRejected() throws IOException {
        cache.write(request(twoCommits()), () -> false);
        writeMeta(new CacheMeta(2, repoId, "refs/heads/main", HEAD, 2, 1, "2.45.1",
                OffsetDateTime.now(CLOCK), CacheMeta.BuildMode.FULL));

        assertEquals(AnalysisCache.Lookup.Kind.VERSION_MISMATCH, cache.inspect(repoId, HEAD).kind());
    }

    @Test
    void aCopiedCacheDirectoryIsRejectedBecauseTheRepoIdDoesNotMatch() throws IOException {
        cache.write(request(twoCommits()), () -> false);
        writeMeta(new CacheMeta(1, UUID.randomUUID().toString(), "refs/heads/main", HEAD, 2, 1, "2.45.1",
                OffsetDateTime.now(CLOCK), CacheMeta.BuildMode.FULL));

        assertEquals(AnalysisCache.Lookup.Kind.REPO_ID_MISMATCH, cache.inspect(repoId, HEAD).kind());
    }

    @Test
    void aBrokenMetaFileIsReportedAsUnreadable() throws IOException {
        cache.write(request(twoCommits()), () -> false);
        Files.writeString(data.cacheDirectory(repoId).resolve(AnalysisCache.META_FILE), "{ 这不是 JSON",
                StandardCharsets.UTF_8);

        assertEquals(AnalysisCache.Lookup.Kind.UNREADABLE, cache.inspect(repoId, HEAD).kind());
        // 坏 JSON 由 JsonParser 抛 JsonParseException，它不是 IllegalState/IllegalArgument 的子类：
        // 漏捕就会从 read() 漏成未受检异常，而不是按"缓存损坏"丢弃重建（§3.7 表 18）
        assertThrows(CacheCorruptedException.class, () -> cache.read(repoId));
    }

    @Test
    void aNewHeadCountsAsAMissUntilIncrementalBuildsExist() {
        cache.write(request(twoCommits()), () -> false);

        AnalysisCache.Lookup lookup = cache.inspect(repoId, "1".repeat(40));

        assertEquals(AnalysisCache.Lookup.Kind.HEAD_CHANGED, lookup.kind(),
                "HEAD 变化时应返回 HEAD_CHANGED，由服务层继续判定增量或全量");
        assertFalse(lookup.isHit());
    }

    @Test
    void cancellingDuringTheWriteLeavesNoMetaAndNoTempFiles() {
        AtomicBoolean cancelled = new AtomicBoolean();
        // 每写一行问一次：读到第二行时"用户点了取消"
        List<CommitRecord> commits = IntStream.range(0, 50)
                .mapToObj(i -> commit(String.format("%040x", i + 1), "提交 " + i,
                        change("f" + i + ".txt", ChangeType.A, 1, 0)))
                .toList();

        AnalysisCache.WriteOutcome outcome = cache.write(request(commits), () -> {
            cancelled.set(true);
            return true;
        });

        assertEquals(AnalysisCache.WriteOutcome.CANCELLED, outcome);
        Path dir = data.cacheDirectory(repoId);
        assertFalse(Files.exists(dir.resolve(AnalysisCache.META_FILE)), "取消时不能留下 meta.json");
        try (var files = Files.list(dir)) {
            assertEquals(List.of(), files.map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(DataDirectory.TEMP_SUFFIX)).toList(), "残留的 .tmp 要删掉");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void cancellingAfterBothCsvFilesWereWrittenStillLeavesNoMeta() {
        // 一次提交、一条变更：前两次轮询发生在写 CSV 的过程中，第三次是"两个 CSV 都写完"的收尾检查。
        // 恰好在收尾时点取消，也不能把 meta.json 落下去（AC：取消时不写 meta.json）
        AtomicInteger polls = new AtomicInteger();

        AnalysisCache.WriteOutcome outcome = cache.write(
                request(List.of(commit("a".repeat(40), "只剩一步", change("a.txt", ChangeType.A, 1, 0)))),
                () -> polls.incrementAndGet() > 2);

        assertEquals(AnalysisCache.WriteOutcome.CANCELLED, outcome);
        Path dir = data.cacheDirectory(repoId);
        assertFalse(Files.exists(dir.resolve(AnalysisCache.META_FILE)), "取消时不能留下 meta.json");
        try (var files = Files.list(dir)) {
            assertEquals(List.of(), files.map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(DataDirectory.TEMP_SUFFIX)).toList(), "残留的 .tmp 要删掉");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void deletingAfterTheWriteThreadStoppedReportsFailureInsteadOfThrowing() {
        cache.write(request(twoCommits()), () -> false);
        executor.close(Duration.ofSeconds(1));

        // 写线程已经停了：删除排不进队列，只能返回 false，不能抛异常也不能真的去删
        assertFalse(cache.delete(repoId));
        assertTrue(Files.exists(data.cacheDirectory(repoId)), "没删成就要留着，下次打开按 MISSING 重建");
    }

    @Test
    void rewritingReplacesTheOldCacheInsteadOfAppending() {
        cache.write(request(twoCommits()), () -> false);
        List<CommitRecord> fewer = List.of(commit("e".repeat(40), "只剩一条", change("a.txt", ChangeType.M, 1, 0)));

        cache.write(request(fewer), () -> false);

        assertEquals(1, cache.inspect(repoId, HEAD).meta().commitCount());
        assertEquals(1, readAll().size(), "旧文件必须被整体替换，不能累加");
    }

    @Test
    void orphanCacheDirectoriesAreDeletedAtStartupButLiveOnesAreKept() throws IOException {
        cache.write(request(twoCommits()), () -> false);
        String orphan = UUID.randomUUID().toString();
        Files.createDirectories(data.cacheDirectory(orphan));
        Files.writeString(data.cacheDirectory(orphan).resolve(AnalysisCache.META_FILE), "{}", StandardCharsets.UTF_8);

        int deleted = cache.deleteOrphanedCaches(Set.of(repoId));

        assertEquals(1, deleted);
        assertTrue(Files.isDirectory(data.cacheDirectory(repoId)), "有记录的仓库缓存要留着");
        assertFalse(Files.exists(data.cacheDirectory(orphan)));
    }

    @Test
    void deletingOneCacheLeavesTheOthersAlone() {
        cache.write(request(twoCommits()), () -> false);

        assertTrue(cache.delete(repoId));

        assertFalse(Files.exists(data.cacheDirectory(repoId)));
        assertEquals(AnalysisCache.Lookup.Kind.MISSING, cache.inspect(repoId, HEAD).kind());
    }

    @Test
    void clearingAllCachesDeletesEveryRepositoryAndReportsTheFreedSpace() {
        cache.write(request(twoCommits()), () -> false);
        String otherRepoId = UUID.randomUUID().toString();
        cache.write(new AnalysisCache.BuildRequest(otherRepoId, "refs/heads/main", HEAD, "2.45.1",
                twoCommits()), () -> false);

        AnalysisCache.Usage before = cache.usage();
        assertEquals(2, before.repos(), "两个仓库各有一个缓存目录");
        assertTrue(before.bytes() > 0, "写过的缓存要占空间");

        AnalysisCache.ClearResult result = cache.clearAll();

        assertFalse(result.skipped(), "写线程可用时要真的执行");
        assertEquals(2, result.repos());
        assertTrue(result.bytes() > 0, "要报告释放的空间，设置页才能告诉用户清掉了多少");
        assertFalse(Files.exists(data.cacheDirectory(repoId)));
        assertFalse(Files.exists(data.cacheDirectory(otherRepoId)));
        assertEquals(0, cache.usage().repos());
        assertEquals(AnalysisCache.Lookup.Kind.MISSING, cache.inspect(repoId, HEAD).kind(),
                "清除之后下一次打开只能全量构建");
    }

    @Test
    void aCacheWhoseMetaIsGoneIsNeverAHitEvenIfTheCsvFilesRemain() throws IOException {
        cache.write(request(twoCommits()), () -> false);

        // 模拟"清除全部缓存"删到一半：meta.json 已经删掉，两个 CSV 还在
        Files.delete(data.cacheDirectory(repoId).resolve(AnalysisCache.META_FILE));

        assertEquals(AnalysisCache.Lookup.Kind.MISSING, cache.inspect(repoId, HEAD).kind(),
                "meta.json 是缓存完整的标记：它不在就只能全量重建，不会读到半份缓存");
    }

    @Test
    void aReadOnlyRuntimeCannotClearAnything() {
        cache.write(request(twoCommits()), () -> false);
        AnalysisCache readOnly = new AnalysisCache(data, CLOCK, null);

        AnalysisCache.ClearResult result = readOnly.clearAll();

        assertTrue(result.skipped(), "只读模式不执行删除，界面要据此说明未能清除");
        assertTrue(Files.isRegularFile(data.cacheDirectory(repoId).resolve(AnalysisCache.META_FILE)));
    }

    @Test
    void aDisabledCacheIsNeitherReadNorWritten() {
        cache.setEnabled(false);

        assertEquals(AnalysisCache.WriteOutcome.SKIPPED, cache.write(request(twoCommits()), () -> false));
        assertEquals(AnalysisCache.Lookup.Kind.DISABLED, cache.inspect(repoId, HEAD).kind());
        assertFalse(Files.exists(data.cacheDirectory(repoId)), "关闭缓存时不建目录");
    }

    @Test
    void aReadOnlyRuntimeNeverWritesEvenThoughItCanStillRead() {
        AnalysisCache readOnly = new AnalysisCache(data, CLOCK, null);

        assertEquals(AnalysisCache.WriteOutcome.SKIPPED, readOnly.write(request(twoCommits()), () -> false));
        assertEquals(AnalysisCache.Lookup.Kind.MISSING, readOnly.inspect(repoId, HEAD).kind());
        assertFalse(readOnly.delete(repoId), "只读模式不能删缓存");
    }

    @Test
    void anEmptyRepositoryWouldNotEvenBeWritten() {
        assertThrows(IllegalArgumentException.class, () -> request(List.of()));
    }

    @Test
    void incrementalWritePrependsNewRowsBeforeOldRowsAndMatchesFullBuild() throws IOException {
        List<CommitRecord> oldCommits = List.of(
                commit("2".repeat(40), "旧提交二", change("old/b.txt", ChangeType.M, 2, 1)),
                commit("1".repeat(40), "旧提交一, \"带引号\"", change("old/a.txt", ChangeType.A, 1, 0)));
        assertEquals(AnalysisCache.WriteOutcome.WRITTEN, cache.write(request(oldCommits), () -> false));
        CacheMeta oldMeta = cache.inspect(repoId, HEAD).meta();

        String newHead = "4".repeat(40);
        List<CommitRecord> newCommits = List.of(
                commit("4".repeat(40), "新增二 🎉", change("src/中文/新.java", ChangeType.R, 5, 2)),
                new CommitRecord("3".repeat(40), List.of("2".repeat(40)), "李同学", "li@example.com",
                        Optional.empty(), "新增一（时间未知）",
                        List.of(new FileChange("assets/img.png", null, ChangeType.A, 0, 0, true))));

        AnalysisCache.WriteOutcome outcome = cache.writeIncremental(
                new AnalysisCache.IncrementalRequest(repoId, "refs/heads/feature", newHead, "2.45.2",
                        newCommits, oldMeta),
                () -> false);

        assertEquals(AnalysisCache.WriteOutcome.WRITTEN, outcome);
        AnalysisCache.Lookup lookup = cache.inspect(repoId, newHead);
        assertEquals(AnalysisCache.Lookup.Kind.HIT, lookup.kind());
        assertEquals(CacheMeta.BuildMode.INCREMENTAL, lookup.meta().buildMode());
        assertEquals("refs/heads/feature", lookup.meta().headRef());
        assertEquals(newHead, lookup.meta().headHash());
        assertEquals(4, lookup.meta().commitCount());
        assertEquals(4, lookup.meta().fileChangeCount());
        assertEquals("2.45.2", lookup.meta().gitVersion());

        List<CommitRecord> expected = List.of(
                newCommits.get(0), newCommits.get(1), oldCommits.get(0), oldCommits.get(1));
        assertEquals(expected, readAll(), "增量写入后顺序应保持从新到旧：新提交在前、旧提交在后");

        // 两个 CSV 都必须保持 UTF-8 BOM + CRLF，且内容与全量构建完全一致
        byte[] incCommitsBytes = Files.readAllBytes(data.cacheDirectory(repoId).resolve(AnalysisCache.COMMITS_FILE));
        byte[] incChangesBytes = Files.readAllBytes(data.cacheDirectory(repoId).resolve(AnalysisCache.CHANGES_FILE));
        for (byte[] bytes : List.of(incCommitsBytes, incChangesBytes)) {
            assertEquals((byte) 0xEF, bytes[0]);
            assertEquals((byte) 0xBB, bytes[1]);
            assertEquals((byte) 0xBF, bytes[2]);
            assertTrue(new String(bytes, StandardCharsets.UTF_8).contains("\r\n"));
        }

        String fullRepoId = UUID.randomUUID().toString();
        assertEquals(AnalysisCache.WriteOutcome.WRITTEN, cache.write(
                new AnalysisCache.BuildRequest(fullRepoId, "refs/heads/feature", newHead, "2.45.2", expected),
                () -> false));
        assertEquals(Files.readString(data.cacheDirectory(fullRepoId).resolve(AnalysisCache.COMMITS_FILE),
                        StandardCharsets.UTF_8),
                new String(incCommitsBytes, StandardCharsets.UTF_8));
        assertEquals(Files.readString(data.cacheDirectory(fullRepoId).resolve(AnalysisCache.CHANGES_FILE),
                        StandardCharsets.UTF_8),
                new String(incChangesBytes, StandardCharsets.UTF_8));
    }

    @Test
    void cancellingDuringIncrementalWriteDeletesOldMetaAndLeavesNoTempFiles() throws IOException {
        cache.write(request(twoCommits()), () -> false);
        CacheMeta oldMeta = cache.inspect(repoId, HEAD).meta();
        String newHead = "9".repeat(40);
        List<CommitRecord> newCommits = List.of(
                commit(newHead, "新增一条", change("new.txt", ChangeType.A, 1, 0)));

        // 写完新增 1 条后、复制旧 CSV 数据行时触发取消
        AtomicInteger polls = new AtomicInteger();
        AnalysisCache.WriteOutcome outcome = cache.writeIncremental(
                new AnalysisCache.IncrementalRequest(repoId, "refs/heads/main", newHead, "2.45.1",
                        newCommits, oldMeta),
                () -> polls.incrementAndGet() > 2);

        assertEquals(AnalysisCache.WriteOutcome.CANCELLED, outcome);
        Path dir = data.cacheDirectory(repoId);
        assertFalse(Files.exists(dir.resolve(AnalysisCache.META_FILE)), "增量写入被取消时旧 meta 也已作废");
        try (var files = Files.list(dir)) {
            assertEquals(List.of(), files.map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(DataDirectory.TEMP_SUFFIX)).toList(), "残留的 .tmp 要删掉");
        }
    }

    @Test
    void incrementalWriteFailsCleanlyWhenOldCsvIsTamperedOrMissing() throws IOException {
        cache.write(request(twoCommits()), () -> false);
        CacheMeta oldMeta = cache.inspect(repoId, HEAD).meta();
        // 旧 commits.csv 少了一行，行数与 oldMeta 不符
        removeLastDataRow(data.cacheDirectory(repoId).resolve(AnalysisCache.COMMITS_FILE));

        String newHead = "9".repeat(40);
        AnalysisCache.WriteOutcome outcome = cache.writeIncremental(
                new AnalysisCache.IncrementalRequest(repoId, "refs/heads/main", newHead, "2.45.1",
                        List.of(commit(newHead, "新增", change("new.txt", ChangeType.A, 1, 0))), oldMeta),
                () -> false);

        assertEquals(AnalysisCache.WriteOutcome.FAILED, outcome);
        Path dir = data.cacheDirectory(repoId);
        assertFalse(Files.exists(dir.resolve(AnalysisCache.META_FILE)), "失败后不能留下旧 meta");
        try (var files = Files.list(dir)) {
            assertEquals(List.of(), files.map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(DataDirectory.TEMP_SUFFIX)).toList());
        }
    }

    @Test
    void incrementalWriteRespectsDisabledReadOnlyAndRequestValidation() {
        cache.write(request(twoCommits()), () -> false);
        CacheMeta oldMeta = cache.inspect(repoId, HEAD).meta();
        String newHead = "9".repeat(40);
        List<CommitRecord> one = List.of(commit(newHead, "新增", change("n.txt", ChangeType.A, 1, 0)));

        assertThrows(IllegalArgumentException.class, () -> new AnalysisCache.IncrementalRequest(
                repoId, "refs/heads/main", newHead, "2.45.1", List.of(), oldMeta));
        assertThrows(IllegalArgumentException.class, () -> new AnalysisCache.IncrementalRequest(
                UUID.randomUUID().toString(), "refs/heads/main", newHead, "2.45.1", one, oldMeta));

        AnalysisCache.IncrementalRequest req = new AnalysisCache.IncrementalRequest(
                repoId, "refs/heads/main", newHead, "2.45.1", one, oldMeta);

        cache.setEnabled(false);
        assertEquals(AnalysisCache.WriteOutcome.SKIPPED, cache.writeIncremental(req, () -> false));
        cache.setEnabled(true);
        assertTrue(Files.exists(data.cacheDirectory(repoId).resolve(AnalysisCache.META_FILE)),
                "禁用时跳过写入，不应删除现有文件");

        AnalysisCache readOnly = new AnalysisCache(data, CLOCK, null);
        assertEquals(AnalysisCache.WriteOutcome.SKIPPED, readOnly.writeIncremental(req, () -> false));
        assertTrue(Files.exists(data.cacheDirectory(repoId).resolve(AnalysisCache.META_FILE)),
                "只读模式跳过写入，不应修改磁盘");
    }

    // ---------------------------------------------------------------- 辅助

    private AnalysisCache.BuildRequest request(List<CommitRecord> commits) {
        return new AnalysisCache.BuildRequest(repoId, "refs/heads/main", HEAD, "2.45.1", commits);
    }

    private static CommitRecord commit(String hash, String subject, FileChange... changes) {
        return new CommitRecord(hash, List.of(), "张同学", "zhang@example.com",
                Optional.of(new AuthorTime(1_793_540_412L, 480)), subject, List.of(changes));
    }

    private static FileChange change(String path, ChangeType type, int additions, int deletions) {
        return new FileChange(path, type == ChangeType.R ? "旧/路径,文件.java" : null, type, additions, deletions, false);
    }

    private static List<CommitRecord> twoCommits() {
        return List.of(
                commit("f".repeat(40), "第二条", change("b.txt", ChangeType.M, 2, 1)),
                commit("e".repeat(40), "第一条", change("a.txt", ChangeType.A, 1, 0)));
    }

    private List<CommitRecord> readAll() {
        try {
            return cache.read(repoId);
        } catch (CacheCorruptedException e) {
            throw new AssertionError("缓存读不出来：" + e.getMessage(), e);
        }
    }

    private CommitRecord readOne() {
        List<CommitRecord> commits = readAll();
        assertEquals(1, commits.size());
        return commits.get(0);
    }

    private List<CommitRecord> assertDoesNotThrowRead() {
        return readAll();
    }

    private void writeMeta(CacheMeta meta) throws IOException {
        Files.writeString(data.cacheDirectory(repoId).resolve(AnalysisCache.META_FILE), meta.toJson(),
                StandardCharsets.UTF_8);
    }

    /** 去掉最后一个数据行（连同它的换行），保留表头。 */
    private static void removeLastDataRow(Path csv) throws IOException {
        String text = Files.readString(csv, StandardCharsets.UTF_8);
        int end = text.lastIndexOf("\r\n");
        int previous = text.lastIndexOf("\r\n", end - 2);
        Files.writeString(csv, text.substring(0, previous + 2), StandardCharsets.UTF_8);
    }

    /** 在文件里替换一处文本，用来伪造"被手工改坏"的缓存。 */
    private static void replaceInFile(Path file, String from, String to) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(text.contains(from), "测试要替换的内容不在文件里：" + from);
        Files.writeString(file, text.replace(from, to), StandardCharsets.UTF_8);
    }
}
