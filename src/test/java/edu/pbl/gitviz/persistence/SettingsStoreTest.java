package edu.pbl.gitviz.persistence;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import edu.pbl.gitviz.model.AppSettings;
import edu.pbl.gitviz.model.DateTimeFormats;
import edu.pbl.gitviz.model.PersistenceNotice;
import edu.pbl.gitviz.model.StyleMode;
import edu.pbl.gitviz.model.Theme;
import edu.pbl.gitviz.model.ThemePalette;
import edu.pbl.gitviz.model.TimeZoneMode;
import edu.pbl.gitviz.model.WindowState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * settings.json 的往返、默认值与逐字段边界（§3.4.2 表 9、表 10；§3.8）。
 *
 * <p>所有读写都在 {@link TempDir} 里，绝不碰真实的 {@code ~/.gitviz}。
 */
class SettingsStoreTest {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-11-30T02:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @TempDir
    Path temp;

    private PersistenceExecutor executor;

    @AfterEach
    void closeExecutor() {
        if (executor != null) {
            executor.close(Duration.ofSeconds(5));
        }
    }

    @Test
    void missingFileUsesDefaultsAndIsNotCreatedUntilTheFirstSave() throws IOException {
        DataDirectory data = data();

        SettingsStore store = SettingsStore.load(data, executor(), CLOCK);

        assertEquals(AppSettings.defaults(), store.settings());
        assertFalse(Files.exists(data.settingsFile()), "只读取不应创建文件");
    }

    @Test
    void roundTripKeepsEveryFieldIncludingTheNestedWindow() throws IOException {
        DataDirectory data = data();
        SettingsStore store = SettingsStore.load(data, executor(), CLOCK);

        AppSettings settings = new AppSettings(AppSettings.SCHEMA_VERSION,
                "C:\\Program Files\\Git\\bin\\git.exe", Theme.DARK, StyleMode.EXPRESSIVE, ThemePalette.VIOLET,
                18, "yyyy年M月d日 HH:mm",
                TimeZoneMode.LOCAL, 7, 15, 5, true, 12000, false,
                "D:\\pbl\\项目 A", new WindowState(120.0, 80.0, 1440, 900, true, 0.42));
        store.save(settings);
        awaitWrites();

        JsonObject written = JsonParser.parseString(
                GitVizJson.readString(data.settingsFile())).getAsJsonObject();
        assertEquals(2, written.get("schemaVersion").getAsInt());
        assertEquals("EXPRESSIVE", written.get("styleMode").getAsString());
        assertEquals("VIOLET", written.get("themePalette").getAsString());
        assertTrue(written.getAsJsonObject("window").has("historySplit"), "window 是嵌套对象");
        assertEquals("C:\\Program Files\\Git\\bin\\git.exe",
                written.get("gitExecutable").getAsString(), "路径按 UTF-8 原样保存");

        SettingsStore reloaded = SettingsStore.load(data, executor(), CLOCK);
        assertEquals(settings, reloaded.settings(), "保存后再读取，所有字段都应相等");
    }

    @Test
    void aMissingWindowFallsBackToTheDefaultWindowButKeepsOtherFields() throws IOException {
        DataDirectory data = data();
        write("""
                {
                  "schemaVersion": 2,
                  "gitExecutable": null,
                  "theme": "DARK",
                  "styleMode": "STANDARD",
                  "themePalette": "COBALT",
                  "uiFontSize": 16,
                  "dateTimePattern": "yyyy-MM-dd HH:mm",
                  "timeZoneMode": "LOCAL",
                  "maxRecentRepos": 20,
                  "diffFontSize": 13,
                  "diffContextLines": 3,
                  "ignoreWhitespace": false,
                  "largeDiffThreshold": 5000,
                  "cacheEnabled": true,
                  "lastBrowseDir": null
                }
                """);

        AppSettings settings = SettingsStore.load(data, executor(), CLOCK).settings();

        assertEquals(WindowState.defaults(), settings.window(), "window 缺失时使用默认值");
        assertEquals(Theme.DARK, settings.theme());
        assertEquals(16, settings.uiFontSize());
        assertEquals(TimeZoneMode.LOCAL, settings.timeZoneMode());
        assertEquals(20, settings.maxRecentRepos());
    }

