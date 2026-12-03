package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.FileChange;
import edu.pbl.gitviz.persistence.AnalysisCache;
import edu.pbl.gitviz.persistence.CacheMeta;
import edu.pbl.gitviz.persistence.DataDirectory;
import edu.pbl.gitviz.persistence.RepositoryStore;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitService;
import edu.pbl.gitviz.testutil.TestRepo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 分析缓存接进"打开仓库"流程之后的行为（§2.3.2②）：首次构建、再次打开命中、损坏重建、
 * 写缓存期间取消。
 *
 * <p>验收要求的口径是"命中读出的数据与直接解析 git log 的结果完全相同"，所以这里比较两次打开
 * 得到的提交列表——第一次来自 git log，第二次来自缓存。
 */
class RepositoryCacheTest {

    @TempDir
    Path temp;

    private TestDataDirectory data;

    @AfterEach
    void closeDataDirectory() {
        if (data != null) {
            data.close();
        }
    }

    private RepositoryLoader loader(GitService git) {
        if (data == null) {
            data = TestDataDirectory.create(temp.resolve("data"));
        }
        return data.registry().newLoader(git);
    }

    private Path cacheOf(String repoId) {
        return new DataDirectory(data.dataRoot()).cacheDirectory(repoId);
    }

    /** 第一次打开建缓存，第二次打开命中，两次的提交完全一致。 */
    @Test
    void theSecondOpenComesFromTheCacheAndMatchesTheFirstExactly() throws Exception {
        TestRepo repo = repositoryWithMixedHistory(temp);
        RepositoryLoader loader = loader(repo.gitService());

        RepositorySession first = loader.load(repo.root());
        data.registry().recordOpened(first.record());
        RepositorySession second = loader.load(repo.root());

        assertEquals(CacheStatus.Kind.FULL_BUILD, first.cacheStatus().kind(), "第一次没有缓存，只能全量读取");
        assertEquals(CacheStatus.Kind.HIT, second.cacheStatus().kind());
        assertTrue(second.cacheStatus().describe().startsWith("已从本地缓存加载（构建于 "));
        assertEquals(first.commits(), second.commits(), "缓存读出来的数据必须与 git log 解析出的完全相同");
        assertEquals(first.head().orElseThrow(), second.head().orElseThrow());
    }

    /** 缓存里有中文说明、中文路径、重命名、二进制文件与合并提交时，往返之后仍然一致。 */
    @Test
    void specialCommitContentSurvivesTheCacheRoundTrip() throws Exception {
        TestRepo repo = repositoryWithMixedHistory(temp);
        RepositoryLoader loader = loader(repo.gitService());
        data.registry().recordOpened(loader.load(repo.root()).record());

        List<CommitRecord> cached = loader.load(repo.root()).commits();

        CommitRecord merge = cached.stream().filter(CommitRecord::isMerge).findFirst().orElseThrow();
        assertTrue(merge.fileChanges().size() > 0, "合并提交要保留相对第一父提交的变更");
        assertTrue(cached.stream().anyMatch(commit -> commit.subject().contains("\"登录页\"")),
                "带双引号的说明要原样回来");
        assertTrue(cached.stream().anyMatch(commit -> commit.subject().contains("，")),
                "带中文逗号的说明要原样回来");
        assertTrue(cached.stream().anyMatch(commit -> commit.subject().contains("🎉")),
                "Emoji 要原样回来（文件是 UTF-8，不能按默认字符集写）");
        assertTrue(cached.stream().flatMap(commit -> commit.fileChanges().stream())
                        .anyMatch(change -> change.path().startsWith("docs/中文目录/")),
                "中文路径要原样回来");
        assertTrue(cached.stream().flatMap(commit -> commit.fileChanges().stream())
                        .anyMatch(FileChange::binary), "二进制文件的标记要保留");
        assertTrue(cached.stream().flatMap(commit -> commit.fileChanges().stream())
                        .anyMatch(change -> change.oldPath() != null), "重命名的旧路径要保留");
    }

