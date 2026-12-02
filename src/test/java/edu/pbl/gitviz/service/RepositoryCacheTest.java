package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.FileChange;
import edu.pbl.gitviz.persistence.AnalysisCache;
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

    /** 仓库有了新提交：本 ticket 一律全量重建（增量由 #14 加入）。 */
    @Test
    void aNewCommitTriggersAFullRebuild() throws Exception {
        TestRepo repo = repositoryWithMixedHistory(temp);
        RepositoryLoader loader = loader(repo.gitService());
        RepositorySession first = loader.load(repo.root());
        data.registry().recordOpened(first.record());
        repo.write("新文件.txt", "新内容\n").commit("打开之后又提交了");

        RepositorySession second = loader.load(repo.root());

        assertEquals(CacheStatus.Kind.FULL_BUILD, second.cacheStatus().kind(), "HEAD 变了就全量重建");
        assertEquals(first.commitCount() + 1, second.commitCount());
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
}