    @Test
    void outOfRangeAndUnknownValuesFallBackFieldByField() throws IOException {
        DataDirectory data = data();
        write("""
                {
                  "schemaVersion": 2,
                  "gitExecutable": null,
                  "theme": "NEON",
                  "styleMode": "NEON_STYLE",
                  "themePalette": "NEON_PALETTE",
                  "uiFontSize": 21,
                  "dateTimePattern": "HH:mm",
                  "timeZoneMode": "COMMIT",
                  "maxRecentRepos": 0,
                  "diffFontSize": 13,
                  "diffContextLines": 3,
                  "ignoreWhitespace": false,
                  "largeDiffThreshold": 5000,
                  "cacheEnabled": true,
                  "lastBrowseDir": null,
                  "window": {
                    "x": 10.0,
                    "y": 20.0,
                    "width": 1280,
                    "height": 800,
                    "maximized": false,
                    "historySplit": 0.29
                  }
                }
                """);

        AppSettings settings = SettingsStore.load(data, executor(), CLOCK).settings();

        assertEquals(Theme.SYSTEM, settings.theme(), "未知主题回退默认值");
        assertEquals(StyleMode.STANDARD, settings.styleMode(), "未知风格模式回退默认值");
        assertEquals(ThemePalette.COBALT, settings.themePalette(), "未知色板回退默认值");
        assertEquals(AppSettings.DEFAULT_FONT_SIZE, settings.uiFontSize(), "21 超出 12～20");
        assertEquals(DateTimeFormats.DEFAULT, settings.dateTimePattern(), "非预设格式回退默认值");
        assertEquals(AppSettings.DEFAULT_RECENT_REPOS, settings.maxRecentRepos(), "0 超出 1～30");
        assertEquals(WindowState.DEFAULT_SPLIT, settings.window().historySplit(), "0.29 超出 0.3～0.8");
        assertEquals(10.0, settings.window().x(), "坐标本身合法，应保留");
        assertEquals(1280, settings.window().width());
    }

    @Test
    void boundaryValuesAreAccepted() throws IOException {
        DataDirectory data = data();
        write("""
                {
                  "schemaVersion": 2,
                  "gitExecutable": null,
                  "theme": "LIGHT",
                  "styleMode": "STANDARD",
                  "themePalette": "COBALT",
                  "uiFontSize": 12,
                  "dateTimePattern": "yyyy-MM-dd HH:mm",
                  "timeZoneMode": "COMMIT",
                  "maxRecentRepos": 30,
                  "diffFontSize": 13,
                  "diffContextLines": 3,
                  "ignoreWhitespace": false,
                  "largeDiffThreshold": 5000,
                  "cacheEnabled": true,
                  "lastBrowseDir": null,
                  "window": {
                    "x": null,
                    "y": null,
                    "width": 960,
                    "height": 640,
                    "maximized": false,
                    "historySplit": 0.8
                  }
                }
                """);

        AppSettings settings = SettingsStore.load(data, executor(), CLOCK).settings();

        assertEquals(12, settings.uiFontSize());
        assertEquals(30, settings.maxRecentRepos());
        assertEquals(0.8, settings.window().historySplit());
        assertNull(settings.window().x(), "null 坐标原样保留（居中）");
    }

    @Test
    void widthAndHeightBelowTheMinimumFallBackToDefaults() throws IOException {
        DataDirectory data = data();
        write("""
                {
                  "schemaVersion": 2,
                  "styleMode": "STANDARD",
                  "themePalette": "COBALT",
                  "window": {
                    "x": 10.0,
                    "y": 20.0,
                    "width": 400,
                    "height": 300,
                    "maximized": false,
                    "historySplit": 0.65
                  }
                }
                """);

        WindowState window = SettingsStore.load(data, executor(), CLOCK).settings().window();

        assertEquals(WindowState.DEFAULT_WIDTH, window.width());
        assertEquals(WindowState.DEFAULT_HEIGHT, window.height());
        assertEquals(10.0, window.x(), "尺寸不合法不影响坐标");
    }

    /**
     * 空白串会被 AppSettings 统一成 null。这一步发生在逐字段校验之外，不记进修复计数的话，
     * 用户看到的是"配置文件被悄悄改了"，与表 9 的"加载时逐字段校验"不符。
     */
    @Test
    void aBlankGitExecutableIsCountedAsARepairInsteadOfBeingSilentlyCleared() throws IOException {
        DataDirectory data = data();
        write("""
                {
                  "schemaVersion": 2,
                  "gitExecutable": "   ",
                  "theme": "SYSTEM",
                  "styleMode": "STANDARD",
                  "themePalette": "COBALT",
                  "uiFontSize": 14,
                  "dateTimePattern": "yyyy-MM-dd HH:mm",
                  "timeZoneMode": "COMMIT",
                  "maxRecentRepos": 10,
                  "diffFontSize": 13,
                  "diffContextLines": 3,
                  "ignoreWhitespace": false,
                  "largeDiffThreshold": 5000,
                  "cacheEnabled": true,
                  "lastBrowseDir": null,
                  "window": {
                    "x": 10.0,
                    "y": 20.0,
                    "width": 1280,
                    "height": 800,
                    "maximized": false,
                    "historySplit": 0.65
                  }
                }
                """);
        List<PersistenceNotice> notices = new ArrayList<>();

        AppSettings settings = SettingsStore.load(data, executor(), CLOCK, notices::add).settings();

        assertNull(settings.gitExecutable(), "空白串按未设置处理");
        assertEquals(1, notices.size(), "只应报告一个字段被修复");
        assertEquals("设置文件中 1 项无效配置已恢复默认值", notices.get(0).summary(),
                "提示里不能出现「设置文件文件」");
    }

