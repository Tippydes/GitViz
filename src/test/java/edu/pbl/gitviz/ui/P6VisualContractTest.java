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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P6 书签页与 P7/P10 弹窗的样式类契约（ui-design-spec.md §6.7、§4.3）。
 *
 * <p>与 {@link P3P5VisualContractTest} 同一思路：目标 {@code .gv-*} 选择器必须存在，迁移前的旧类名
 * 必须从样式表消失；失效书签的警告态及其选中/悬停组合必须保留警告令牌，避免改名只做一半或
 * 选中态把警告色盖掉。
 */
class P6VisualContractTest {

    private static final List<String> REQUIRED_SELECTORS = List.of(
            ".gv-bookmarks-view",
            ".gv-bookmark-card",
            ".gv-bookmark-card.is-invalidated",
            ".bookmark-list .list-cell:filled:hover .gv-bookmark-card.is-invalidated",
            ".bookmark-list .list-cell:filled:selected .gv-bookmark-card.is-invalidated",
            ".gv-tag",
            ".gv-only-valid-toggle",
            ".gv-only-valid-toggle:selected",
            ".bookmark-tag-filter",
            ".gv-bookmark-dialog .dialog-title",
            ".gv-preset-dialog .dialog-title");

    /** 迁移前的 P6/P7/P10 类名：选择器中必须不再出现（子元素如 .bookmark-card-title 不算）。 */
    private static final List<String> LEGACY_CLASS_NAMES = List.of(
            "bookmarks-view", "bookmark-card", "bookmark-tag", "bookmark-dialog", "preset-dialog", "dangling");

    private static final Pattern RULE = Pattern.compile("([^{}]+)\\{([^}]*)}");
    private static final Pattern HEX_COLOR = Pattern.compile("#[0-9A-Fa-f]{3,8}");

    private static String selectorCss;
    private static Map<String, String> rules;

    @BeforeAll
    static void loadStylesheet() throws IOException {
        try (InputStream stream = HistoryView.class.getResourceAsStream("gitviz.css")) {
            assertTrue(stream != null, "样式表 gitviz.css 应随主资源一起打包");
            selectorCss = new String(stream.readAllBytes(), StandardCharsets.UTF_8)
                    .replaceAll("(?s)/\\*.*?\\*/", "");
        }
        rules = parseRules(selectorCss);
    }

    @Test
    void everyP6P7P10TargetSelectorExists() {
        List<String> missing = new ArrayList<>();
        for (String selector : REQUIRED_SELECTORS) {
            if (!rules.containsKey(selector)) {
                missing.add(selector);
            }
        }
        assertTrue(missing.isEmpty(), "样式表缺少 P6/P7/P10 的目标选择器：" + missing);
    }

    @Test
    void legacyClassNamesAreGoneFromSelectors() {
        List<String> remaining = new ArrayList<>();
        for (String legacy : LEGACY_CLASS_NAMES) {
            if (Pattern.compile("\\." + Pattern.quote(legacy) + "(?![-\\w])").matcher(selectorCss).find()) {
                remaining.add("." + legacy);
            }
        }
        assertTrue(remaining.isEmpty(), "旧类名仍在样式表中：" + remaining);
    }

    @Test
    void invalidatedCardKeepsWarningColourWhenHoveredOrSelected() {
        String invalidated = body(".gv-bookmark-card.is-invalidated");
        assertTrue(invalidated.contains("-gv-warning-bg"), "失效卡用警告容器底色");
        assertTrue(invalidated.contains("-gv-warning-border"), "失效卡用警告描边");
        assertTrue(invalidated.contains("-fx-border-style: segments"), "失效卡保留虚线边框");

        for (String selector : List.of(
                ".bookmark-list .list-cell:filled:hover .gv-bookmark-card.is-invalidated",
                ".bookmark-list .list-cell:filled:selected .gv-bookmark-card.is-invalidated")) {
            String body = body(selector);
            assertTrue(body.contains("-gv-warning-bg"), selector + " 应保留警告底色，不被正常卡状态覆盖");
            assertTrue(body.contains("-gv-warning-border"), selector + " 应保留警告描边，不被正常卡状态覆盖");
            assertFalse(body.contains("-gv-info-bg") || body.contains("-gv-accent"),
                    selector + " 不能用正常卡的选中/悬停色覆盖失效警告态");
        }
    }

    @Test
    void cardTagAndFilterPillsUseTheSpecifiedRadii() {
        assertTrue(body(".gv-bookmark-card").contains("-fx-background-radius: 12"), "书签卡属卡片档 12");
        assertTrue(body(".gv-bookmark-card").contains("-fx-border-radius: 12"), "书签卡边框圆角同为 12");
        assertTrue(body(".gv-tag").contains("-fx-background-radius: 8"), "标签胶囊属小控件档 8");
        assertTrue(body(".gv-tag").contains("-fx-border-radius: 8"), "标签胶囊边框圆角同为 8");
        for (String pill : List.of(".bookmark-tag-filter", ".gv-only-valid-toggle")) {
            assertTrue(body(pill).contains("-fx-background-radius: 9999"), pill + " 应为全胶囊 9999");
            assertTrue(body(pill).contains("-fx-border-radius: 9999"), pill + " 描边应同为全胶囊 9999");
        }
    }

    @Test
    void p6P7P10RulesNeverHardcodeColour() {
        List<String> p6Selectors = List.of(".gv-bookmark", ".gv-tag", ".gv-only-valid-toggle",
                ".bookmark-tag-filter", ".gv-dialog");
        List<String> offenders = new ArrayList<>();
        for (Map.Entry<String, String> rule : rules.entrySet()) {
            boolean inScope = p6Selectors.stream().anyMatch(rule.getKey()::contains);
            if (!inScope || rule.getKey().contains(".root.gv-m3-expressive")) {
                continue;
            }
            Matcher hex = HEX_COLOR.matcher(rule.getValue());
            if (hex.find()) {
                offenders.add(rule.getKey() + " → " + hex.group());
            }
        }
        assertTrue(offenders.isEmpty(), "P6/P7/P10 规则出现了硬编码色值：" + offenders);
    }

    private static String body(String selector) {
        String found = rules.get(selector);
        assertTrue(found != null, "样式表缺少选择器 " + selector);
        return found;
    }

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
