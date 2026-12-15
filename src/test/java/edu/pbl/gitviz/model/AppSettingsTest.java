package edu.pbl.gitviz.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 设置字段的默认值与约束（§3.4.2 表 9、表 10）。这些规则同时被设置页与 settings.json 加载使用。
 */
class AppSettingsTest {

    @Test
    void defaultsMatchTheDocumentedTable() {
        AppSettings settings = AppSettings.defaults();

        assertEquals(AppSettings.SCHEMA_VERSION, settings.schemaVersion());
        assertNull(settings.gitExecutable(), "默认从 PATH 查找");
        assertEquals(Theme.SYSTEM, settings.theme());
        assertEquals(StyleMode.STANDARD, settings.styleMode());
        assertEquals(ThemePalette.COBALT, settings.themePalette());
        assertEquals(14, settings.uiFontSize());
        assertEquals(DateTimeFormats.DEFAULT, settings.dateTimePattern());
        assertEquals(TimeZoneMode.COMMIT, settings.timeZoneMode());
        assertEquals(10, settings.maxRecentRepos());
        assertEquals(13, settings.diffFontSize());
        assertEquals(3, settings.diffContextLines());
        assertEquals(5000, settings.largeDiffThreshold());
        assertEquals(WindowState.defaults(), settings.window());
    }

    @Test
    void aBlankGitPathMeansLookupFromPath() {
        AppSettings settings = defaultsWith(builder -> new AppSettings(AppSettings.SCHEMA_VERSION, "   ",
                builder.theme(), builder.styleMode(), builder.themePalette(), builder.uiFontSize(),
                builder.dateTimePattern(), builder.timeZoneMode(),
                builder.maxRecentRepos(), builder.diffFontSize(), builder.diffContextLines(),
                builder.ignoreWhitespace(), builder.largeDiffThreshold(), builder.cacheEnabled(),
                builder.lastBrowseDir(), builder.window()));

        assertNull(settings.gitExecutable(), "空白字符串与 null 同义");
    }

    @Test
    void fontSizeMustStayWithinTwelveToTwenty() {
        assertNotNull(AppSettings.fontSizeProblem("11"));
        assertNull(AppSettings.fontSizeProblem("12"));
        assertNull(AppSettings.fontSizeProblem("20"));
        assertNotNull(AppSettings.fontSizeProblem("21"));
        assertNotNull(AppSettings.fontSizeProblem(""));
        assertNotNull(AppSettings.fontSizeProblem("十四"));
    }

    @Test
    void diffSettingsMustStayWithinTheDocumentedRanges() {
        assertNotNull(AppSettings.diffFontSizeProblem("9"));
        assertNull(AppSettings.diffFontSizeProblem("10"));
        assertNull(AppSettings.diffFontSizeProblem("24"));
        assertNotNull(AppSettings.diffFontSizeProblem("25"));

        assertNotNull(AppSettings.diffContextLinesProblem("-1"));
        assertNull(AppSettings.diffContextLinesProblem("0"));
        assertNull(AppSettings.diffContextLinesProblem("10"));
        assertNotNull(AppSettings.diffContextLinesProblem("11"));

        assertNotNull(AppSettings.largeDiffThresholdProblem("999"));
        assertNull(AppSettings.largeDiffThresholdProblem("1000"));
        assertNull(AppSettings.largeDiffThresholdProblem("50000"));
        assertNotNull(AppSettings.largeDiffThresholdProblem("50001"));
        assertNotNull(AppSettings.largeDiffThresholdProblem("五千"));
    }