    /** 缓存少了行（被手工删掉一行）：丢弃重建，并在状态栏说明。 */
    @Test
    void aTruncatedCacheIsRebuiltAndReported() throws Exception {
        TestRepo repo = repositoryWithMixedHistory(temp);
        RepositoryLoader loader = loader(repo.gitService());
        RepositorySession first = loader.load(repo.root());
        data.registry().recordOpened(first.record());
        Path commitsCsv = cacheOf(first.record().repoId()).resolve(AnalysisCache.COMMITS_FILE);
        List<String> lines = Files.readAllLines(commitsCsv, StandardCharsets.UTF_8);
        Files.write(commitsCsv, lines.subList(0, lines.size() - 1), StandardCharsets.UTF_8);

        RepositorySession rebuilt = loader.load(repo.root());

        assertEquals(CacheStatus.Kind.REBUILT_CORRUPT, rebuilt.cacheStatus().kind());
        assertEquals("缓存损坏，已重新构建", rebuilt.cacheStatus().describe());
        assertEquals(first.commits(), rebuilt.commits(), "重建之后的数据要与第一次完全一样");
        assertEquals(CacheStatus.Kind.HIT, loader.load(repo.root()).cacheStatus().kind(),
                "重建要写回磁盘，否则每次打开都会重复报损坏");
    }

    /** meta.json 被删掉：按"没有缓存"处理，重新全量构建。 */
    @Test
    void aCacheWithoutMetaIsRebuilt() throws Exception {
        TestRepo repo = repositoryWithMixedHistory(temp);
        RepositoryLoader loader = loader(repo.gitService());
        RepositorySession first = loader.load(repo.root());
        data.registry().recordOpened(first.record());
        Files.delete(cacheOf(first.record().repoId()).resolve(AnalysisCache.META_FILE));

        RepositorySession rebuilt = loader.load(repo.root());

        assertEquals(CacheStatus.Kind.FULL_BUILD, rebuilt.cacheStatus().kind());
        assertEquals(first.commits(), rebuilt.commits());
    }

    /**
     * 先构建缓存，再新增若干提交（含分支、重命名、二进制与合并提交）后增量更新：
     * 缓存 CSV 排序后与重新全量构建逐行相同（直接验证 §2.3.2 的推导、#14 AC）。
     */
    @Test
    void incrementalUpdateWithNewAndMergeCommitsMatchesFullBuildRowByRow() throws Exception {
        TestRepo repo = repositoryWithMixedHistory(temp);
        RepositoryLoader loader = loader(repo.gitService());
        RepositorySession first = loader.load(repo.root());
        data.registry().recordOpened(first.record());

        // 新增普通提交、分支提交（作者时间穿插在旧历史里）、主干改动与合并提交：共 4 条新提交
        repo.write("docs/新增.md", "新增文档\n").commit("新增文档, \"增量测试\" 🎉");
        repo.branch("inc-branch").checkout("inc-branch")
                .at("2026-10-15T10:00:00+08:00")
                .write("branch-file.txt", "分支文件\n")
                .writeBytes("assets/inc.png", new byte[] { (byte) 0x89, 'P', 'N', 'G', 0, 9 })
                .commit("增量分支上的提交");
        repo.checkout("main")
                .at("2026-11-05T10:00:00+08:00")
                .rename("README.md", "docs/README-moved.md")
                .commit("主干重命名 README");
        repo.at("2026-11-05T11:00:00+08:00").merge("inc-branch", "合并 inc-branch");

        List<LoadProgress> events = new ArrayList<>();
        RepositorySession updated = loader.load(repo.root(), new CancellationToken(), events::add);
        data.registry().recordOpened(updated.record());

        assertEquals(CacheStatus.Kind.INCREMENTAL, updated.cacheStatus().kind());
        assertEquals("已增量更新 4 条", updated.cacheStatus().describe());
        assertEquals(first.commitCount() + 4, updated.commitCount());

        // P2 步骤结论与增量进度
        assertEquals("HEAD 已前进，增量更新", lastDetailOf(events, LoadStep.CACHE_CHECK));
        List<LoadProgress> reads = events.stream()
                .filter(progress -> progress.step() == LoadStep.READ_COMMITS)
                .toList();
        assertTrue(reads.stream().allMatch(LoadProgress::incremental), "增量读取的每条进度都应标记为增量");
        assertEquals(LoadProgress.startingIncremental(), reads.get(0));
        assertEquals(LoadProgress.countingIncremental(4), reads.get(1));
        assertEquals(LongStream.rangeClosed(1, 4).boxed().toList(),
                reads.subList(2, reads.size()).stream().map(LoadProgress::done).toList());

        // meta.json 的 buildMode 与计数
        Path incCacheDir = cacheOf(updated.record().repoId());
        String metaJson = Files.readString(incCacheDir.resolve(AnalysisCache.META_FILE), StandardCharsets.UTF_8);
        assertTrue(metaJson.contains("\"buildMode\": \"" + CacheMeta.BuildMode.INCREMENTAL.name() + "\""), metaJson);
        assertTrue(metaJson.contains("\"commitCount\": " + updated.commitCount()), metaJson);

        // 与全新目录里重新全量构建的结果逐行比较（排序后）
        try (TestDataDirectory freshData = TestDataDirectory.create(temp.resolve("fresh-full-data"))) {
            RepositoryLoader freshLoader = freshData.registry().newLoader(repo.gitService());
            RepositorySession freshFull = freshLoader.load(repo.root());

            assertEquals(CacheStatus.Kind.FULL_BUILD, freshFull.cacheStatus().kind());
            assertEquals(freshFull.commits(), updated.commits(), "内存中的提交列表必须与全量构建完全一致");

            Path fullCacheDir = new DataDirectory(freshData.dataRoot()).cacheDirectory(freshFull.record().repoId());
            assertCsvMatchesAfterSorting(
                    fullCacheDir.resolve(AnalysisCache.COMMITS_FILE),
                    incCacheDir.resolve(AnalysisCache.COMMITS_FILE));
            assertCsvMatchesAfterSorting(
                    fullCacheDir.resolve(AnalysisCache.CHANGES_FILE),
                    incCacheDir.resolve(AnalysisCache.CHANGES_FILE));
        }

        // 第三次打开：直接命中刚增量写好的缓存，结果不变
        RepositorySession third = loader.load(repo.root());
        assertEquals(CacheStatus.Kind.HIT, third.cacheStatus().kind());
        assertEquals(updated.commits(), third.commits());
    }

