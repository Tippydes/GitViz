package edu.pbl.gitviz.service;

import edu.pbl.gitviz.persistence.AnalysisCache;
import edu.pbl.gitviz.persistence.DataDirectory;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitService;
import edu.pbl.gitviz.testutil.TestRepo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 两阶段加载流程测试（#51、§2.3.2）：
 * 阶段一仅读元数据并跳过写缓存 → 阶段二补全文件变更统计 → 后台写缓存 → 二次打开命中缓存；
 * 以及取消与损坏重建状态保持。
 */
class RepositoryTwoStageLoadTest {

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

    @Test
    void stage1SkipsCacheAndStage2BuildsCacheForSecondOpenHit() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        repo.write("a.txt", "第一行\n").commit("初始提交");
        repo.write("b.txt", "第二行\n").commit("新增 b.txt");
        RepositoryLoader loader = loader(repo.gitService());

        RepositorySession stage1 = loader.loadStage1(repo.root(), new CancellationToken(), true, LoadListener.NONE);
        assertFalse(stage1.statsReady(), "阶段一完成后统计尚未就绪");
        assertEquals(CacheStatus.Kind.NONE, stage1.cacheStatus().kind());
        assertEquals(2, stage1.commitCount());
        assertTrue(stage1.commits().stream().noneMatch(c -> c.statsReady()));
        Path cacheDir = new DataDirectory(data.dataRoot()).cacheDirectory(stage1.record().repoId());
        assertFalse(Files.exists(cacheDir.resolve(AnalysisCache.META_FILE)), "阶段一不应写入 AnalysisCache");

        data.registry().recordOpened(stage1.record());

        RepositorySession stage2 = loader.completeFullStats(stage1, new CancellationToken());
        assertTrue(stage2.statsReady(), "阶段二完成后统计已就绪");
        assertTrue(stage2.commits().stream().allMatch(c -> c.statsReady() && c.filesChanged() == 1));

        CacheStatus written = loader.writeCacheForSession(stage2, new CancellationToken());
        assertEquals(CacheStatus.Kind.FULL_BUILD, written.kind());
        assertTrue(Files.exists(cacheDir.resolve(AnalysisCache.META_FILE)));

        RepositorySession secondOpen = loader.loadStage1(repo.root(), new CancellationToken(), true, LoadListener.NONE);
        assertTrue(secondOpen.statsReady(), "二次打开命中缓存，直接统计就绪");
        assertEquals(CacheStatus.Kind.HIT, secondOpen.cacheStatus().kind());
        assertEquals(stage2.commits(), secondOpen.commits());
    }

    @Test
    void corruptCacheInStage1PreservesRebuiltStatusOnStage2Write() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        repo.write("a.txt", "1\n").commit("提交");
        RepositoryLoader loader = loader(repo.gitService());
        RepositorySession built = loader.load(repo.root());
        data.registry().recordOpened(built.record());

        // 破坏已有 commits.csv 触发缓存损坏重建
        Path cacheDir = new DataDirectory(data.dataRoot()).cacheDirectory(built.record().repoId());
        Files.writeString(cacheDir.resolve(AnalysisCache.COMMITS_FILE), "corrupted\r\n", StandardCharsets.UTF_8);

        RepositorySession stage1 = loader.loadStage1(repo.root(), new CancellationToken(), true, LoadListener.NONE);
        assertFalse(stage1.statsReady());
        assertTrue(stage1.cacheCorruptRebuild(), "阶段一检测到缓存损坏应记录重建标记");

        RepositorySession stage2 = loader.completeFullStats(stage1, new CancellationToken());
        CacheStatus status = loader.writeCacheForSession(stage2, new CancellationToken());
        assertEquals(CacheStatus.Kind.REBUILT_CORRUPT, status.kind());
    }

    @Test
    void cancellingStage2AndCacheWriteLeavesNoCorruptCache() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        repo.write("a.txt", "1\n").commit("提交");
        RepositoryLoader loader = loader(repo.gitService());
        RepositorySession stage1 = loader.loadStage1(repo.root(), new CancellationToken(), true, LoadListener.NONE);

        CancellationToken cancelled = new CancellationToken();
        cancelled.cancel();
        OpenFailure failure = assertThrows(OpenFailure.class, () -> loader.completeFullStats(stage1, cancelled));
        assertTrue(failure.isCancellation());

        OpenFailure writeCancelled = assertThrows(OpenFailure.class,
                () -> loader.writeCacheForSession(stage1.withStatsReady(stage1.commits(), stage1.warnings(),
                        CacheStatus.none()), cancelled));
        assertTrue(writeCancelled.isCancellation());

        Path cacheDir = new DataDirectory(data.dataRoot()).cacheDirectory(stage1.record().repoId());
        assertFalse(Files.exists(cacheDir.resolve(AnalysisCache.META_FILE)));
    }
}
