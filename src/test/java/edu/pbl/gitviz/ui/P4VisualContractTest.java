package edu.pbl.gitviz.ui;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * P4 贡献统计页的样式类契约（{@code ui-design-spec.md} §6.5、§6.1、§4）。
 *
 * <p>类名迁移是一次性动作："先加新类、再删旧类"。这里把结果钉住：规格里列出的 {@code .gv-*}
 * 选择器必须存在，旧 {@code .stats-*} 必须从样式表**和** {@code StatsView} 里同时消失——
 * JavaFX 遇到不存在的类名不报错，只是看起来"没生效"，留下半套旧名就是静默失效。
 *
 * <p>颜色只允许引用 {@code -gv-*} / {@code -md-sys-color-*} 令牌（ui-design-spec.md §4.4）：P4 的规则里出现
 * {@code #HEX} 即视为硬编码，与 Java 里写内联色值同等违规。
 */
class P4VisualContractTest {

    /** 规格 ui-design-spec.md §6.5 的目标类与它们承担的子部件选择器。 */
    private static final List<String> REQUIRED_SELECTORS = List.of(
            // 页面骨架与范围条（ui-design-spec.md §6.5）
            ".gv-stats-scroll",
            ".gv-stats-view",
            ".gv-scope-badge",
            ".gv-scope-text",
            ".gv-scope-hint",
            ".gv-scope-action",
            // KPI 卡片（ui-design-spec.md §6.5）
            ".gv-kpi-card",
            ".gv-kpi-title",
            ".gv-kpi-value",
            ".gv-kpi-sub",
            // 粒度分段控件（ui-design-spec.md §6.5，不是统计范围切换，见 ui-design-spec.md §8.1）
            ".gv-btn-group",
            ".gv-btn-group .toggle-button",
            ".gv-btn-group .toggle-button:selected",
            // 图表（ui-design-spec.md §6.5）
            ".gv-chart .chart-plot-background",
            ".gv-chart-subtitle",
            ".gv-bar-chart .default-color0.chart-bar",
            ".gv-bar-chart .default-color0.chart-bar.gv-bar-other",
            ".gv-line-chart .default-color0.chart-series-line",
            ".gv-bar-value",
            ".gv-legend-swatch",
            ".gv-legend-swatch.is-add",
            ".gv-legend-swatch.is-del",
            ".gv-legend-label",
            // 堆叠条形图（ui-design-spec.md §6.5）
            ".gv-stacked-scroll",
            ".gv-stacked-list",
            ".gv-stacked-row",
            ".gv-stacked-author",
            ".gv-stacked-add",
            ".gv-stacked-del",
            ".gv-stacked-left",
            ".gv-stacked-right",
            ".gv-stacked-solo",
            ".gv-stacked-total",
            // 作者明细表（ui-design-spec.md §6.5）
            ".gv-author-table",
            ".gv-num",
            // 空状态、页脚与下钻（ui-design-spec.md §6.5）
            ".gv-empty-card",
            ".gv-stats-footer",
            ".gv-disclaimer",
            ".gv-help-button",
            ".gv-clickable");

    /** 迁移前的类名：样式表里一个都不能剩。 */
    private static final List<String> LEGACY_CLASS_NAMES = List.of(
            "stats-scroll", "stats-view", "stats-card", "stats-scope-card", "stats-scope-badge",
            "stats-scope-text", "stats-scope-hint", "stats-overview-card", "stats-card-title",
            "stats-card-value", "stats-card-sub", "stats-chart-subtitle", "stats-granularity-bar",
            "stats-granularity-button", "stats-bar-chart", "stats-line-chart", "stats-bar-other",
            "stats-bar-value", "stats-empty-card", "stats-footer", "stats-disclaimer",
            "stats-help-button", "stats-legend-swatch", "stats-legend-add", "stats-legend-del",
            "stats-legend-label", "stats-stacked-scroll", "stats-stacked-list", "stats-stacked-row",
            "stats-stacked-author", "stats-stacked-add", "stats-stacked-del", "stats-stacked-left",
            "stats-stacked-right", "stats-stacked-solo", "stats-stacked-total", "stats-author-table",
            "stats-table-num", "stats-edit-filters", "stats-clickable-bar", "stats-stacked-clickable");

    private static final Path STATS_VIEW_SOURCE =
            Path.of("src", "main", "java", "edu", "pbl", "gitviz", "ui", "StatsView.java");

    private static final Pattern RULE = Pattern.compile("([^{}]+)\\{([^}]*)}");
    private static final Pattern HEX_COLOR = Pattern.compile("#[0-9A-Fa-f]{3,8}");

    /** P4 的规则只允许引用令牌，不允许出现 HEX 色值。 */
    private static final Pattern P4_SELECTOR = Pattern.compile(
            "\\.gv-(stats|scope|kpi|btn-group|chart|bar|line|legend|stacked|author-table|num"
                    + "|empty-card|disclaimer|help-button|clickable)");

    private static String css;
    /** 去掉注释后的样式表：旧类名核对只针对选择器，注释里提到旧名不算违规。 */
    private static String selectorCss;
    /** 选择器 → 规则体；同一个选择器出现在多条规则里时按出现顺序拼接。 */
    private static Map<String, String> rules;

    @BeforeAll
    static void loadStylesheet() throws IOException {
        try (InputStream stream = StatsView.class.getResourceAsStream("gitviz.css")) {
            assertTrue(stream != null, "样式表 gitviz.css 应随主资源一起打包");
            css = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        selectorCss = css.replaceAll("(?s)/\\*.*?\\*/", "");
        rules = parseRules(selectorCss);
    }

    @Test
    void everyP4ComponentHasItsMigratedSelector() {
        List<String> missing = new ArrayList<>();
        for (String selector : REQUIRED_SELECTORS) {
            if (!rules.containsKey(selector)) {
                missing.add(selector);
            }
        }
        assertTrue(missing.isEmpty(), "样式表缺少 P4 的目标选择器：" + missing);
    }

    @Test
    void legacyClassNamesAreGoneFromTheStylesheet() {
        List<String> remaining = new ArrayList<>();
        for (String legacy : LEGACY_CLASS_NAMES) {
            // 类名边界：后面不能再跟 - 或字母，否则 .stats-card 会误配 .stats-card-title
            if (Pattern.compile("\\." + Pattern.quote(legacy) + "(?![-\\w])").matcher(selectorCss).find()) {
                remaining.add("." + legacy);
            }
        }
        assertTrue(remaining.isEmpty(), "旧类名仍在样式表中：" + remaining);
    }

    /**
     * Java 侧同样不能留旧类名：CSS 里删了、代码里还挂着，控件就悄悄失去样式。
     * 直接扫源码里的字符串字面量，比运行时反射更早失败、也更容易定位。
     */
    @Test
    void legacyClassNamesAreGoneFromStatsViewSource() throws IOException {
        assertTrue(Files.exists(STATS_VIEW_SOURCE),
                "找不到 StatsView 源码（测试以项目根为工作目录）：" + STATS_VIEW_SOURCE.toAbsolutePath());
        String source = Files.readString(STATS_VIEW_SOURCE, StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("\"(stats-[a-z-]+)\"").matcher(source);
        List<String> remaining = new ArrayList<>();
        while (matcher.find()) {
            remaining.add(matcher.group(1));
        }
        assertTrue(remaining.isEmpty(), "StatsView 仍在挂旧样式类：" + remaining);
    }

    /** 数字列用等宽字体并右对齐，便于纵向扫视比较同一列的量级（ui-design-spec.md §6.5）。 */
    @Test
    void numericColumnsAreMonospacedAndRightAligned() {
        String body = body(".gv-num");
        assertTrue(body.contains("monospace"), "数字列应使用等宽字体栈");
        assertTrue(body.contains("-fx-alignment: center-right"), "数字列应右对齐");
        assertFalse(body(".gv-author-table .table-cell").contains("-fx-alignment"),
                "文字列保持 modena 默认左对齐即可，不要在通用单元格上写 alignment，"
                        + "否则 specificity 更高的它会盖掉 .gv-num 的右对齐");
    }

    @Test
    void addAndDeleteKeepTheirSemanticColours() {
        assertTrue(body(".gv-legend-swatch.is-add").contains("-gv-addition"), "图例新增块用新增色");
        assertTrue(body(".gv-legend-swatch.is-del").contains("-gv-deletion"), "图例删除块用删除色");
        assertTrue(body(".gv-stacked-add").contains("-gv-addition"), "堆叠条新增段用新增色");
        assertTrue(body(".gv-stacked-del").contains("-gv-deletion"), "堆叠条删除段用删除色");
    }

    /**
     * 作者表选中行用"选中的提交行"令牌（ui-design-spec.md §2 里的 {@code -gv-accent-soft}），
     * 不是 {@code primary} 实底：实底下增删数字要翻成白字，语义色会丢失。
     */
    @Test
    void selectedRowsUseTheSelectionTokenNotASolidPrimary() {
        String body = body(".gv-author-table .table-row-cell:filled:selected");
        assertTrue(body.contains("-gv-accent-soft"), "选中行底色应为 -gv-accent-soft");
        assertFalse(rules.containsKey(".gv-author-table .table-row-cell:filled:selected .additions"),
                "选中行不再把增删数字翻成 on-accent 白字");
    }

    /**
     * 作者表的数字列同时挂着 {@code .additions} / {@code .deletions}（各 (0,1,0)）。
     * 一旦在 {@code .gv-author-table .table-cell}（(0,2,0)）或选中行的后代选择器上写
     * {@code -fx-text-fill}，特异性就会把增删语义色整列压成正文色——这正是"看起来生效、
     * 实际丢语义"的一类毛病，用规则本体而不是截图来钉。
     */
    @Test
    void authorTableCellRulesDoNotSwallowTheSemanticColours() {
        String cell = body(".gv-author-table .table-cell");
        assertFalse(cell.contains("-fx-text-fill"),
                "通用单元格规则不能写 -fx-text-fill，否则压掉 .additions / .deletions 的语义色");
        assertFalse(rules.containsKey(".gv-author-table .table-row-cell:filled:selected .table-cell"),
                "选中行不需要再刷文字色：底色是 -gv-accent-soft 浅底，文字沿用默认色，增删保留语义色");
    }

    /**
     * 粒度分段控件的 hover / pressed / focused / disabled 状态层：全局对应的
     * `.toggle-button:...` 规则与本页的 `.gv-btn-group .toggle-button` 同权重但出现更早，
     * 不显式补规则就会被单层底色/文字色整条盖掉（ui-design-spec.md §4.5）。
     * 顺序：`:selected` 排在 hover / pressed 之后，同权重下选中底色优先；`:focused` / `:disabled`
     * 排在 `:selected` 之后，聚焦焦点环与禁用置灰不会被选中态压掉。
     */
    @Test
    void segmentedControlKeepsItsStateLayersAndSelectionPriority() {
        String hover = body(".gv-btn-group .toggle-button:hover");
        assertTrue(hover.contains("-gv-surface") && hover.contains("-md-sys-color-state-hover"),
                "悬停要保留两层背景：底色在下、8% 状态层在上");
        String pressed = body(".gv-btn-group .toggle-button:pressed");
        assertTrue(pressed.contains("-gv-surface") && pressed.contains("-md-sys-color-state-pressed"),
                "按下要保留两层背景：底色在下、10% 状态层在上");
        String focused = body(".gv-btn-group .toggle-button:focused");
        assertTrue(focused.contains("-gv-surface") && focused.contains("-md-sys-color-state-focus")
                        && focused.contains("-fx-focus-color") && focused.contains("-fx-background-insets"),
                "聚焦要保留多层焦点环背景，并在最上层追加 10% 状态叠加");
        String disabled = body(".gv-btn-group .toggle-button:disabled");
        assertTrue(disabled.contains("-gv-surface") && disabled.contains("-md-sys-color-state-disabled-container")
                        && disabled.contains("-md-sys-color-state-disabled-text"),
                "禁用态要同时置灰容器（12%）与文字（38%），不能看起来仍可点");
        int hoverAt = selectorCss.indexOf(".gv-btn-group .toggle-button:hover");
        int pressedAt = selectorCss.indexOf(".gv-btn-group .toggle-button:pressed");
        int selectedAt = selectorCss.indexOf(".gv-btn-group .toggle-button:selected");
        int focusedAt = selectorCss.indexOf(".gv-btn-group .toggle-button:focused");
        int disabledAt = selectorCss.indexOf(".gv-btn-group .toggle-button:disabled");
        assertTrue(hoverAt >= 0 && pressedAt >= 0 && selectedAt >= 0 && focusedAt >= 0 && disabledAt >= 0,
                "五个状态规则都应存在于样式表");
        assertTrue(selectedAt > hoverAt && selectedAt > pressedAt,
                "`:selected` 要写在 hover / pressed 之后，选中态的底色才不会被状态层盖掉");
        assertTrue(focusedAt > selectedAt && disabledAt > selectedAt,
                "`:focused` / `:disabled` 要写在 `:selected` 之后，焦点环与禁用置灰才不会被选中态盖掉");
    }

    /**
     * 圆角只能落在 ui-design-spec.md §4.3 的六档与胶囊上；`:focused` 焦点环沿用 modena 的
     * 多层背景构造（ui-design-spec.md §9 自检清单），其几何圆角不参与收敛判定。
     */
    @Test
    void p4RadiiStayOnTheSixStepScale() {
        Set<String> allowed = Set.of("0", "4", "8", "12", "16", "24", "9999");
        assertTrue(radiusOffenders(allowed).isEmpty(),
                "圆角超出 ui-design-spec.md §4.3 的六档 + 胶囊：" + radiusOffenders(allowed));
    }

    /**
     * 间距落在 ui-design-spec.md §4.2 的 4px 网格上。`0` / `1` / `2` 是线宽与行高控制值，
     * 在 P4 里只剩图例色块等固定尺寸，不参与网格判定。
     */
    @Test
    void p4PaddingsStayOnTheFourPxGrid() {
        Set<String> allowed = Set.of("0", "1", "2", "4", "8", "12", "16", "20", "24");
        List<String> offenders = new ArrayList<>();
        for (Map.Entry<String, String> rule : rules.entrySet()) {
            if (!P4_SELECTOR.matcher(rule.getKey()).find()) {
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
    void p4RulesNeverHardcodeColour() {
        List<String> offenders = new ArrayList<>();
        for (Map.Entry<String, String> rule : rules.entrySet()) {
            if (!P4_SELECTOR.matcher(rule.getKey()).find()) {
                continue;
            }
            Matcher hex = HEX_COLOR.matcher(rule.getValue());
            if (hex.find()) {
                offenders.add(rule.getKey() + " → " + hex.group());
            }
        }
        assertTrue(offenders.isEmpty(), "P4 规则出现了硬编码色值：" + offenders);
    }

    /**
     * 虚拟化列表红线（ui-design-spec.md §5.2）：作者表是 {@code TableView}，滚动时只有可见行参与渲染；
     * 给行加阴影或动效会让每帧多一次离屏绘制。
     */
    @Test
    void virtualisedRowRulesCarryNoShadowOrAnimation() {
        List<String> offenders = new ArrayList<>();
        for (Map.Entry<String, String> rule : rules.entrySet()) {
            String selector = rule.getKey();
            if (!selector.contains("-cell") && !selector.contains("table-row-cell")) {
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

    /**
     * 下钻钩子三处共用 `.gv-clickable`（ui-design-spec.md §6.5）：柱状图与堆叠条通过
     * {@code attachAuthorDrilldown} 挂，作者表行在 {@code rowFactory} 里挂；这里扫源码，
     * 防止表格行只靠悬停规则兜底、契约与测试都不钉。
     */
    @Test
    void authorTableRowsAttachTheSharedClickableHook() throws IOException {
        String source = Files.readString(STATS_VIEW_SOURCE, StandardCharsets.UTF_8);
        assertTrue(Pattern.compile("getStyleClass\\(\\)\\.add\\(\"gv-clickable\"\\)").matcher(source).find(),
                "作者表的行工厂应给可点击行挂 gv-clickable，与柱状图、堆叠条共用同一下钻钩子");
    }

    /**
     * 范围条只是挂在 `.gv-card` 骨架上的钩子类：内边距由 `.gv-stats-view .gv-card` 统一给。
     * 样式表里再单写 `.gv-scope-bar` 既与它重复、又因权重更低永远不生效（ui-design-spec.md §6.5）。
     */
    @Test
    void scopeBarRidesOnTheCardSkeletonWithoutADuplicateRule() throws IOException {
        assertFalse(rules.containsKey(".gv-scope-bar"),
                "`.gv-scope-bar` 不再单写规则：内边距归 `.gv-stats-view .gv-card`");
        String source = Files.readString(STATS_VIEW_SOURCE, StandardCharsets.UTF_8);
        assertTrue(source.contains("\"gv-card\", \"gv-scope-bar\""),
                "StatsView 的范围条仍应挂 .gv-card + .gv-scope-bar，作为范围条钩子");
    }

    @Test
    void fontSizeRemainsRelativeEverywhereButTheRootNode() {
        Matcher matcher = Pattern.compile("font-size:\\s*[0-9.]+px").matcher(css);
        List<String> hits = new ArrayList<>();
        while (matcher.find()) {
            hits.add(matcher.group());
        }
        assertTrue(hits.size() == 1, "只有 .root 允许 px 字号（ui-design-spec.md §4.1），实际：" + hits);
    }

    private static List<String> radiusOffenders(Set<String> allowed) {
        List<String> offenders = new ArrayList<>();
        for (Map.Entry<String, String> rule : rules.entrySet()) {
            if (!P4_SELECTOR.matcher(rule.getKey()).find() || rule.getKey().contains(":focused")) {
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
        return offenders;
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
                if (key.isEmpty() || key.startsWith("@")) {
                    continue;
                }
                parsed.merge(key, body, (left, right) -> left + "\n" + right);
            }
        }
        return parsed;
    }
}
