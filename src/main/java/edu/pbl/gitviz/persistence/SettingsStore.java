package edu.pbl.gitviz.persistence;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import edu.pbl.gitviz.model.AppSettings;
import edu.pbl.gitviz.model.DateTimeFormats;
import edu.pbl.gitviz.model.PersistenceNotice;
import edu.pbl.gitviz.model.StyleMode;
import edu.pbl.gitviz.model.Theme;
import edu.pbl.gitviz.model.ThemePalette;
import edu.pbl.gitviz.model.TimeZoneMode;
import edu.pbl.gitviz.model.WindowState;

import java.nio.file.Path;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * settings.json 的内存副本与写入（§3.4.2）。
 *
 * <p>加载时复用 {@link JsonDocumentLoader} 的设置类校验：格式版本检查、损坏隔离与备份恢复，
 * 然后<b>逐字段</b>校验并回退默认值——一个字段写坏了不影响其他字段（#5 的机制）。
 * 文件不存在时直接使用 {@link AppSettings#defaults()}，第一次保存时才创建文件。
 *
 * <p>线程约定：{@link #settings()} 由 JavaFX 应用线程读取；{@link #save} 在同一线程上把不可变对象
 * 序列化成字符串快照后交给写线程（§3.6）。
 */
public final class SettingsStore {

    /** settings.json 的逐级格式迁移：v1 没有风格模式与色板字段，补齐默认值后由解码器统一校验。 */
    private static final Map<Integer, SchemaMigration> MIGRATIONS = Map.of(
            1, SettingsStore::migrateV1ToV2);

    private final Consumer<String> writeSink;

    /** 只读模式或文件版本高于当前程序时为 false：本次运行只改内存，绝不覆写磁盘文件。 */
    private final boolean persistent;

    private final int schemaVersion;
    private AppSettings settings;

    private SettingsStore(Consumer<String> writeSink, boolean persistent, int schemaVersion, AppSettings settings) {
        this.writeSink = Objects.requireNonNull(writeSink, "writeSink");
        this.persistent = persistent;
        this.schemaVersion = schemaVersion;
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    /** 读取共享运行时中的 settings.json。 */
    public static SettingsStore load(PersistenceRuntime runtime) {
        Objects.requireNonNull(runtime, "runtime");
        Path file = runtime.dataDirectory().settingsFile();
        JsonDocumentLoader.LoadOutcome<AppSettings> outcome = JsonDocumentLoader.load(runtime,
                documentSpec(file, AppSettings.SCHEMA_VERSION, MIGRATIONS));
        return new SettingsStore(content -> runtime.submitWrite(file, content), outcome.persistent(),
                outcome.loadedSchemaVersion(), outcome.value());
    }

    /** 直接指定目录与写线程的便捷入口（供持久化层单测使用）。 */
    public static SettingsStore load(DataDirectory data, PersistenceExecutor executor, Clock clock) {
        return load(data, executor, clock, notice -> { });
    }

    /** 同 {@link #load(DataDirectory, PersistenceExecutor, Clock)}，额外接收修复提示（测试用）。 */
    static SettingsStore load(DataDirectory data, PersistenceExecutor executor, Clock clock,
                              Consumer<PersistenceNotice> noticeSink) {
        Objects.requireNonNull(data, "data");
        Objects.requireNonNull(executor, "executor");
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(noticeSink, "noticeSink");
        Path file = data.settingsFile();
        JsonDocumentLoader.LoadOutcome<AppSettings> outcome = JsonDocumentLoader.load(
                clock, AppLog.disabled(), false, executor::submit, noticeSink,
                documentSpec(file, AppSettings.SCHEMA_VERSION, MIGRATIONS));
        return new SettingsStore(content -> executor.submit(file, content), outcome.persistent(),
                outcome.loadedSchemaVersion(), outcome.value());
    }

    private static JsonDocumentLoader.JsonDocumentSpec<AppSettings> documentSpec(
            Path file, int currentVersion, Map<Integer, SchemaMigration> migrations) {
        return new JsonDocumentLoader.JsonDocumentSpec<>(
                file,
                // 提示语都拼成"<名字>文件…"，这里只写"设置"，否则会变成"设置文件文件…"
                "设置",
                "默认设置",
                currentVersion,
                migrations,
                SettingsStore::decode,
                AppSettings::defaults,
                GitVizJson::toJson,
                JsonDocumentLoader.ValidationMode.SETTINGS
        );
    }

    /** v1 → v2：外观新增两个带默认值的枚举设置项，老文件没有它们时补默认值（§3.5）。 */
    private static JsonObject migrateV1ToV2(JsonObject document) {
        JsonObject migrated = document.deepCopy();
        AppSettings defaults = AppSettings.defaults();
        // 只补缺失字段：若 v1 文件手工加了同名字段，保留原值交由 decode 逐字段校验与回退
        if (!migrated.has("styleMode")) {
            migrated.addProperty("styleMode", defaults.styleMode().name());
        }
        if (!migrated.has("themePalette")) {
            migrated.addProperty("themePalette", defaults.themePalette().name());
        }
        return migrated;
    }

    /**
     * 逐字段解码。每个字段的读取顺序与表 9 一致；缺失或不合法的字段恢复默认值并记入修复计数，
     * 其余字段照常保留（§3.4.2"加载时逐字段校验"）。
     */
    static AppSettings decode(JsonObject root, JsonDocumentLoader.DecodeContext ctx) {
        Consumer<String> repair = ctx::markFieldRepaired;
        AppSettings defaults = AppSettings.defaults();

        String gitExecutable = JsonFieldReader.optionalStringWithFallback(
                root, "gitExecutable", 1, AppSettings.MAX_PATH_LENGTH, null,
                reason -> repair.accept("gitExecutable " + reason));
        if (gitExecutable != null && gitExecutable.isBlank()) {
            // AppSettings 会把空白串统一成 null；这一步发生在校验计之外，不记下来的话
            // 用户看到的是"配置被静默改掉"，与表 9 的"加载时逐字段校验"不符
            repair.accept("gitExecutable 是空白串，按未设置处理");
            gitExecutable = null;
        }
        Theme theme = JsonFieldReader.enumWithFallback(
                root, "theme", Theme.class, defaults.theme(),
                reason -> repair.accept("theme " + reason));
        StyleMode styleMode = JsonFieldReader.enumWithFallback(
                root, "styleMode", StyleMode.class, defaults.styleMode(),
                reason -> repair.accept("styleMode " + reason));
        ThemePalette themePalette = JsonFieldReader.enumWithFallback(
                root, "themePalette", ThemePalette.class, defaults.themePalette(),
                reason -> repair.accept("themePalette " + reason));
        int uiFontSize = JsonFieldReader.intInRangeWithFallback(
                root, "uiFontSize", AppSettings.MIN_FONT_SIZE, AppSettings.MAX_FONT_SIZE,
                defaults.uiFontSize(), reason -> repair.accept("uiFontSize " + reason));

        String pattern = JsonFieldReader.stringWithFallback(
                root, "dateTimePattern", 1, DateTimeFormats.MAX_LENGTH, defaults.dateTimePattern(),
                reason -> repair.accept("dateTimePattern " + reason));
        if (!DateTimeFormats.isPreset(pattern)) {
            repair.accept("dateTimePattern 不在预设列表中，回退为 " + defaults.dateTimePattern());
            pattern = defaults.dateTimePattern();
        }

        TimeZoneMode timeZoneMode = JsonFieldReader.enumWithFallback(
                root, "timeZoneMode", TimeZoneMode.class, defaults.timeZoneMode(),
                reason -> repair.accept("timeZoneMode " + reason));
        int maxRecentRepos = JsonFieldReader.intInRangeWithFallback(
                root, "maxRecentRepos", AppSettings.MIN_RECENT_REPOS, AppSettings.MAX_RECENT_REPOS,
                defaults.maxRecentRepos(), reason -> repair.accept("maxRecentRepos " + reason));
        int diffFontSize = JsonFieldReader.intInRangeWithFallback(
                root, "diffFontSize", AppSettings.MIN_DIFF_FONT_SIZE, AppSettings.MAX_DIFF_FONT_SIZE,
                defaults.diffFontSize(), reason -> repair.accept("diffFontSize " + reason));
        int diffContextLines = JsonFieldReader.intInRangeWithFallback(
                root, "diffContextLines", AppSettings.MIN_DIFF_CONTEXT_LINES, AppSettings.MAX_DIFF_CONTEXT_LINES,
                defaults.diffContextLines(), reason -> repair.accept("diffContextLines " + reason));
        boolean ignoreWhitespace = JsonFieldReader.booleanWithFallback(
                root, "ignoreWhitespace", defaults.ignoreWhitespace(),
                reason -> repair.accept("ignoreWhitespace " + reason));
        int largeDiffThreshold = JsonFieldReader.intInRangeWithFallback(
                root, "largeDiffThreshold", AppSettings.MIN_LARGE_DIFF, AppSettings.MAX_LARGE_DIFF,
                defaults.largeDiffThreshold(), reason -> repair.accept("largeDiffThreshold " + reason));
        boolean cacheEnabled = JsonFieldReader.booleanWithFallback(
                root, "cacheEnabled", defaults.cacheEnabled(),
                reason -> repair.accept("cacheEnabled " + reason));
        String lastBrowseDir = JsonFieldReader.optionalStringWithFallback(
                root, "lastBrowseDir", 1, AppSettings.MAX_PATH_LENGTH, null,
                reason -> repair.accept("lastBrowseDir " + reason));
        WindowState window = decodeWindow(root.get("window"), ctx);

        return new AppSettings(ctx.targetSchemaVersion(), gitExecutable, theme, styleMode, themePalette,
                uiFontSize, pattern, timeZoneMode, maxRecentRepos, diffFontSize, diffContextLines,
                ignoreWhitespace, largeDiffThreshold, cacheEnabled, lastBrowseDir, window);
    }

    /**
     * 嵌套的 window 对象：整体缺失、不是对象或字段类型不对时按默认值处理。
     *
     * <p>宽高与分隔比例逐项回退；坐标单独回退为 null（居中），一个坐标坏了不影响另一个的"居中"语义。
     */
    private static WindowState decodeWindow(JsonElement element, JsonDocumentLoader.DecodeContext ctx) {
        WindowState defaults = WindowState.defaults();
        Consumer<String> repair = ctx::markFieldRepaired;
        if (element == null || !element.isJsonObject()) {
            repair.accept("window 缺失或不是对象，使用默认窗口状态");
            return defaults;
        }
        JsonObject window = element.getAsJsonObject();
        Double x = JsonFieldReader.optionalDoubleWithFallback(window, "x", reason -> repair.accept("window.x " + reason));
        Double y = JsonFieldReader.optionalDoubleWithFallback(window, "y", reason -> repair.accept("window.y " + reason));
        int width = JsonFieldReader.intInRangeWithFallback(
                window, "width", WindowState.MIN_WIDTH, WindowState.MAX_WIDTH, defaults.width(),
                reason -> repair.accept("window.width " + reason));
        int height = JsonFieldReader.intInRangeWithFallback(
                window, "height", WindowState.MIN_HEIGHT, WindowState.MAX_HEIGHT, defaults.height(),
                reason -> repair.accept("window.height " + reason));
        boolean maximized = JsonFieldReader.booleanWithFallback(
                window, "maximized", defaults.maximized(),
                reason -> repair.accept("window.maximized " + reason));
        double historySplit = JsonFieldReader.doubleInRangeWithFallback(
                window, "historySplit", WindowState.MIN_SPLIT, WindowState.MAX_SPLIT, defaults.historySplit(),
                reason -> repair.accept("window.historySplit " + reason));
        return new WindowState(x, y, width, height, maximized, historySplit);
    }

    /** 当前设置（不可变）。只在 JavaFX 应用线程读取。 */
    public AppSettings settings() {
        return settings;
    }

    /**
     * 整文件重写 settings.json（§3.6 ⑤⑧）。在调用线程上序列化成字符串快照，写线程只处理字符串。
     *
     * <p>只读模式或文件版本高于当前程序时只更新内存中的值，不写盘。
     */
    public void save(AppSettings newSettings) {
        Objects.requireNonNull(newSettings, "newSettings");
        this.settings = newSettings;
        if (!persistent) {
            return;
        }
        // 文件格式版本以磁盘上读到的版本为准：高版本文件已在加载时被标记为不可写，
        // 这里写回时仍带上当前程序支持的版本，避免把 schemaVersion 降级
        writeSink.accept(GitVizJson.toJson(newSettings.withSchemaVersion(schemaVersion)));
    }
}
