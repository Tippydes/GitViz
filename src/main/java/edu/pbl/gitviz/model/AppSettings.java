package edu.pbl.gitviz.model;

import java.util.Objects;

/**
 * 应用设置（§3.4.2 表 9），对应 {@code ~/.gitviz/settings.json}。
 *
 * <p>不可变值对象：设置页接收当前值的副本，用户点"保存"后构造一个新的实例，取消时直接丢弃副本，
 * 因此不需要回滚逻辑（§2.3.3）。每个字段都有默认值，文件不存在时程序照常运行（{@link #defaults()}）。
 *
 * <p>字段范围同时用于两处校验：设置页保存前（{@link #fontSizeProblem} 等）与加载文件时
 * （由 {@code persistence.SettingsStore} 逐字段回退默认值）。
 *
 * @param schemaVersion     文件格式版本，当前固定为 {@value #SCHEMA_VERSION}
 * @param gitExecutable     git 可执行文件；null 表示从 PATH 查找
 * @param theme             界面主题
 * @param styleMode         视觉风格模式
 * @param themePalette      主题色板预设
 * @param uiFontSize        界面字号，{@value #MIN_FONT_SIZE}～{@value #MAX_FONT_SIZE}
 * @param dateTimePattern   时间显示格式，必须是 {@link DateTimeFormats#PRESETS} 中的值
 * @param timeZoneMode      时间显示方式（提交者时区 / 本机时区）
 * @param maxRecentRepos    最近仓库数上限，{@value #MIN_RECENT_REPOS}～{@value #MAX_RECENT_REPOS}
 * @param diffFontSize      差异区字号，{@value #MIN_DIFF_FONT_SIZE}～{@value #MAX_DIFF_FONT_SIZE}
 * @param diffContextLines  默认上下文行数，{@value #MIN_DIFF_CONTEXT_LINES}～{@value #MAX_DIFF_CONTEXT_LINES}
 * @param ignoreWhitespace  默认忽略空白变化
 * @param largeDiffThreshold 大差异折叠阈值（行），{@value #MIN_LARGE_DIFF}～{@value #MAX_LARGE_DIFF}
 * @param cacheEnabled      是否启用分析缓存
 * @param lastBrowseDir     上次浏览的目录；null 表示没有记录
 * @param window            窗口状态
 */
