package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.service.LoadStep;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * P2 已完成那一行的文字（§2.2.6(a)、#13 AC）。
 *
 * <p>"检查缓存"的结论必须是最新的：对话框自己记下的文字可能早于结论（P2 在中途才弹出），也可能被后来
 * 的"损坏重建"改写，所以要优先用 {@link LoadTask} 按步骤留下的记录。只测选取规则，不启动 JavaFX。
 */
class LoadingDialogTextTest {

    @Test
    void theLatestConclusionWinsOverTheTextTheDialogRemembered() {
        // 命中之后才发现 CSV 损坏：结论从"缓存命中"改成了"缓存损坏，重新读取"
        assertEquals("检查缓存（缓存损坏，重新读取）",
                LoadingDialog.completedText(LoadStep.CACHE_CHECK,
                        "检查缓存（缓存命中）", "检查缓存（缓存损坏，重新读取）"));
    }

    @Test
    void theConclusionWinsEvenWhenTheDialogOnlySawTheStepName() {
        // P2 在"检查缓存"进行期间弹出：对话框自己记下的只是步骤名，结论是随后才到的
        assertEquals("检查缓存（需全量构建（还没有缓存））",
                LoadingDialog.completedText(LoadStep.CACHE_CHECK,
                        "检查缓存", "检查缓存（需全量构建（还没有缓存））"));
    }

    @Test
    void aStepWithoutAConclusionKeepsItsFinalCount() {
        // "读取提交"没有结论，但打勾之后仍应显示最后一次的计数，而不是退回步骤名
        assertEquals("读取提交 5800 / 5800",
                LoadingDialog.completedText(LoadStep.READ_COMMITS, "读取提交 5800 / 5800", null));
        assertEquals("读取新增提交 16 / 16",
                LoadingDialog.completedText(LoadStep.READ_COMMITS, "读取新增提交 16 / 16", null));
    }

    @Test
    void aStepWithNothingRecordedFallsBackToItsName() {
        assertEquals("写入缓存与仓库记录",
                LoadingDialog.completedText(LoadStep.WRITE_CACHE, null, null));
    }
}
