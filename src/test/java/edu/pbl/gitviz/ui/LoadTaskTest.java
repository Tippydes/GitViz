package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.service.LoadProgress;
import edu.pbl.gitviz.service.LoadStep;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * P2 步骤行的文字（图 7）：进行中的"读取提交"要带上实时数字，其余步骤只显示名字。
 *
 * <p>只测文案，不启动 JavaFX——其它行为（延迟、取消）分别在 {@link LoadDialogDelayTest}
 * 与 {@code RepositoryLoaderCancelTest} 中覆盖。
 */
class LoadTaskTest {

    @Test
    void theReadStepShowsHowManyCommitsWereRead() {
        assertEquals("读取提交 1200 / 5800",
                LoadTask.describe(new LoadProgress(LoadStep.READ_COMMITS, 1200, 5800)));
    }

    @Test
    void theReadStepOmitsTheNumbersWhileTheTotalIsUnknown() {
        assertEquals("读取提交", LoadTask.describe(LoadProgress.starting(LoadStep.READ_COMMITS)));
    }

    @Test
    void incrementalReadStepShowsNewCommitProgress() {
        assertEquals("读取新增提交", LoadTask.describe(LoadProgress.startingIncremental(LoadStep.READ_COMMITS)));
        assertEquals("读取新增提交 0 / 16", LoadTask.describe(LoadProgress.countingIncremental(LoadStep.READ_COMMITS, 16)));
        assertEquals("读取新增提交 12 / 16", LoadTask.describe(LoadProgress.readingIncremental(12, 16)));
    }

    @Test
    void cacheCheckConclusionsRenderForIncrementalAndHistoryRewritten() {
        assertEquals("检查缓存（HEAD 已前进，增量更新）",
                LoadTask.describe(LoadProgress.conclusion(LoadStep.CACHE_CHECK, "HEAD 已前进，增量更新")));
        assertEquals("检查缓存（历史已改写，需全量构建）",
                LoadTask.describe(LoadProgress.conclusion(LoadStep.CACHE_CHECK, "历史已改写，需全量构建")));
    }

    @Test
    void theEarlierStepsOnlyShowTheirNames() {
        assertEquals("校验路径与 Git 环境", LoadTask.describe(LoadProgress.starting(LoadStep.VALIDATE)));
        assertEquals("确认 Git 仓库并定位根目录", LoadTask.describe(LoadProgress.starting(LoadStep.LOCATE_ROOT)));
    }

    /**
     * P2 延迟 300 毫秒才创建（§2.2.6(a)）：小型仓库在这段时间里已经越过"检查缓存"，
     * 对话框拿到的是下一步的快照。结论必须按步骤留住，否则用户永远看不到"为什么这次快或慢"。
     */
    @Test
    void theCacheConclusionSurvivesUntilTheDialogIsCreatedAfterTheDelay() {
        StepDetails details = new StepDetails();

        details.record(LoadProgress.conclusion(LoadStep.CACHE_CHECK, "需全量构建（还没有缓存）"));
        // 300 毫秒后：对话框建好时"当前进度"已经是读取提交
        details.record(LoadProgress.starting(LoadStep.READ_COMMITS));

        assertEquals("检查缓存（需全量构建（还没有缓存））", details.of(LoadStep.CACHE_CHECK));
        assertNull(details.of(LoadStep.READ_COMMITS), "没有结论的步骤不留文字，界面显示步骤名");
    }

    @Test
    void aLaterConclusionForTheSameStepReplacesTheEarlierOne() {
        StepDetails details = new StepDetails();

        details.record(LoadProgress.conclusion(LoadStep.CACHE_CHECK, "缓存命中"));
        details.record(LoadProgress.conclusion(LoadStep.CACHE_CHECK, "缓存损坏，重新读取"));

        assertEquals("检查缓存（缓存损坏，重新读取）", details.of(LoadStep.CACHE_CHECK));
    }
}