public record AppSettings(
        int schemaVersion,
        String gitExecutable,
        Theme theme,
        StyleMode styleMode,
        ThemePalette themePalette,
        int uiFontSize,
        String dateTimePattern,
        TimeZoneMode timeZoneMode,
        int maxRecentRepos,
        int diffFontSize,
        int diffContextLines,
        boolean ignoreWhitespace,
        int largeDiffThreshold,
        boolean cacheEnabled,
        String lastBrowseDir,
        WindowState window) {

    public static final int SCHEMA_VERSION = 2;

    public static final int MIN_FONT_SIZE = 12;
    public static final int MAX_FONT_SIZE = 20;
    public static final int DEFAULT_FONT_SIZE = 14;

    public static final int MIN_RECENT_REPOS = 1;
    public static final int MAX_RECENT_REPOS = 30;
    public static final int DEFAULT_RECENT_REPOS = 10;

    public static final int MIN_DIFF_FONT_SIZE = 10;
    public static final int MAX_DIFF_FONT_SIZE = 24;
    public static final int DEFAULT_DIFF_FONT_SIZE = 13;

    public static final int MIN_DIFF_CONTEXT_LINES = 0;
    public static final int MAX_DIFF_CONTEXT_LINES = 10;
    public static final int DEFAULT_DIFF_CONTEXT_LINES = 3;

    public static final int MIN_LARGE_DIFF = 1000;
    public static final int MAX_LARGE_DIFF = 50000;
    public static final int DEFAULT_LARGE_DIFF = 5000;

    /** 路径类字段的长度上限（§3.4.2 表 9）。 */
    public static final int MAX_PATH_LENGTH = 1024;

    public AppSettings {
        if (schemaVersion < 1) {
            throw new IllegalArgumentException("schemaVersion 必须 >= 1：" + schemaVersion);
        }
        if (gitExecutable != null) {
            if (gitExecutable.isBlank()) {
                // 空串与 null 同义：从 PATH 查找。统一成 null，避免磁盘上出现两种"未设置"
                gitExecutable = null;
            } else if (gitExecutable.length() > MAX_PATH_LENGTH) {
                throw new IllegalArgumentException("gitExecutable 不能超过 " + MAX_PATH_LENGTH + " 个字符");
            }
        }
        Objects.requireNonNull(theme, "theme");
        Objects.requireNonNull(styleMode, "styleMode");
        Objects.requireNonNull(themePalette, "themePalette");
        requireRange("uiFontSize", uiFontSize, MIN_FONT_SIZE, MAX_FONT_SIZE);
        String patternProblem = DateTimeFormats.problem(dateTimePattern);
        if (patternProblem != null) {
            throw new IllegalArgumentException(patternProblem + "：" + dateTimePattern);
        }
        Objects.requireNonNull(timeZoneMode, "timeZoneMode");
        requireRange("maxRecentRepos", maxRecentRepos, MIN_RECENT_REPOS, MAX_RECENT_REPOS);
        requireRange("diffFontSize", diffFontSize, MIN_DIFF_FONT_SIZE, MAX_DIFF_FONT_SIZE);
        requireRange("diffContextLines", diffContextLines, MIN_DIFF_CONTEXT_LINES, MAX_DIFF_CONTEXT_LINES);
        requireRange("largeDiffThreshold", largeDiffThreshold, MIN_LARGE_DIFF, MAX_LARGE_DIFF);
        if (lastBrowseDir != null && lastBrowseDir.length() > MAX_PATH_LENGTH) {
            throw new IllegalArgumentException("lastBrowseDir 不能超过 " + MAX_PATH_LENGTH + " 个字符");
        }
        Objects.requireNonNull(window, "window");
    }

    /** 首次启动（文件不存在）时的全部默认值。 */
    public static AppSettings defaults() {
        return new AppSettings(SCHEMA_VERSION, null, Theme.SYSTEM, StyleMode.STANDARD, ThemePalette.COBALT,
                DEFAULT_FONT_SIZE, DateTimeFormats.DEFAULT,
                TimeZoneMode.COMMIT, DEFAULT_RECENT_REPOS, DEFAULT_DIFF_FONT_SIZE, DEFAULT_DIFF_CONTEXT_LINES,
                false, DEFAULT_LARGE_DIFF, true, null, WindowState.defaults());
    }

    /** 退出时只替换窗口状态，其余设置保持不变（§3.6 ⑧）。 */
    public AppSettings withWindow(WindowState newWindow) {
        return new AppSettings(schemaVersion, gitExecutable, theme, styleMode, themePalette, uiFontSize,
                dateTimePattern, timeZoneMode, maxRecentRepos, diffFontSize, diffContextLines, ignoreWhitespace,
                largeDiffThreshold, cacheEnabled, lastBrowseDir, newWindow);
    }

    /** 记录目录选择器最后停留的位置；其余设置不变。 */
    public AppSettings withLastBrowseDir(String directory) {
        return new AppSettings(schemaVersion, gitExecutable, theme, styleMode, themePalette, uiFontSize,
                dateTimePattern, timeZoneMode, maxRecentRepos, diffFontSize, diffContextLines, ignoreWhitespace,
                largeDiffThreshold, cacheEnabled, directory, window);
    }

    /**
     * 换一个文件格式版本写回（{@code SettingsStore} 用）。
     *
     * <p>当前只有一种版本，通常原样返回；保留它是为了将来加迁移时，写盘用的是磁盘上读到的版本，
     * 不会把高版本文件"降级"。
     */
    public AppSettings withSchemaVersion(int newSchemaVersion) {
        if (newSchemaVersion == schemaVersion) {
            return this;
        }
        return new AppSettings(newSchemaVersion, gitExecutable, theme, styleMode, themePalette, uiFontSize,
                dateTimePattern, timeZoneMode, maxRecentRepos, diffFontSize, diffContextLines, ignoreWhitespace,
                largeDiffThreshold, cacheEnabled, lastBrowseDir, window);
    }

    /** 设置页"恢复默认"用：保留窗口状态与上次浏览目录，这两项不是用户在这个对话框里改的。 */
    public AppSettings withGeneralDefaults() {
        AppSettings defaults = defaults();
        return new AppSettings(schemaVersion, defaults.gitExecutable, defaults.theme, defaults.styleMode,
                defaults.themePalette, defaults.uiFontSize,
                defaults.dateTimePattern, defaults.timeZoneMode, defaults.maxRecentRepos, defaults.diffFontSize,
                defaults.diffContextLines, defaults.ignoreWhitespace, defaults.largeDiffThreshold,
                defaults.cacheEnabled, lastBrowseDir, window);
    }

    /** 外观预览用：只替换主题、风格模式、色板与界面字号，其余设置保持不变。 */
    public AppSettings withAppearance(Theme newTheme, StyleMode newStyleMode, ThemePalette newThemePalette,
                                      int newFontSize) {
        return new AppSettings(schemaVersion, gitExecutable, Objects.requireNonNull(newTheme, "newTheme"),
                Objects.requireNonNull(newStyleMode, "newStyleMode"),
                Objects.requireNonNull(newThemePalette, "newThemePalette"), newFontSize,
                dateTimePattern, timeZoneMode, maxRecentRepos, diffFontSize, diffContextLines,
                ignoreWhitespace, largeDiffThreshold, cacheEnabled, lastBrowseDir, window);
    }

    /**
     * 校验界面字号输入。
     *
     * @param text 输入框里的原文
     * @return 不合法时的中文原因；合法时为 null
     */
    public static String fontSizeProblem(String text) {
        return intProblem(text, MIN_FONT_SIZE, MAX_FONT_SIZE, "界面字号");
    }

    /**
     * 校验最近仓库数输入。
     *
     * @return 不合法时的中文原因；合法时为 null
     */
    public static String maxRecentProblem(String text) {
        return intProblem(text, MIN_RECENT_REPOS, MAX_RECENT_REPOS, "最近仓库数");
    }

    /**
     * 校验差异字号输入（§2.2.7 ③、§3.4.2 表 9）。
     *
     * @return 不合法时的中文原因；合法时为 null
     */
    public static String diffFontSizeProblem(String text) {
        return intProblem(text, MIN_DIFF_FONT_SIZE, MAX_DIFF_FONT_SIZE, "差异字号");
    }

    /**
     * 校验默认上下文行数输入（§2.2.7 ③）。
     *
     * @return 不合法时的中文原因；合法时为 null
     */
    public static String diffContextLinesProblem(String text) {
        return intProblem(text, MIN_DIFF_CONTEXT_LINES, MAX_DIFF_CONTEXT_LINES, "上下文行数");
    }

    /**
     * 校验大差异折叠阈值输入（§2.2.7 ③）。
     *
     * @return 不合法时的中文原因；合法时为 null
     */
    public static String largeDiffThresholdProblem(String text) {
        return intProblem(text, MIN_LARGE_DIFF, MAX_LARGE_DIFF, "大差异折叠阈值");
    }

    /** P5 差异选项的初始值：默认忽略空白与上下文行数（§2.2.4 ⑤）。 */
    public DiffOptions diffOptions() {
        return new DiffOptions(ignoreWhitespace, diffContextLines);
    }

    /**
     * 字号换算的纯函数：{@code diffFontSize} 是"界面字号为默认值（14）时的字号"，实际显示时按
     * 界面字号等比换算，两个设置因此都有效（#19、§2.2.7 ③）。放在模型层便于单测。
     *
     * @param diffFontSize 设置中的差异字号，10～24
     * @param uiFontSize   设置中的界面字号，12～20
     * @return 实际写入差异行的像素字号；默认 13 / 14 时正好等于 13，与 {@code gitviz.css} 的 0.929em 一致
     */
    public static int effectiveDiffFontSize(int diffFontSize, int uiFontSize) {
        requireRange("diffFontSize", diffFontSize, MIN_DIFF_FONT_SIZE, MAX_DIFF_FONT_SIZE);
        requireRange("uiFontSize", uiFontSize, MIN_FONT_SIZE, MAX_FONT_SIZE);
        return (int) Math.round((double) diffFontSize * uiFontSize / DEFAULT_FONT_SIZE);
    }

    /**
     * 校验 git 可执行文件路径：留空表示从 PATH 查找，非空时检查长度。
     * "是否真的指向可执行文件"要读文件系统，由界面层在保存前检查。
     *
     * @return 不合法时的中文原因；合法时为 null
     */
    public static String gitExecutableProblem(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        return text.strip().length() > MAX_PATH_LENGTH
                ? "路径不能超过 " + MAX_PATH_LENGTH + " 个字符" : null;
    }

    private static String intProblem(String text, int min, int max, String label) {
        if (text == null || text.isBlank()) {
            return label + "不能为空";
        }
        int value;
        try {
            value = Integer.parseInt(text.strip());
        } catch (NumberFormatException e) {
            return label + "必须是整数";
        }
        if (value < min || value > max) {
            return label + "必须在 " + min + "～" + max + " 之间";
        }
        return null;
    }

    private static void requireRange(String field, int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(field + " 超出允许范围 [" + min + ", " + max + "]：" + value);
        }
    }
}