    @Test
    void theConstructorRejectsDiffValuesOutsideTheTable() {
        AppSettings defaults = AppSettings.defaults();

        assertThrows(IllegalArgumentException.class, () -> new AppSettings(AppSettings.SCHEMA_VERSION, null,
                defaults.theme(), defaults.styleMode(), defaults.themePalette(), defaults.uiFontSize(),
                defaults.dateTimePattern(), defaults.timeZoneMode(),
                defaults.maxRecentRepos(), 9, defaults.diffContextLines(), defaults.ignoreWhitespace(),
                defaults.largeDiffThreshold(), defaults.cacheEnabled(), null, defaults.window()));
        assertThrows(IllegalArgumentException.class, () -> new AppSettings(AppSettings.SCHEMA_VERSION, null,
                defaults.theme(), defaults.styleMode(), defaults.themePalette(), defaults.uiFontSize(),
                defaults.dateTimePattern(), defaults.timeZoneMode(),
                defaults.maxRecentRepos(), defaults.diffFontSize(), 11, defaults.ignoreWhitespace(),
                defaults.largeDiffThreshold(), defaults.cacheEnabled(), null, defaults.window()));
        assertThrows(IllegalArgumentException.class, () -> new AppSettings(AppSettings.SCHEMA_VERSION, null,
                defaults.theme(), defaults.styleMode(), defaults.themePalette(), defaults.uiFontSize(),
                defaults.dateTimePattern(), defaults.timeZoneMode(),
                defaults.maxRecentRepos(), defaults.diffFontSize(), defaults.diffContextLines(),
                defaults.ignoreWhitespace(), 999, defaults.cacheEnabled(), null, defaults.window()));
    }

    @Test
    void diffOptionsComeFromTheSettings() {
        AppSettings settings = new AppSettings(AppSettings.SCHEMA_VERSION, null, Theme.SYSTEM, StyleMode.STANDARD,
                ThemePalette.COBALT, 14, DateTimeFormats.DEFAULT, TimeZoneMode.COMMIT, 10, 20, 8, true, 20000, true, null,
                WindowState.defaults());

        DiffOptions options = settings.diffOptions();

        assertTrue(options.ignoreWhitespace(), "默认忽略空白来自设置");
        assertEquals(8, options.contextLines());
    }

    @Test
    void theDiffFontSizeScalesWithTheInterfaceFontSize() {
        assertEquals(13, AppSettings.effectiveDiffFontSize(13, 14), "默认字号下与原 CSS 的 0.929em 一致");
        assertEquals(11, AppSettings.effectiveDiffFontSize(13, 12), "界面字号调小时差异区等比缩小");
        assertEquals(19, AppSettings.effectiveDiffFontSize(13, 20), "界面字号放大时差异区等比放大");
        assertEquals(34, AppSettings.effectiveDiffFontSize(24, 20), "两个设置都取最大也不会被截断");
        assertEquals(9, AppSettings.effectiveDiffFontSize(10, 12), "最小值按四舍五入缩放");

        assertThrows(IllegalArgumentException.class, () -> AppSettings.effectiveDiffFontSize(9, 14));
        assertThrows(IllegalArgumentException.class, () -> AppSettings.effectiveDiffFontSize(13, 21));
    }

    @Test
    void maxRecentReposMustStayWithinOneToThirty() {
        assertNotNull(AppSettings.maxRecentProblem("0"));
        assertNull(AppSettings.maxRecentProblem("1"));
        assertNull(AppSettings.maxRecentProblem("30"));
        assertNotNull(AppSettings.maxRecentProblem("31"));
        assertNotNull(AppSettings.maxRecentProblem("2.5"));
    }

    @Test
    void dateTimePatternMustComeFromThePresetList() {
        assertNull(DateTimeFormats.problem(DateTimeFormats.DEFAULT));
        assertNotNull(DateTimeFormats.problem("yyyy-MM-dd'T'HH:mm"));
        assertNotNull(DateTimeFormats.problem(""));
    }