    /** 用 git commit --amend 改写历史后打开：旧 head 不再是新 HEAD 的祖先，转为全量构建。 */
    @Test
    void rewritingHistoryWithAmendTriggersFullBuild() throws Exception {
        TestRepo repo = repositoryWithMixedHistory(temp);
        RepositoryLoader loader = loader(repo.gitService());
        RepositorySession first = loader.load(repo.root());
        data.registry().recordOpened(first.record());
        String oldHead = first.head().orElseThrow().hash();

        repo.write("amended.txt", "改写内容\n");
        repo.git("add", "-A");
        repo.git("commit", "-q", "--amend", "-m", "amend-after-cache");

        List<LoadProgress> events = new ArrayList<>();
        RepositorySession rebuilt = loader.load(repo.root(), new CancellationToken(), events::add);

        assertEquals(CacheStatus.Kind.FULL_BUILD, rebuilt.cacheStatus().kind());
        assertEquals("历史已改写，需全量构建", lastDetailOf(events, LoadStep.CACHE_CHECK));
        assertTrue(events.stream().filter(p -> p.step() == LoadStep.READ_COMMITS).noneMatch(LoadProgress::incremental));
        assertFalse(rebuilt.findCommit(oldHead).isPresent(), "被 amend 掉的旧提交不应残留在结果中");
        assertEquals("amend-after-cache", rebuilt.findCommit(rebuilt.head().orElseThrow().hash()).orElseThrow().subject());
        String metaJson = Files.readString(cacheOf(rebuilt.record().repoId()).resolve(AnalysisCache.META_FILE),
                StandardCharsets.UTF_8);
        assertTrue(metaJson.contains("\"buildMode\": \"FULL\""), metaJson);
    }

