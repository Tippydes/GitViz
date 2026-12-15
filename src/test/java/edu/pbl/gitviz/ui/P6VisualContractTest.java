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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P6 书签页与 P7/P10 弹窗的样式类契约（ui-design-spec.md §6.7、§4.3）。
 *
 * <p>与 {@link P3P5VisualContractTest}、{@link P4VisualContractTest} 同一思路：目标 {@code .gv-*}
 * 选择器必须存在，迁移前的旧类名必须从样式表与相关 Java 源码字面量中消失（JavaFX 遇到不存在的
 * 类名不报错，只会静默失效）；失效书签的警告态及其选中/悬停组合必须保留警告令牌，避免改名只做
 * 一半或选中态把警告色盖掉。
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
            ".gv-preset-dialog .dialog-title",
            ".root.gv-m3-expressive .gv-bookmark-card");

    /** 迁移前的 P6/P7/P10 类名：选择器中必须不再出现（子元素如 .bookmark-card-title 不算）。 */
    private static final List<String> LEGACY_CLASS_NAMES = List.of(
            "bookmarks-view", "bookmark-card", "bookmark-tag", "bookmark-dialog", "preset-dialog", "dangling");

    /** 挂载 P6/P7/P10 样式类的 Java 源码：字符串字面量里也不能再出现旧类名。 */
    private static final Path UI_SOURCE_DIR = Path.of("src", "main", "java", "edu", "pbl", "gitviz", "ui");
    private static final List<Path> UI_SOURCE_FILES = List.of(
            UI_SOURCE_DIR.resolve("BookmarksView.java"),
            UI_SOURCE_DIR.resolve("BookmarkDialog.java"),
            UI_SOURCE_DIR.resolve("SavePresetDialog.java"));

    private static final Pattern RULE = Pattern.compile("([^{}]+)\\{([^}]*)}");
    private static final Pattern HEX_COLOR = Pattern.compile("#[0-9A-Fa-f]{3,8}");

    /** P6/P7/P10 及其共用弹窗规则：选择器前缀覆盖 bookmark / preset / only-valid / tag / dialog。 */
    private static final Pattern P6P7P10_SELECTOR = Pattern.compile(
            "\\.(gv-)?(bookmark|preset|only-valid|tag|dialog)");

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

    /**
     * Java 侧同样不能留旧类名：CSS 里删了、代码里还挂着，控件就悄悄失去样式。
     * 扫三个页面的字符串字面量，按空白拆成样式类 token 逐一比对（旧名作为其他类名的子串不算）。
     */
    @Test
    void legacyClassNamesAreGoneFromUiSources() throws IOException {
        List<String> remaining = new ArrayList<>();
        for (Path source : UI_SOURCE_FILES) {
            assertTrue(Files.exists(source),
                    "找不到 Java 源码（测试以项目根为工作目录）：" + source.toAbsolutePath());
            String text = Files.readString(source, StandardCharsets.UTF_8);
            Matcher literal = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(text);
            while (literal.find()) {
                for (String token : literal.group(1).trim().split("\\s+")) {
                    if (LEGACY_CLASS_NAMES.contains(token)) {
                        remaining.add(source.getFileName() + " → " + token);
                    }
                }
            }
        }
        assertTrue(remaining.isEmpty(), "Java 源码仍在挂迁移前的旧样式类：" + remaining);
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

    /** Expressive 模式整体放大一档（§5.3）：书签卡基线 12 属卡片档，放大到 16 而非留在 12。 */
    @Test
    void expressiveModeRaisesBookmarkCardToTheNextCardTier() {
        String body = body(".root.gv-m3-expressive .gv-bookmark-card");
        assertTrue(body.contains("-fx-background-radius: 16"), "Expressive 下书签卡圆角应为 16");
        assertTrue(body.contains("-fx-border-radius: 16"), "Expressive 下书签卡描边圆角应为 16");
        assertFalse(body.contains("-fx-background-radius: 12"),
                "书签卡不能同时留在 8 → 12 的二级卡片组里，会覆盖成 12");
    }

    @Test
    void p6P7P10RulesNeverHardcodeColour() {
        List<String> offenders = new ArrayList<>();
        for (Map.Entry<String, String> rule : rules.entrySet()) {
            if (!P6P7P10_SELECTOR.matcher(rule.getKey()).find()) {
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
