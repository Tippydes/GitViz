package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.ActiveTab;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 工作区子页恢复的纯逻辑测试（§2.3.1 T03、#12、#16）。
 */
class WorkspaceTabTest {

    @Test
    void restoresTheTabRecordedInTheRepositoryRecord() {
        assertEquals(ActiveTab.HISTORY, WorkspaceView.resolveSupportedTab(ActiveTab.HISTORY));
        assertEquals(ActiveTab.STATS, WorkspaceView.resolveSupportedTab(ActiveTab.STATS));
        assertEquals(ActiveTab.BOOKMARKS, WorkspaceView.resolveSupportedTab(ActiveTab.BOOKMARKS),
                "P6 接入后，上次停在书签页的仓库应回到书签页");
        assertEquals(ActiveTab.HISTORY, WorkspaceView.resolveSupportedTab(null));
    }
}