    /** 用 git reset 改写历史（回退提交）后打开：旧 head 不是新 HEAD 的祖先，转为全量构建。 */
    @Test
    void rewritingHistoryWithResetTriggersFullBuild() throws Exception {
        TestRepo repo = repositoryWithMixedHistory(temp);
        RepositoryLoader loader = loader(repo.gitService());
        RepositorySession first = loader.load(repo.root());
        data.registry().recordOpened(first.record());

        repo.git("reset", "-q", "--hard", "HEAD~2");

        List<LoadProgress> events = new ArrayList<>();
        RepositorySession rebuilt = loader.load(repo.root(), new CancellationToken(), events::add);

        assertEquals(CacheStatus.Kind.FULL_BUILD, rebuilt.cacheStatus().kind());
        assertEquals("历史已改写，需全量构建", lastDetailOf(events, LoadStep.CACHE_CHECK));
        assertTrue(rebuilt.commitCount() < first.commitCount());
        assertEquals(repo.gitService().readLog(repo.root()).size(), rebuilt.commitCount());
    }

    /** 切换到另一条分叉分支（旧 head 不是新 HEAD 的祖先）：转为全量构建。 */
    @Test
    void switchingToAnotherDivergedBranchTriggersFullBuild() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        repo.write("a.txt", "1\n").commit("根提交");
        repo.branch("other");
        repo.write("main.txt", "m\n").commit("main 上的提交");

        RepositoryLoader loader = loader(repo.gitService());
        RepositorySession onMain = loader.load(repo.root());
        data.registry().recordOpened(onMain.record());

        repo.checkout("other").write("other.txt", "o\n").commit("other 分支的提交");

        List<LoadProgress> events = new ArrayList<>();
        RepositorySession onOther = loader.load(repo.root(), new CancellationToken(), events::add);

