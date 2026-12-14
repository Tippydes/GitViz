package edu.pbl.gitviz.ui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 摘要区正文预览与样式契约测试（§2.2.2 ⑥）。 */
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

    @Test
    void stylesheetAppliesUniformFontSizeToSummaryActionButtons() throws IOException {
        String css;
        try (InputStream stream = CommitSummaryView.class.getResourceAsStream("gitviz.css")) {
            assertNotNull(stream, "样式表 gitviz.css 应随主资源一起打包");
            css = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        int rule = css.indexOf(".gv-summary-actions .button");
        assertTrue(rule >= 0, "摘要区操作栏按钮应统一样式类");
        String body = css.substring(rule, Math.min(css.length(), rule + 100));
        assertTrue(body.contains("-fx-font-size: 0.857em;"), "操作栏内按钮应统一使用 0.857em 字号");
        assertFalse(css.contains(".summary-view-diff"), "不应只给单个按钮单独设置字号");
    }
}