    @Test
    void aV1FileIsBackedUpThenUpgradedWithDefaultAppearanceFields() throws IOException {
        DataDirectory data = data();
        String v1Content = """
                {
                  "schemaVersion": 1,
                  "gitExecutable": null,
                  "theme": "DARK",
                  "uiFontSize": 17,
                  "dateTimePattern": "MM-dd HH:mm",
                  "timeZoneMode": "LOCAL",
                  "maxRecentRepos": 12,
                  "diffFontSize": 15,
                  "diffContextLines": 4,
                  "ignoreWhitespace": true,
                  "largeDiffThreshold": 8000,
                  "cacheEnabled": false,
                  "lastBrowseDir": "D:////pbl",
                  "window": {
                    "x": 10.0,
                    "y": 20.0,
                    "width": 1100,
                    "height": 720,
                    "maximized": false,
                    "historySplit": 0.5
                  }
                }
                """;
        Files.writeString(data.settingsFile(), v1Content, StandardCharsets.UTF_8);
        List<PersistenceNotice> notices = new ArrayList<>();

        AppSettings settings = SettingsStore.load(data, executor(), CLOCK, notices::add).settings();
        awaitWrites();

        Path backup = data.settingsFile().resolveSibling("settings.json.v1.bak");
        assertTrue(Files.exists(backup), "从 v1 迁移前必须保留旧版本备份");
        assertEquals(v1Content, Files.readString(backup, StandardCharsets.UTF_8), "备份应逐字节保留原文件");

        assertEquals(2, settings.schemaVersion(), "迁移后按当前版本解码");
        assertEquals(StyleMode.STANDARD, settings.styleMode(), "v1 没有风格模式，补默认值");
        assertEquals(ThemePalette.COBALT, settings.themePalette(), "v1 没有主题色板，补默认值");
        assertEquals(Theme.DARK, settings.theme(), "旧文件已有设置必须保留");
        assertEquals(17, settings.uiFontSize());
        assertEquals("MM-dd HH:mm", settings.dateTimePattern());
        assertEquals(TimeZoneMode.LOCAL, settings.timeZoneMode());
        assertEquals(12, settings.maxRecentRepos());
        assertEquals(15, settings.diffFontSize());
        assertEquals(4, settings.diffContextLines());
        assertEquals(8000, settings.largeDiffThreshold());
        assertTrue(notices.isEmpty(), "版本升级不是字段损坏，不应提示修复");

        String upgraded = GitVizJson.readString(data.settingsFile());
        JsonObject rewritten = JsonParser.parseString(upgraded).getAsJsonObject();
        assertEquals(2, rewritten.get("schemaVersion").getAsInt(), "迁移结果应写回新版本");
        assertEquals("STANDARD", rewritten.get("styleMode").getAsString());
        assertEquals("COBALT", rewritten.get("themePalette").getAsString());
        assertEquals("DARK", rewritten.get("theme").getAsString());
    }

    @Test
    void unknownStyleAndPaletteFallBackWithoutLosingOtherSettings() throws IOException {
        DataDirectory data = data();
        write("""
                {
                  "schemaVersion": 2,
                  "gitExecutable": null,
                  "theme": "DARK",
                  "styleMode": "DIMMED",
                  "themePalette": "MINT",
                  "uiFontSize": 16,
                  "dateTimePattern": "yyyy/MM/dd HH:mm",
                  "timeZoneMode": "LOCAL",
                  "maxRecentRepos": 20,
                  "diffFontSize": 13,
                  "diffContextLines": 3,
                  "ignoreWhitespace": false,
                  "largeDiffThreshold": 5000,
                  "cacheEnabled": true,
                  "lastBrowseDir": null,
                  "window": {
                    "x": 10.0,
                    "y": 20.0,
                    "width": 1280,
                    "height": 800,
                    "maximized": false,
                    "historySplit": 0.65
                  }
                }
                """);

        AppSettings settings = SettingsStore.load(data, executor(), CLOCK).settings();

        assertEquals(StyleMode.STANDARD, settings.styleMode(), "未知风格模式回退默认值");
        assertEquals(ThemePalette.COBALT, settings.themePalette(), "未知色板回退默认值");
        assertEquals(Theme.DARK, settings.theme(), "其他有效设置不能丢失");
        assertEquals(16, settings.uiFontSize());
        assertEquals(20, settings.maxRecentRepos());
        assertEquals(TimeZoneMode.LOCAL, settings.timeZoneMode());
    }

    private DataDirectory data() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        return data;
    }

    private void write(String json) throws IOException {
        DataDirectory data = data();
        Files.writeString(data.settingsFile(), json, StandardCharsets.UTF_8);
    }

    private PersistenceExecutor executor() {
        if (executor == null) {
            executor = new PersistenceExecutor();
        }
        return executor;
    }

    private void awaitWrites() {
        try {
            assertTrue(executor().awaitIdle(TIMEOUT), "写线程应在超时前排空");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("等待写盘时被中断", e);
        }
    }
}