        assertEquals(CacheStatus.Kind.FULL_BUILD, onOther.cacheStatus().kind());
        assertEquals("历史已改写，需全量构建", lastDetailOf(events, LoadStep.CACHE_CHECK));
        assertEquals("refs/heads/other", onOther.head().orElseThrow().ref());
        assertEquals(2, onOther.commitCount());
        assertTrue(onOther.commits().stream().anyMatch(c -> c.subject().equals("other 分支的提交")));
        assertTrue(onOther.commits().stream().noneMatch(c -> c.subject().equals("main 上的提交")));
    }

    /** HEAD 已前进且是祖先，但旧缓存 CSV 已损坏：回退全量读取与全量重写，状态栏提示已重新构建。 */
    @Test
    void corruptedOldCacheDuringIncrementalUpdateFallsBackToFullRebuild() throws Exception {
        TestRepo repo = repositoryWithMixedHistory(temp);
        RepositoryLoader loader = loader(repo.gitService());
        RepositorySession first = loader.load(repo.root());
        data.registry().recordOpened(first.record());

        // 新增提交的同时，把旧 commits.csv 截断一行模拟缓存损坏
        repo.write("new.txt", "new\n").commit("新增一条");
        Path commitsCsv = cacheOf(first.record().repoId()).resolve(AnalysisCache.COMMITS_FILE);
        List<String> lines = Files.readAllLines(commitsCsv, StandardCharsets.UTF_8);
        Files.write(commitsCsv, lines.subList(0, lines.size() - 1), StandardCharsets.UTF_8);

        List<LoadProgress> events = new ArrayList<>();
        RepositorySession rebuilt = loader.load(repo.root(), new CancellationToken(), events::add);

        assertEquals(CacheStatus.Kind.REBUILT_CORRUPT, rebuilt.cacheStatus().kind());
        assertEquals("缓存损坏，已重新构建", rebuilt.cacheStatus().describe());
        assertEquals("缓存损坏，重新读取", lastDetailOf(events, LoadStep.CACHE_CHECK));
        assertTrue(events.stream().filter(p -> p.step() == LoadStep.READ_COMMITS).noneMatch(LoadProgress::incremental));
        assertEquals(first.commitCount() + 1, rebuilt.commitCount());
        assertEquals(CacheStatus.Kind.HIT, loader.load(repo.root()).cacheStatus().kind());
    }

    /** 增量写缓存期间取消：旧 meta 已删除、不留 .tmp、不写仓库记录，下次打开全量重建成功。 */
    @Test
    void cancellingDuringIncrementalWriteLeavesNoMetaAndNextOpenRebuilds() throws Exception {
        TestRepo repo = repositoryWithMixedHistory(temp);
        RepositoryLoader loader = loader(repo.gitService());
        RepositorySession first = loader.load(repo.root());
        data.registry().recordOpened(first.record());
        repo.write("cancel.txt", "c\n").commit("准备增量更新但被取消");

        CancellationToken token = new CancellationToken();
        OpenFailure failure = assertThrows(OpenFailure.class, () -> loader.load(repo.root(), token,
                progress -> {
                    if (progress.step() == LoadStep.WRITE_CACHE) {
                        token.cancel();
                    }
                }));

        assertTrue(failure.isCancellation());
        Path cacheDir = cacheOf(first.record().repoId());
        assertFalse(Files.exists(cacheDir.resolve(AnalysisCache.META_FILE)), "取消时不能保留旧 meta 或写新 meta");
        try (Stream<Path> files = Files.list(cacheDir)) {
            assertEquals(List.of(), files.map(p -> p.getFileName().toString())
                    .filter(name -> name.endsWith(DataDirectory.TEMP_SUFFIX)).toList());
        }

        RepositorySession recovered = loader.load(repo.root());
        assertEquals(CacheStatus.Kind.FULL_BUILD, recovered.cacheStatus().kind());
        assertEquals(first.commitCount() + 1, recovered.commitCount());
    }

    /** 写缓存期间取消：不留 meta.json、不写仓库记录，下次打开重新构建且结果正确。 */
    @Test
    void cancellingWhileWritingTheCacheLeavesNothingBehind() throws Exception {
        TestRepo repo = repositoryWithMixedHistory(temp);
        RepositoryLoader loader = loader(repo.gitService());
        CancellationToken token = new CancellationToken();

        OpenFailure failure = assertThrows(OpenFailure.class, () -> loader.load(repo.root(), token,
                progress -> {
                    if (progress.step() == LoadStep.WRITE_CACHE) {
                        token.cancel();
                    }
                }));

        assertTrue(failure.isCancellation(), "取消不是错误，不应变成 P9 的提示：" + failure.info().title());
        assertTrue(data.registry().records().isEmpty(), "取消时不能写 repositories.json");
        assertFalse(Files.exists(data.repositoriesFile()));
        try (Stream<Path> files = Files.walk(data.dataRoot())) {
            assertEquals(List.of(), files.filter(path -> path.getFileName().toString()
                    .equals(AnalysisCache.META_FILE)).toList(), "取消时不能留下 meta.json");
        }

        RepositorySession next = loader.load(repo.root());

        assertEquals(CacheStatus.Kind.FULL_BUILD, next.cacheStatus().kind(), "上次没写成功，这次重新构建");
        assertEquals(6, next.commitCount(), "根提交、修复、加图片、重命名、分支、合并");
        // 缓存目录以 repoId 命名，而记录要由界面在打开成功后提交；不落记录，下次打开就没有 repoId 可用
        data.registry().recordOpened(next.record());
        assertEquals(CacheStatus.Kind.HIT, loader.load(repo.root()).cacheStatus().kind());
    }

    /** 空仓库不建缓存，也没有缓存状态可显示。 */
    @Test
    void anEmptyRepositoryGetsNoCacheAtAll() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        RepositoryLoader loader = loader(repo.gitService());

        RepositorySession session = loader.load(repo.root());
        data.registry().recordOpened(session.record());
        loader.load(repo.root());

        assertEquals(CacheStatus.Kind.NONE, session.cacheStatus().kind());
        assertEquals("", session.cacheStatus().describe());
        Path cache = new DataDirectory(data.dataRoot()).cacheDirectory();
        assertFalse(Files.exists(cache.resolve(session.record().repoId())));
    }

    /** 缓存目录不属于本仓库（meta.json 里的 repoId 被改成别的）：不认，重建成自己的。 */
    @Test
    void aCacheCopiedFromAnotherRepositoryIsIgnored() throws Exception {
        TestRepo repo = repositoryWithMixedHistory(temp);
        RepositoryLoader loader = loader(repo.gitService());
        RepositorySession first = loader.load(repo.root());
        data.registry().recordOpened(first.record());
        // 目录名仍是本仓库的 repoId，但文件内容自称属于另一个仓库——目录被手工复制过就长这样
        Path meta = cacheOf(first.record().repoId()).resolve(AnalysisCache.META_FILE);
        String json = Files.readString(meta, StandardCharsets.UTF_8);
        Files.writeString(meta, json.replace(first.record().repoId(), java.util.UUID.randomUUID().toString()),
                StandardCharsets.UTF_8);
        List<LoadProgress> events = new ArrayList<>();

        RepositorySession second = loader.load(repo.root(), new CancellationToken(), events::add);

        assertEquals(CacheStatus.Kind.FULL_BUILD, second.cacheStatus().kind());
        assertEquals("需全量构建（缓存不属于该仓库）", events.stream()
                        .filter(progress -> progress.step() == LoadStep.CACHE_CHECK)
                        .reduce((earlier, later) -> later)
                        .orElseThrow()
                        .detail(),
                "这一步要说明是 repoId 对不上，而不是笼统的「没有缓存」");
        assertEquals(first.commits(), second.commits());
    }

    /** 关掉缓存后，一个从未打开过的仓库也要得到"未启用缓存"，而不是"还没有缓存"。 */
    @Test
    void aDisabledCacheIsReportedAsDisabledEvenForARepositoryWithoutAnyRecord() throws Exception {
        TestRepo repo = repositoryWithMixedHistory(temp);
        PersistenceService persistence = PersistenceService.open(temp.resolve("disabled-data"),
                java.time.Clock.systemDefaultZone());
        try {
            AnalysisCache disabled = persistence.runtime().newAnalysisCache();
            disabled.setEnabled(false);
            RepositoryLoader loader = new RepositoryLoader(repo.gitService(),
                    RepositoryStore.load(persistence.runtime()), disabled);
            List<LoadProgress> events = new ArrayList<>();

            RepositorySession session = loader.load(repo.root(), new CancellationToken(), events::add);

            // 原因是"用户关了缓存"，不是"这个仓库还没有缓存"——两者对用户的含义完全不同
            assertEquals(CacheStatus.Kind.DISABLED, session.cacheStatus().kind());
            assertEquals("未启用缓存", events.stream()
                            .filter(progress -> progress.step() == LoadStep.CACHE_CHECK)
                            .reduce((earlier, later) -> later)
                            .orElseThrow()
                            .detail());
            assertFalse(Files.exists(new DataDirectory(persistence.dataDirectory())
                    .cacheDirectory(session.record().repoId())), "关掉缓存时不建目录");
        } finally {
            persistence.close();
        }
    }

    /** 设置里关掉缓存后再次打开：既不读也不写，已有缓存文件保留（#19 验收）。 */
    @Test
    void turningTheCacheOffKeepsExistingFilesAndStopsReadingThem() throws Exception {
        TestRepo repo = repositoryWithMixedHistory(temp);
        RepositoryLoader loader = loader(repo.gitService());
        RepositorySession first = loader.load(repo.root());
        data.registry().recordOpened(first.record());
        Path cacheDir = cacheOf(first.record().repoId());

        data.registry().setCacheEnabled(false);
        RepositorySession second = loader.load(repo.root());

        assertEquals(CacheStatus.Kind.DISABLED, second.cacheStatus().kind());
        assertEquals(first.commits(), second.commits(), "关掉缓存只影响存取方式，数据仍然来自 Git");
        assertTrue(Files.isRegularFile(cacheDir.resolve(AnalysisCache.META_FILE)), "已有缓存文件要保留");
        assertTrue(Files.isRegularFile(cacheDir.resolve(AnalysisCache.COMMITS_FILE)), "已有缓存文件要保留");
    }

    /** "清除全部缓存"之后，下一次打开没有任何可用的缓存，只能全量重建（#19 验收）。 */
    @Test
    void clearingAllCachesForcesAFullRebuildOnTheNextOpen() throws Exception {
        TestRepo repo = repositoryWithMixedHistory(temp);
        RepositoryLoader loader = loader(repo.gitService());
        RepositorySession first = loader.load(repo.root());
        data.registry().recordOpened(first.record());
        assertTrue(data.registry().cacheUsage().bytes() > 0, "先建一份缓存");

        CacheClearResult cleared = data.registry().clearAllCaches();
        assertEquals(0, data.registry().cacheUsage().repos(), "清除后占用归零，再次打开才会重新写入");
        RepositorySession second = loader.load(repo.root());

        assertFalse(cleared.skipped());
        assertEquals(1, cleared.repos());
        assertEquals(CacheStatus.Kind.FULL_BUILD, second.cacheStatus().kind());
        assertEquals(first.commits(), second.commits());
    }

    /** 清除全部缓存过程被中断（meta.json 已删但两个 CSV 还在）时，下次打开仍必须全量重建（#19 验收）。 */
    @Test
    void anInterruptedClearThatLeavesCsvFilesStillForcesAFullRebuild() throws Exception {
        TestRepo repo = repositoryWithMixedHistory(temp);
        RepositoryLoader loader = loader(repo.gitService());
        RepositorySession first = loader.load(repo.root());
        data.registry().recordOpened(first.record());
        Path cacheDir = cacheOf(first.record().repoId());

        Files.delete(cacheDir.resolve(AnalysisCache.META_FILE));
        assertTrue(Files.isRegularFile(cacheDir.resolve(AnalysisCache.COMMITS_FILE)), "模拟中断后 CSV 仍在");
        assertTrue(Files.isRegularFile(cacheDir.resolve(AnalysisCache.CHANGES_FILE)), "模拟中断后 CSV 仍在");

        RepositorySession second = loader.load(repo.root());

        assertEquals(CacheStatus.Kind.FULL_BUILD, second.cacheStatus().kind());
        assertEquals(first.commits(), second.commits());
        assertTrue(Files.isRegularFile(cacheDir.resolve(AnalysisCache.META_FILE)), "全量重建后 meta.json 已恢复");
    }

    /**
     * 一个有代表性的仓库：根提交、中文提交说明（含逗号与双引号）、Emoji、中文路径、
     * 重命名、二进制文件、分支与合并提交。
     */
    private static TestRepo repositoryWithMixedHistory(Path temp) throws IOException {
        TestRepo repo = TestRepo.init(temp);
        repo.write("README.md", "初始化\n")
                .write("docs/中文目录/说明.md", "中文路径\n")
                .commit("初始化项目");
        repo.write("src/Main.java", "class Main {}\n")
                .commit("修复 \"登录页\", 调整样式 🎉");
        repo.writeBytes("assets/logo.png", new byte[] { (byte) 0x89, 'P', 'N', 'G', 0, 1, 2 })
                .commit("加入图片，顺便看看中文逗号，是否正常");
        repo.rename("src/Main.java", "src/App.java").commit("重命名入口文件");
        repo.branch("feature").checkout("feature").write("feature.txt", "分支内容\n").commit("分支上的提交");
        repo.checkout("main").merge("feature", "合并 feature 分支");
        return repo;
    }

    private static String lastDetailOf(List<LoadProgress> events, LoadStep step) {
        return events.stream()
                .filter(progress -> progress.step() == step && !progress.detail().isEmpty())
                .reduce((earlier, later) -> later)
                .orElseThrow()
                .detail();
    }

    /** 两个 CSV 的表头一致，且数据行排序后逐行完全相同（§3.8 增量等于全量）。 */
    private static void assertCsvMatchesAfterSorting(Path fullCsv, Path incrementalCsv) throws IOException {
        List<String> fullLines = Files.readAllLines(fullCsv, StandardCharsets.UTF_8);
        List<String> incLines = Files.readAllLines(incrementalCsv, StandardCharsets.UTF_8);
        assertEquals(fullLines.get(0), incLines.get(0), fullCsv.getFileName() + " 表头应一致");
        List<String> fullBody = fullLines.subList(1, fullLines.size()).stream().sorted().toList();
        List<String> incBody = incLines.subList(1, incLines.size()).stream().sorted().toList();
        assertEquals(fullBody, incBody, fullCsv.getFileName() + " 排序后应与全量构建逐行相同");
    }
}
