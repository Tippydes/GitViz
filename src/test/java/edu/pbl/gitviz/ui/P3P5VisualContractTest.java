package edu.pbl.gitviz.ui;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P3 提交历史与 P5 提交详情/差异页的样式类契约（ui-design-spec.md §6.4、§6.6、§6.1）。
 *
 * <p>类名迁移是一次性动作："先加新类、再删旧类"，两个页面同时迁完。这里把结果钉住：
 * 规格里列出的 {@code .gv-*} 选择器必须存在，旧类名必须从样式表里消失——否则改名只做了一半，
 * 样式静默失效（JavaFX 遇到不存在的类名不报错，只是看起来"没生效"）。
 *
 * <p>颜色只允许引用 {@code -gv-*} / {@code -md-sys-color-*} 令牌（§4.4）：P3/P5 的规则里出现
 * {@code #HEX} 即视为硬编码，和 Java 里写内联色值同等违规。
 */
class P3P5VisualContractTest {

    /** 规格 §6.4 / §6.6 的目标类，以及它们承担的子部件选择器。 */
    private static final List<String> REQUIRED_SELECTORS = List.of(
            // P3 页面骨架与筛选栏（§6.4）
            ".gv-history-view",
            ".gv-filter-bar",
            ".gv-filter-label",
            ".gv-filter-bar .date-picker.date-invalid",
            // P3 列表 / 视图切换（§6.4、§6.2）
            ".gv-commit-list",
            ".gv-commit-list .gv-hash-column",
            ".gv-view-switch .gv-view-toggle",
            ".gv-view-switch .gv-view-toggle:selected",
            ".gv-list-head",
            ".gv-count",
            // P3 时间线轨道与节点（§6.4）
            ".gv-timeline-view",
            ".gv-timeline-line",
            ".gv-timeline-spacer",
            ".gv-timeline-dot",
            ".gv-timeline-dot.is-merge",
            ".gv-commit-cell",
            ".gv-commit-cell.muted",
            ".gv-commit-hash",
            ".gv-commit-author",
            ".gv-commit-time",
            ".gv-commit-stats",
            // P3 摘要卡（§6.4）
            ".gv-summary-card",
            ".gv-summary-subject",
            ".gv-summary-hash",
            ".gv-summary-body-box",
            ".gv-summary-overview",
            ".gv-summary-actions .button",
            // P5 详情头与分栏（§6.6）
            ".gv-commit-detail",
            ".gv-commit-nav",
            ".gv-commit-header",
            ".gv-commit-title",
            ".gv-commit-meta .label",
            ".gv-commit-body-box",
            ".gv-commit-body",
            ".gv-commit-split",
            ".gv-detail-pane",
            ".gv-panel-header",
            // P5 文件列表（§6.6）
            ".gv-file-list",
            ".gv-change-badge",
            ".gv-file-legend",
            // P5 差异区（§6.6）
            ".gv-diff-list",
            ".gv-diff-line",
            ".gv-diff-gutter",
            ".gv-diff-code",
            ".gv-diff-path",
            ".gv-diff-note",
            ".gv-diff-status");

    /** 迁移前的类名：全部必须消失，一个不剩。 */
    private static final List<String> LEGACY_CLASS_NAMES = List.of(
            "history-view", "history-split", "summary-scroll", "view-switch", "view-toggle",
            "filter-bar", "filter-label", "author-filter", "preset-selector", "preset-row",
            "preset-delete-button", "commit-table", "hash-column",
            "timeline-view", "timeline-list", "timeline-line", "timeline-spacer", "timeline-dot",
            "timeline-date", "timeline-date-cell", "timeline-commit-cell",
            "timeline-subject", "timeline-hash", "timeline-author", "timeline-stats",
            "commit-summary-view", "summary-placeholder", "summary-subject", "summary-meta",
            "summary-hash", "summary-hash-row", "summary-body-box", "summary-body", "summary-stats",
            "summary-actions",
            "commit-detail-view", "commit-detail-nav", "commit-detail-header", "commit-detail-subject",
            "commit-detail-meta", "commit-detail-body-box", "commit-detail-body", "commit-detail-split",
            "detail-card-pane", "panel-header-bar",
            "changed-files-list", "change-badge", "change-type-a", "change-type-m", "change-type-d",
            "change-type-r", "change-type-c", "change-type-t", "file-legend", "binary-badge",
            "merge-badge", "copy-hash-button", "breadcrumb-link", "parent-link",
            "diff-path-label", "merge-diff-notice", "diff-encoding-notice", "diff-status-box",
            "diff-lines-list", "diff-gutter", "diff-code-text", "diff-line-row",
            "diff-line-hunk", "diff-line-add", "diff-line-del", "diff-line-context", "diff-line-note",
            "diff-option", "diff-option-label", "diff-context-combo", "diff-fold-link");

    private static final Pattern RULE = Pattern.compile("([^{}]+)\\{([^}]*)}");
    private static final Pattern HEX_COLOR = Pattern.compile("#[0-9A-Fa-f]{3,8}");

    /** P3/P5 的规则只允许引用令牌，不允许出现 HEX 色值。 */
    private static final Pattern P3_P5_SELECTOR = Pattern.compile(
            "\\.gv-(history|filter|commit|summary|timeline|file|diff|detail|panel-header"
                    + "|copy-hash|parent-link|breadcrumb|merge-badge|binary|change-badge|list-head|count)");

    private static String css;
    /** 去掉注释后的样式表：旧类名核对只针对选择器，注释里提到旧名不算违规。 */
    private static String selectorCss;
    /** 选择器 → 规则体；同一个选择器出现在多条规则里时按出现顺序拼接。 */
    private static Map<String, String> rules;

    @BeforeAll
    static void loadStylesheet() throws IOException {
        try (InputStream stream = HistoryView.class.getResourceAsStream("gitviz.css")) {
            assertTrue(stream != null, "样式表 gitviz.css 应随主资源一起打包");
            css = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        selectorCss = css.replaceAll("(?s)/\\*.*?\\*/", "");
        rules = parseRules(selectorCss);
    }

    @Test
    void everyP3P5ComponentHasItsMigratedSelector() {
        List<String> missing = new ArrayList<>();
        for (String selector : REQUIRED_SELECTORS) {
            if (!rules.containsKey(selector)) {
                missing.add(selector);
            }
        }
        assertTrue(missing.isEmpty(), "样式表缺少 P3/P5 的目标选择器：" + missing);
    }

    @Test
    void legacyClassNamesAreGoneFromTheStylesheet() {
        List<String> remaining = new ArrayList<>();
        for (String legacy : LEGACY_CLASS_NAMES) {
            // 类名边界用 \b 之外的判断：后面不能再跟 - 或字母，否则 .timeline-dot 会误配 .timeline-dotty
            if (Pattern.compile("\\." + Pattern.quote(legacy) + "(?![-\\w])").matcher(selectorCss).find()) {
                remaining.add("." + legacy);
            }
        }
        assertTrue(remaining.isEmpty(), "旧类名仍在样式表中：" + remaining);
    }

    @Test
    void changedFileBadgesCarryTheirOwnSemanticColour() {
        assertTrue(body(".gv-change-badge.is-add").contains("-gv-addition"), "A 徽章用新增族");
        assertTrue(body(".gv-change-badge.is-del").contains("-gv-deletion"), "D 徽章用删除族");
        assertTrue(body(".gv-change-badge.is-modify").contains("-gv-warning"), "M 徽章改用警告族（§6.6）");
        assertTrue(body(".gv-change-badge.is-info").contains("-gv-info"), "R/C/T 徽章留信息族");
        assertFalse(body(".gv-change-badge.is-modify").contains("-gv-info"),
                "M 不能再与 R/C/T 共用信息族");
    }

    @Test
    void diffLineStatesUseTheThreeStateTokens() {
        assertTrue(body(".gv-diff-list .list-cell.gv-diff-line.is-add").contains("-gv-add-bg"),
                "新增行底色用 -gv-add-bg");
        assertTrue(body(".gv-diff-list .list-cell.gv-diff-line.is-del").contains("-gv-del-bg"),
                "删除行底色用 -gv-del-bg");
        assertTrue(body(".gv-diff-list .list-cell.gv-diff-line.is-hunk").contains("-gv-info-bg"),
                "区块头底色用 -gv-info-bg");
    }

    /**
     * 选中行用"选中的提交行"令牌（§2 表：`-gv-accent-soft`），不是提示条的 `-gv-info-bg`。
     * 两者当前都映射 `primary-container`，看着一模一样；一旦只调其中一个，语义错用就会暴露成视觉错位。
     */
    @Test
    void selectedRowsUseTheSelectionTokenNotTheBannerToken() {
        for (String selector : List.of(
                ".gv-commit-list .table-row-cell:filled:selected",
                ".gv-timeline-list .list-cell:filled:selected",
                ".gv-file-list .list-cell:filled:selected")) {
            assertTrue(body(selector).contains("-gv-accent-soft"),
                    selector + " 应按 §2 用选中的提交行令牌 -gv-accent-soft");
            assertFalse(body(selector).contains("-gv-info-bg"),
                    selector + " 的 -gv-info-bg 是提示条令牌，不能拿来当选中底色");
        }
    }

    /** 时间线圆点是正圆：§4.3 只允许 0/4/8/12/16/24/9999，此前遗留的 6 已收敛。 */
    @Test
    void timelineDotIsACircleNotARoundedSquare() {
        assertTrue(body(".gv-timeline-dot").contains("-fx-background-radius: 9999"),
                "圆点用 9999，任意尺寸下都是正圆");
        assertTrue(body(".gv-timeline-dot").contains("-fx-border-radius: 9999"),
                "空心节点（.is-merge）的描边也要跟着圆");
    }

    /** 圆角只能落在 §4.3 的六档与胶囊上（`6`、`5`、`10` 这类散值此前在 P3/P5 里出现过）。 */
    @Test
    void p3P5RadiiStayOnTheSixStepScale() {
        Set<String> allowed = Set.of("0", "4", "8", "12", "16", "24", "9999");
        List<String> offenders = new ArrayList<>();
        for (Map.Entry<String, String> rule : rules.entrySet()) {
            if (!P3_P5_SELECTOR.matcher(rule.getKey()).find()) {
                continue;
            }
            Matcher radii = Pattern.compile("-(?:fx-background|fx-border)-radius:\\s*([^;]+);")
                    .matcher(rule.getValue());
            while (radii.find()) {
                for (String token : radii.group(1).trim().split("\\s+")) {
                    if (!allowed.contains(token)) {
                        offenders.add(rule.getKey() + " → " + token);
                    }
                }
            }
        }
        assertTrue(offenders.isEmpty(), "圆角超出 §4.3 的六档 + 胶囊：" + offenders);
    }

    /**
     * 间距只能落在 §4.2 的四档网格上。`1` / `2` 是 §4.2 末条明确豁免的线宽与行高控制值
     * （差异行的 1px 上下内边距、分隔条的 2px、徽章的 1～2px 内侧微调），其余一律 4 的倍数。
     */
    @Test
    void p3P5PaddingsStayOnTheFourPxGrid() {
        Set<String> allowed = Set.of("0", "1", "2", "4", "8", "12", "16", "20", "24");
        List<String> offenders = new ArrayList<>();
        for (Map.Entry<String, String> rule : rules.entrySet()) {
            if (!P3_P5_SELECTOR.matcher(rule.getKey()).find()) {
                continue;
            }
            Matcher paddings = Pattern.compile("-fx-(?:padding|spacing):\\s*([^;]+);").matcher(rule.getValue());
            while (paddings.find()) {
                for (String token : paddings.group(1).trim().split("\\s+")) {
                    if (!allowed.contains(token)) {
                        offenders.add(rule.getKey() + " → " + token);
                    }
                }
            }
        }
        assertTrue(offenders.isEmpty(), "内边距/间距出现 4px 网格外的取值：" + offenders);
    }

    @Test
    void p3P5RulesNeverHardcodeColour() {
        List<String> offenders = new ArrayList<>();
        for (Map.Entry<String, String> rule : rules.entrySet()) {
            if (!P3_P5_SELECTOR.matcher(rule.getKey()).find()) {
                continue;
            }
            Matcher hex = HEX_COLOR.matcher(rule.getValue());
            if (hex.find()) {
                offenders.add(rule.getKey() + " → " + hex.group());
            }
        }
        assertTrue(offenders.isEmpty(), "P3/P5 规则出现了硬编码色值：" + offenders);
    }

    /**
     * 虚拟化列表红线（§5.2）：行规则里不允许出现阴影与动效。
     *
     * <p>提交列表与差异区都是 `TableView` / `ListView`，滚动时只有可见行参与渲染；给行加
     * dropshadow 或动画会让每帧多一次离屏绘制，万级提交就直接掉帧。
     */
    @Test
    void virtualisedRowRulesCarryNoShadowOrAnimation() {
        List<String> offenders = new ArrayList<>();
        for (Map.Entry<String, String> rule : rules.entrySet()) {
            String selector = rule.getKey();
            boolean isRow = selector.contains("-cell") || selector.contains("table-row-cell");
            if (!isRow) {
                continue;
            }
            if (rule.getValue().contains("-fx-effect")) {
                offenders.add(selector + " 使用了阴影");
            }
            if (rule.getValue().contains("-fx-transition") || rule.getValue().contains("animation")) {
                offenders.add(selector + " 使用了动效");
            }
        }
        assertTrue(offenders.isEmpty(), "虚拟化行内不允许阴影或动效：" + offenders);
    }

    @Test
    void fontSizeRemainsRelativeEverywhereButTheRootNode() {
        Matcher matcher = Pattern.compile("font-size:\\s*[0-9.]+px").matcher(css);
        List<String> hits = new ArrayList<>();
        while (matcher.find()) {
            hits.add(matcher.group());
        }
        assertTrue(hits.size() == 1, "只有 .root 允许 px 字号（§4.1），实际：" + hits);
    }

    private static String body(String selector) {
        String found = rules.get(selector);
        assertTrue(found != null, "样式表缺少选择器 " + selector);
        return found;
    }

    /** 把样式表拆成"选择器 → 规则体"；逗号分隔的选择器各自登记，值一致。 */
    private static Map<String, String> parseRules(String stylesheet) {
        Map<String, String> parsed = new LinkedHashMap<>();
        Matcher matcher = RULE.matcher(stylesheet);
        while (matcher.find()) {
            String body = matcher.group(2);
            for (String selector : matcher.group(1).split(",")) {
                String key = selector.trim().replaceAll("\\s+", " ");
                // @font-face 之类的 at-rule 不参与契约核对
                if (key.isEmpty() || key.startsWith("@")) {
                    continue;
                }
                parsed.merge(key, body, (left, right) -> left + "\n" + right);
            }
        }
        return parsed;
    }
}