    @Test
    void theConstructorRejectsValuesOutsideTheTable() {
        assertThrows(IllegalArgumentException.class, () -> defaultsWith(builder -> new AppSettings(
                AppSettings.SCHEMA_VERSION, null, builder.theme(), builder.styleMode(), builder.themePalette(), 11,
                builder.dateTimePattern(),
                builder.timeZoneMode(), builder.maxRecentRepos(), builder.diffFontSize(),
                builder.diffContextLines(), builder.ignoreWhitespace(), builder.largeDiffThreshold(),
                builder.cacheEnabled(), builder.lastBrowseDir(), builder.window())));
        assertThrows(IllegalArgumentException.class, () -> defaultsWith(builder -> new AppSettings(
                AppSettings.SCHEMA_VERSION, null, builder.theme(), builder.styleMode(), builder.themePalette(),
                builder.uiFontSize(), "HH:mm",
                builder.timeZoneMode(), builder.maxRecentRepos(), builder.diffFontSize(),
                builder.diffContextLines(), builder.ignoreWhitespace(), builder.largeDiffThreshold(),
                builder.cacheEnabled(), builder.lastBrowseDir(), builder.window())));
    }

    @Test
    void windowSplitMustStayWithinTheDocumentedRange() {
        assertThrows(IllegalArgumentException.class, () -> new WindowState(null, null, 1280, 800, false, 0.29));
        assertEquals(0.3, new WindowState(null, null, 1280, 800, false, 0.3).historySplit());
        assertEquals(0.8, new WindowState(null, null, 1280, 800, false, 0.8).historySplit());
        assertThrows(IllegalArgumentException.class, () -> new WindowState(null, null, 1280, 800, false, 0.81));
    }

    @Test
    void changingTheWindowKeepsEveryOtherField() {
        AppSettings settings = AppSettings.defaults();
        WindowState window = new WindowState(10.0, 20.0, 1000, 700, true, 0.5);

        AppSettings changed = settings.withWindow(window);

        assertEquals(window, changed.window());
        assertEquals(settings.uiFontSize(), changed.uiFontSize());
        assertEquals(settings.theme(), changed.theme());
        assertEquals(settings.maxRecentRepos(), changed.maxRecentRepos());
    }

    @Test
    void restoringDefaultsKeepsWindowAndLastBrowseDirectory() {
        AppSettings settings = new AppSettings(AppSettings.SCHEMA_VERSION, "C:\\git.exe", Theme.DARK,
                StyleMode.EXPRESSIVE, ThemePalette.PINE, 18,
                "MM-dd HH:mm", TimeZoneMode.LOCAL, 4, 20, 8, true, 20000, false,
                "D:\\pbl", new WindowState(1.0, 2.0, 1000, 700, false, 0.5));

        AppSettings restored = settings.withGeneralDefaults();

        assertEquals(Theme.SYSTEM, restored.theme());
        assertEquals(StyleMode.STANDARD, restored.styleMode());
        assertEquals(ThemePalette.COBALT, restored.themePalette());
        assertEquals(14, restored.uiFontSize());
        assertNull(restored.gitExecutable());
        assertEquals("D:\\pbl", restored.lastBrowseDir(), "窗口与浏览目录不是这个对话框里改的");
        assertEquals(settings.window(), restored.window());
    }

    @Test
    void withAppearanceReplacesOnlyThePreviewedAppearanceFields() {
        AppSettings settings = new AppSettings(AppSettings.SCHEMA_VERSION, "C:\\git.exe", Theme.LIGHT,
                StyleMode.EXPRESSIVE, ThemePalette.PINE, 18,
                "MM-dd HH:mm", TimeZoneMode.LOCAL, 4, 20, 8, true, 20000, false,
                "D:\\pbl", new WindowState(1.0, 2.0, 1000, 700, false, 0.5));

        AppSettings preview = settings.withAppearance(Theme.DARK, StyleMode.STANDARD, ThemePalette.AMBER, 16);

        assertEquals(Theme.DARK, preview.theme());
        assertEquals(StyleMode.STANDARD, preview.styleMode());
        assertEquals(ThemePalette.AMBER, preview.themePalette());
        assertEquals(16, preview.uiFontSize());
        assertEquals(settings.gitExecutable(), preview.gitExecutable(), "预览不应改其他设置");
        assertEquals(settings.window(), preview.window());
        assertEquals(settings.maxRecentRepos(), preview.maxRecentRepos());
    }

    private static AppSettings defaultsWith(java.util.function.UnaryOperator<AppSettings> change) {
        return change.apply(AppSettings.defaults());
    }
}
