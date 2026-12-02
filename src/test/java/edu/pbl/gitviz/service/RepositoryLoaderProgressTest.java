package edu.pbl.gitviz.service;

import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitService;
import edu.pbl.gitviz.testutil.TestRepo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2 的步骤清单与"读取提交 1200 / 5800"（§2.2.6(a)）靠 {@link LoadListener} 驱动，
 * 这里验证回调的顺序、总数与逐条递增。
 */
class RepositoryLoaderProgressTest {

    @TempDir
    Path temp;

    private TestDataDirectory data;

    @AfterEach
    void closeDataDirectory() {
        if (data != null) {
            data.close();
        }
    }

    /** 每个测试用一份临时数据目录；测试从不触碰真实的 {@code ~/.gitviz}。 */
    private RepositoryLoader loader(GitService git) {
        if (data == null) {
            data = TestDataDirectory.create(temp.resolve("data"));
        }
        return data.registry().newLoader(git);
    }

    @Test
    void reportsTheFiveStepsInOrderAndCountsEveryCommit() throws OpenFailure {
        TestRepo repo = TestRepo.init(temp);
        int count = 12;
        for (int i = 1; i <= count; i++) {
            repo.write("f.txt", i + "\n").commit("提交 " + i);
        }
        List<LoadProgress> events = new ArrayList<>();

        RepositorySession session = loader(repo.gitService())
                .load(repo.root(), new CancellationToken(), events::add);

        // 步骤按执行顺序出现，各报告一次"开始"
        assertEquals(List.of(LoadStep.VALIDATE, LoadStep.LOCATE_ROOT, LoadStep.CACHE_CHECK,
                        LoadStep.READ_COMMITS, LoadStep.WRITE_CACHE),
                events.stream().map(LoadProgress::step).distinct().toList());
        assertEquals(LoadProgress.starting(LoadStep.VALIDATE), events.get(0));

        // 第一次打开没有缓存：检查缓存这一步要写明结论，用户才知道为什么要全量读取（§2.2.6(a)）
        LoadProgress cacheCheck = events.stream()
                .filter(progress -> progress.step() == LoadStep.CACHE_CHECK)
                .reduce((first, second) -> second)
                .orElseThrow();
        assertEquals("需全量构建（还没有缓存）", cacheCheck.detail());
        assertEquals(CacheStatus.Kind.FULL_BUILD, session.cacheStatus().kind());

        List<LoadProgress> reads = events.stream()
                .filter(progress -> progress.step() == LoadStep.READ_COMMITS)
                .toList();
        // 先报"开始"，再报总数（分母），然后每读一条报一次
        assertEquals(LoadProgress.starting(LoadStep.READ_COMMITS), reads.get(0));
        assertEquals(LoadProgress.counting(LoadStep.READ_COMMITS, count), reads.get(1));
        assertEquals(LongStream.rangeClosed(1, count).boxed().toList(),
                reads.subList(2, reads.size()).stream().map(LoadProgress::done).toList());

        // 分母与真正读到的条数一致，进度条不会停在 99%
        assertEquals(count, session.commitCount());
        assertTrue(reads.stream().allMatch(progress -> !progress.hasTotal() || progress.total() == count));
        assertEquals(1, reads.get(reads.size() - 1).fraction());
    }

    @Test
    void anEmptyRepositoryNeverReportsATotal() throws OpenFailure {
        TestRepo repo = TestRepo.init(temp);
        List<LoadProgress> events = new ArrayList<>();

        RepositorySession session = loader(repo.gitService())
                .load(repo.root(), new CancellationToken(), events::add);

        assertFalse(session.hasCommits());
        // 空仓库走到"读取提交"就结束：没有提交可读，也就没有分母，进度条始终是不确定态，
        // 不会先跳到 100% 再进空状态；缓存那一步也要说明"不建缓存"（§3.4.6）
        assertTrue(events.stream().allMatch(progress -> !progress.hasTotal()));
        assertEquals(LoadStep.READ_COMMITS, events.get(events.size() - 1).step());
        assertEquals(CacheStatus.Kind.NONE, session.cacheStatus().kind());
        assertTrue(events.stream().anyMatch(progress -> progress.step() == LoadStep.CACHE_CHECK
                && progress.detail().contains("空仓库")));
    }

    @Test
    void cancellingDuringTheReadIsReportedAsCancellationNotAsAFailure() {
        TestRepo repo = TestRepo.init(temp);
        int count = 30;
        for (int i = 1; i <= count; i++) {
            repo.write("f.txt", i + "\n").commit("提交 " + i);
        }
        CancellationToken token = new CancellationToken();
        AtomicBoolean cancelledMidRead = new AtomicBoolean();

        OpenFailure failure = assertThrows(OpenFailure.class,
                () -> loader(repo.gitService()).load(repo.root(), token, progress -> {
                    if (progress.done() == 5 && progress.step() == LoadStep.READ_COMMITS) {
                        cancelledMidRead.set(true);
                        token.cancel();
                    }
                }));

        assertTrue(cancelledMidRead.get(), "应当在读取提交的过程中取消，而不是读完之后");
        assertTrue(failure.isCancellation(), "取消不是错误，不应变成 P9 的提示：" + failure.info().title());
    }
}
