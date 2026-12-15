package edu.pbl.gitviz.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HistoryViewTest {

    @Test
    void bookmarkedSubjectsArePrefixedWithAStar() {
        assertEquals("★ 修复登录", UiSupport.commitSubjectText("修复登录", true));
        assertEquals("修复登录", UiSupport.commitSubjectText("修复登录", false));
        assertEquals("★ （无提交说明）", UiSupport.commitSubjectText("", true));
        assertEquals("（无提交说明）", UiSupport.commitSubjectText("", false));
    }

    /**
     * 紧凑断点（ui-design-spec.md §7.2）：内容区 < 860 时摘要区下沉到列表下方。
     * 主窗口最小 960 减去左侧导航 170 后内容区约 790，必须判为堆叠；默认 1280 窗口并排。
     */
    @Test
    void summaryDropsBelowTheListOnNarrowContentWidth() {
        assertTrue(HistoryView.stacksSummary(790), "960×640 窗口下的内容区应上下排列");
        assertTrue(HistoryView.stacksSummary(859), "阈值下方一律堆叠");
        assertFalse(HistoryView.stacksSummary(860), "阈值本身属于并排档");
        assertFalse(HistoryView.stacksSummary(1280 - 170), "默认窗口应左右并排");
        assertFalse(HistoryView.stacksSummary(0), "宽度未知（尚未布局）时不切换布局");
    }
}
