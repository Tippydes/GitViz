package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.ActiveTab;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 工作区子页恢复的纯逻辑测试（§2.3.1 T03、#12）。
 */
class WorkspaceTabTest {

    @Test
    void restoresHistoryAndStatsAndFallsBackUnsupportedBookmarksToHistoryBeforeP6() {
        assertEquals(ActiveTab.HISTORY, WorkspaceView.resolveSupportedTab(ActiveTab.HISTORY));
        assertEquals(ActiveTab.STATS, WorkspaceView.resolveSupportedTab(ActiveTab.STATS));
        assertEquals(ActiveTab.HISTORY, WorkspaceView.resolveSupportedTab(ActiveTab.BOOKMARKS));
        assertEquals(ActiveTab.HISTORY, WorkspaceView.resolveSupportedTab(null));
    }
}
