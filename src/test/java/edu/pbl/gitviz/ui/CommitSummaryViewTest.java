package edu.pbl.gitviz.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 摘要区正文预览的纯逻辑测试（§2.2.2 ⑥：提交说明正文的前几行）。 */
class CommitSummaryViewTest {

    @Test
    void showsAllLinesWhenWithinLimit() {
        String body = "第一行\n第二行\n第三行";
        assertEquals(body, CommitSummaryView.preview(body, 8));
    }

    @Test
    void truncatesWithNoticeWhenTooLong() {
        String body = "1\n2\n3\n4\n5";
        String preview = CommitSummaryView.preview(body, 3);
        assertTrue(preview.startsWith("1\n2\n3"));
        assertTrue(preview.contains("……（完整说明请在差异页查看）"));
        assertFalse(preview.contains("\n4"));
    }

    @Test
    void singleLineBodyIsUnchanged() {
        assertEquals("只有一行", CommitSummaryView.preview("只有一行", 8));
    }
}
