package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.service.LoadProgress;
import edu.pbl.gitviz.service.LoadStep;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
    void theEarlierStepsOnlyShowTheirNames() {
        assertEquals("校验路径与 Git 环境", LoadTask.describe(LoadProgress.starting(LoadStep.VALIDATE)));
        assertEquals("确认 Git 仓库并定位根目录", LoadTask.describe(LoadProgress.starting(LoadStep.LOCATE_ROOT)));
    }
}
