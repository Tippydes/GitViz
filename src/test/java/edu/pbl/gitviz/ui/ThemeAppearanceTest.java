package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.StyleMode;
import edu.pbl.gitviz.model.ThemePalette;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 预设色板与 M3 风格类的样式契约（ui-design-spec.md §3.1、§4.3、§5.3；#66）。
 *
 * <p>不启动 JavaFX 工具包：直接读 {@code gitviz.css}，核对四套色板 × 浅/深主题的正文对比度、
 * 领域语义色不漂移，以及高表现力类真的给出了圆角与胶囊规则。
 */
class ThemeAppearanceTest {

    private static final Pattern RULE = Pattern.compile("([^{}]+)\\{([^}]*)}");
    private static final Pattern TOKEN = Pattern.compile("(-md-sys-color-[a-z-]+)\\s*:\\s*([^;]+);");
    private static final Pattern RADIUS = Pattern.compile(
            "-(?:fx-background|fx-border)-radius\\s*:\\s*([^;]+);");

    private static String selectorCss;
    private static Map<String, String> rules;

    @BeforeAll
    static void loadStylesheet() throws IOException {
        String css;
        try (InputStream stream = HistoryView.class.getResourceAsStream("gitviz.css")) {
            assertTrue(stream != null, "样式表 gitviz.css 应随主资源一起打包");
            css = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        selectorCss = css.replaceAll("(?s)/\\*.*?\\*/", "");
        rules = parseRules(selectorCss);
    }

    @Test
    void appearanceMapsEveryEnumValueToItsStylesheetClass() {
        assertEquals("gv-m3-standard", Appearance.styleClass(StyleMode.STANDARD));
        assertEquals("gv-m3-expressive", Appearance.styleClass(StyleMode.EXPRESSIVE));

        for (ThemePalette palette : ThemePalette.values()) {
            String cssClass = Appearance.paletteClass(palette);
            assertTrue(rules.containsKey(".root." + cssClass),
                    "浅色色板缺少选择器 .root." + cssClass);
            assertTrue(rules.containsKey(".root.dark." + cssClass),
                    "深色色板缺少选择器 .root.dark." + cssClass);
        }
        assertFalse(rules.keySet().stream().anyMatch(selector -> selector.startsWith(".root.gv-m3-standard")),
                "标准模式直接沿用 §4.3 基线，不再重复声明圆角");
        assertTrue(selectorCss.contains(".gv-m3-expressive"), "必须提供高表现力风格类");
    }

    @Test
    void everyPaletteAndThemeMeetsWcagAaForTextPairs() {
        List<String> failures = new ArrayList<>();
        for (ThemePalette palette : ThemePalette.values()) {
            for (boolean dark : List.of(false, true)) {
                Map<String, String> tokens = effectiveTokens(palette, dark);
                List<String> surfaces = List.of("surface", "surface-container-lowest",
                        "surface-container-low", "surface-container", "surface-container-high",
                        "surface-container-highest");
                for (String fg : List.of("on-surface", "on-surface-variant")) {
                    for (String bg : surfaces) {
                        assertContrast(tokens, fg, bg, 4.5, palette, dark, failures);
                    }
                }
                // 差异区行号用弱化档，最常落在画布与卡片上
                for (String bg : List.of("surface", "surface-container-lowest")) {
                    assertContrast(tokens, "on-surface-variant-muted", bg, 4.5, palette, dark, failures);
                }
                for (String bg : List.of("surface", "surface-container-lowest",
                        "surface-container-low", "surface-container")) {
                    assertContrast(tokens, "primary", bg, 4.5, palette, dark, failures);
                }
                // 非默认色板收得更严：弱化文字与 primary 在 6 级表面上都满足 AA
                if (palette != ThemePalette.COBALT) {
                    for (String fg : List.of("on-surface-variant-muted", "primary")) {
                        for (String bg : surfaces) {
                            assertContrast(tokens, fg, bg, 4.5, palette, dark, failures);
                        }
                    }
                }
                assertContrast(tokens, "on-primary", "primary", 4.5, palette, dark, failures);
                assertContrast(tokens, "on-primary-container", "primary-container", 4.5, palette, dark, failures);
                assertContrast(tokens, "primary-strong", "primary-container", 4.5, palette, dark, failures);
            }
        }
        assertTrue(failures.isEmpty(), "颜色对比度低于 WCAG AA 4.5:1：" + failures);
    }

    @Test
    void semanticColorsStayGreenRedAmberUnderEveryPalette() {
        for (ThemePalette palette : ThemePalette.values()) {
            for (boolean dark : List.of(false, true)) {
                Map<String, String> base = baseTokens(dark);
                Map<String, String> tokens = effectiveTokens(palette, dark);
                for (String role : List.of("addition", "addition-container", "deletion",
                        "deletion-container", "warning", "warning-container")) {
                    assertEquals(base.get(role), tokens.get(role),
                            palette + (dark ? " 深色" : " 浅色") + " 不能改动语义色 " + role);
                }
                // 主色不能与警告语义色相同（琥珀暖阳避免与 #B45309 撞色）
                assertNotEquals(tokens.get("warning"), tokens.get("primary"),
                        palette + (dark ? " 深色" : " 浅色") + " 主色不能与警告语义色同值");
                // 非文本语义色（增删数字、图表、徽章）至少达到 WCAG AA 图形 3:1
                for (String role : List.of("addition", "deletion", "warning")) {
                    List<String> failures = new ArrayList<>();
                    assertContrast(tokens, role, "surface-container-lowest", 3.0, palette, dark, failures);
                    assertTrue(failures.isEmpty(), String.join("; ", failures));
                }
            }
        }
    }

    @Test
    void expressiveModeUsesCapsuleButtonsAndLargerRadiiWhileKeepingCodeSquare() {
        List<String> expressiveSelectors = rules.keySet().stream()
                .filter(selector -> selector.startsWith(".root.gv-m3-expressive "))
                .toList();
        assertFalse(expressiveSelectors.isEmpty(), "高表现力类应有形状覆写规则");
        assertTrue(radiiOf(".root.gv-m3-expressive .button:default").contains("9999"),
                "高表现力下主按钮应为全圆角胶囊");
        assertTrue(radiiOf(".root.gv-m3-expressive .bookmark-tag-filter").contains("9999"),
                "高表现力下筛选胶囊应为全圆角胶囊");
        assertTrue(radiiOf(".root.gv-m3-expressive .git-pill").contains("9999"),
                "高表现力下状态胶囊应为全圆角胶囊");
        assertFalse(rules.containsKey(".root.gv-m3-expressive .button"),
                "次级按钮与图标按钮不能全部变成胶囊");
        assertTrue(radiiOf(".root.gv-m3-expressive .gv-card").contains("16"),
                "高表现力下卡片圆角应比标准的 12 放大一档");
        assertTrue(radiiOf(".root.gv-m3-expressive .gv-diff-note").contains("12"),
                "提示条圆角 8 → 12");
        assertFalse(rules.containsKey(".root.gv-m3-expressive .gv-drop-zone"),
                "拖放区基线已是 16，再放大一档会超出 2–4px 的约定，保持不参与放大");
        List<String> allowedRadii = List.of("0", "4", "8", "12", "16", "24", "9999");
        for (String selector : expressiveSelectors) {
            for (String radius : radiiOf(selector)) {
                assertTrue(allowedRadii.contains(radius),
                        selector + " 的圆角 " + radius + " 不在 §4.3 允许的档位内");
            }
        }
        assertTrue(expressiveSelectors.stream().noneMatch(selector ->
                        selector.contains(".gv-diff-line") || selector.contains(".gv-diff-code")
                                || selector.contains(".gv-commit-list") || selector.contains(".gv-file-list")),
                "高表现力不能把方正代码区也改成胶囊或大圆角");
    }

    /**
     * ComboBox 顶部的 buttonCell 本质是 {@code .combo-box > .list-cell}，modena 把其 {@code -fx-background}
     * 设为透明；若全局写无作用域的 {@code .list-cell:filled:focused}，会把整块按钮染成实心主色蓝。
     */
    @Test
    void globalListCellStateRulesStayScopedInsideListViewToProtectComboBox() {
        assertFalse(rules.containsKey(".list-cell:filled:focused"),
                "全局焦点环不能直接命中无作用域的 .list-cell:filled:focused，否则误伤 ComboBox");
        assertFalse(rules.containsKey(".list-cell:filled:hover"),
                "全局 hover 不能直接命中无作用域的 .list-cell:filled:hover，否则误伤 ComboBox");
        assertTrue(rules.containsKey(".list-view:focused .list-cell:filled:focused"),
                "列表项焦点环应限定在 .list-view:focused 内");
        assertTrue(rules.containsKey(".combo-box > .list-cell")
                        && rules.get(".combo-box > .list-cell").contains("transparent"),
                "ComboBox 的 buttonCell 必须显式保持透明底");
    }

    @Test
    void everyAuthorColorSlotMeetsWcagContrastInLightAndDark() {
        List<String> failures = new ArrayList<>();
        for (boolean dark : List.of(false, true)) {
            Map<String, String> tokens = baseTokens(dark);
            String cardRole = dark ? "surface-container" : "surface-container-lowest";
            for (String key : AuthorColors.KEYS) {
                assertContrast(tokens, "on-author-" + key + "-container", "author-" + key + "-container",
                        4.5, ThemePalette.COBALT, dark, failures);
                assertContrast(tokens, "author-" + key, cardRole,
                        3.0, ThemePalette.COBALT, dark, failures);
            }
        }
        assertTrue(failures.isEmpty(), "提交人区分色对比度未达标：" + failures);
    }

    private static void assertContrast(Map<String, String> tokens, String fgRole, String bgRole, double minimum,
                                       ThemePalette palette, boolean dark, List<String> failures) {
        String fg = tokens.get(fgRole);
        String bg = tokens.get(bgRole);
        if (fg == null || bg == null) {
            failures.add(palette + " " + fgRole + "/" + bgRole + " 缺少令牌");
            return;
        }
        double ratio = contrast(fg, bg);
        if (ratio < minimum) {
            failures.add(palette + (dark ? " 深色" : " 浅色") + " " + fgRole + "(" + fg + ")/"
                    + bgRole + "(" + bg + ") = " + String.format("%.2f", ratio) + ":1");
        }
    }

    private static Map<String, String> effectiveTokens(ThemePalette palette, boolean dark) {
        Map<String, String> tokens = new HashMap<>(baseTokens(dark));
        if (palette != ThemePalette.COBALT) {
            String key = keyOf(palette);
            String selector = dark ? ".root.dark.gv-palette-" + key : ".root.gv-palette-" + key;
            tokens.putAll(tokenMap(selector));
        }
        return tokens;
    }

    private static Map<String, String> baseTokens(boolean dark) {
        return tokenMap(dark ? ".root.dark" : ".root");
    }

    private static String keyOf(ThemePalette palette) {
        return Appearance.paletteClass(palette).substring("gv-palette-".length());
    }

    private static Map<String, String> tokenMap(String selector) {
        String body = rules.get(selector);
        assertTrue(body != null, "样式表缺少选择器 " + selector);
        Map<String, String> tokens = new HashMap<>();
        Matcher matcher = TOKEN.matcher(body);
        while (matcher.find()) {
            tokens.put(matcher.group(1).substring("-md-sys-color-".length()), matcher.group(2).trim());
        }
        return tokens;
    }

    private static List<String> radiiOf(String selector) {
        String body = rules.get(selector);
        assertTrue(body != null, "样式表缺少选择器 " + selector);
        List<String> radii = new ArrayList<>();
        Matcher matcher = RADIUS.matcher(body);
        while (matcher.find()) {
            radii.add(matcher.group(1).trim());
        }
        return radii;
    }

    private static double contrast(String first, String second) {
        double a = luminance(first);
        double b = luminance(second);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    private static double luminance(String color) {
        String hex = color.startsWith("#") ? color.substring(1) : color;
        if (hex.length() != 6) {
            throw new IllegalArgumentException("测试只解析 #RRGGBB：" + color);
        }
        double r = channel(Integer.parseInt(hex.substring(0, 2), 16));
        double g = channel(Integer.parseInt(hex.substring(2, 4), 16));
        double b = channel(Integer.parseInt(hex.substring(4, 6), 16));
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double channel(int value) {
        double s = value / 255.0;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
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
