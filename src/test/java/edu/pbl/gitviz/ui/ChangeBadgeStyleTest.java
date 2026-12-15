package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.ChangeType;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P5 文件状态徽章的语义色分级（ui-design-spec.md §6.6）。
 *
 * <p>目标是"一眼分清新增 / 修改 / 删除"：`A` 新增绿、`M` 修改琥珀、`D` 删除红，
 * `R`/`C`/`T`（结构变化而非内容增删）留信息蓝。映射与样式表一起核对，
 * 免得改色时只改了一半（Java 挂新类、样式表还认旧名）。
 */
class ChangeBadgeStyleTest {

    @Test
    void eachChangeTypeMapsToItsSemanticState() {
        assertEquals("is-add", UiSupport.changeBadgeStyleClass(ChangeType.A), "A 应为新增态");
        assertEquals("is-modify", UiSupport.changeBadgeStyleClass(ChangeType.M), "M 应为修改态");
        assertEquals("is-del", UiSupport.changeBadgeStyleClass(ChangeType.D), "D 应为删除态");
        for (ChangeType structural : new ChangeType[]{ChangeType.R, ChangeType.C, ChangeType.T}) {
            assertEquals("is-info", UiSupport.changeBadgeStyleClass(structural),
                    structural + " 属结构变化，留信息态");
        }
    }

    @Test
    void stylesheetDefinesEveryBadgeState() throws IOException {
        String css;
        try (InputStream stream = HistoryView.class.getResourceAsStream("gitviz.css")) {
            assertTrue(stream != null, "样式表 gitviz.css 应随主资源一起打包");
            css = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        for (ChangeType type : ChangeType.values()) {
            String selector = ".gv-change-badge." + UiSupport.changeBadgeStyleClass(type);
            assertTrue(css.contains(selector), "样式表缺少徽章状态规则 " + selector);
        }
    }
}
