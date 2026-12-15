package edu.pbl.gitviz.persistence;

import com.google.gson.JsonObject;
import edu.pbl.gitviz.model.PersistenceNotice;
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
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonDocumentLoaderTest {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-11-30T09:30:00Z"), ZoneId.of("Asia/Shanghai"));
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @TempDir
    Path temp;

    enum SampleTheme {
        LIGHT, DARK, SYSTEM
    }

    record SampleSettings(int schemaVersion, SampleTheme theme, int fontSize, String label) {
        static SampleSettings defaults() {
            return new SampleSettings(1, SampleTheme.SYSTEM, 14, "默认");
        }
    }

    @Test
    void quarantinesTruncatedJsonAndRestoresFromBackupAndWritesBack() throws Exception {
        Path dataRoot = temp.resolve("data");
        Path file = dataRoot.resolve("settings.json");
        Path backup = AtomicFileWriter.backupFileFor(file);
        Files.createDirectories(dataRoot);

        String validBackup = "{\"schemaVersion\":1,\"theme\":\"DARK\",\"fontSize\":16,\"label\":\"中文配置\"}";
        String brokenMain = "{\"schemaVersion\":1,\"theme\":\"DARK\",";
        Files.writeString(file, brokenMain, StandardCharsets.UTF_8);
        Files.writeString(backup, validBackup, StandardCharsets.UTF_8);

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            JsonDocumentLoader.LoadOutcome<SampleSettings> outcome =
                    JsonDocumentLoader.load(runtime, settingsSpec(file, 1, Map.of()));
            assertTrue(runtime.awaitWrites(TIMEOUT));

            assertEquals(new SampleSettings(1, SampleTheme.DARK, 16, "中文配置"), outcome.value());
            assertTrue(outcome.persistent());

            List<Path> quarantined = findFilesMatching(dataRoot, "settings.json.corrupt-");
            assertEquals(1, quarantined.size(), "损坏的原文件必须改名为 .corrupt-<时间戳> 保留");
            assertEquals(brokenMain, Files.readString(quarantined.get(0), StandardCharsets.UTF_8));

            // 恢复成功后立即写回主文件，下次启动不再重复提示恢复
            String rewritten = Files.readString(file, StandardCharsets.UTF_8);
            assertTrue(rewritten.contains("\"theme\": \"DARK\""));
            assertEquals(1, runtime.notices().size());
            assertEquals(PersistenceNotice.Kind.RECOVERED_OR_REPAIRED, runtime.notices().get(0).kind());
            assertTrue(runtime.notices().get(0).summary().contains("已从备份恢复"));
            assertTrue(runtime.notices().get(0).offerOpenDataDirectory());
        }
    }

    @Test
    void fallsBackToDefaultsWhenBothMainAndBackupAreCorruptWithoutRenamingBackup() throws Exception {
        Path dataRoot = temp.resolve("data");
        Path file = dataRoot.resolve("settings.json");
        Path backup = AtomicFileWriter.backupFileFor(file);
        Files.createDirectories(dataRoot);

        Files.writeString(file, "{ 坏掉的主文件", StandardCharsets.UTF_8);
        Files.writeString(backup, "{ 坏掉的备份", StandardCharsets.UTF_8);

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            JsonDocumentLoader.LoadOutcome<SampleSettings> outcome =
                    JsonDocumentLoader.load(runtime, settingsSpec(file, 1, Map.of()));

            assertEquals(SampleSettings.defaults(), outcome.value());
            assertEquals(1, findFilesMatching(dataRoot, "settings.json.corrupt-").size());
            assertEquals("{ 坏掉的备份", Files.readString(backup, StandardCharsets.UTF_8),
                    "损坏的 .bak 保持原样不额外改名");
            assertEquals(PersistenceNotice.Kind.RECOVERED_OR_REPAIRED, runtime.notices().get(0).kind());
        }
    }

    @Test
    void settingsStyleValidationResetsOnlyInvalidFieldsAndKeepsValidOnes() throws Exception {
        Path dataRoot = temp.resolve("data");
        Path file = dataRoot.resolve("settings.json");
        Files.createDirectories(dataRoot);

        // fontSize 超出范围（99，合法 12..20）、theme 为未知枚举值；label 与其余字段有效
        String partialBad = """
                {
                  "schemaVersion": 1,
                  "theme": "NEON",
                  "fontSize": 99,
                  "label": "保留的有效标题"
                }
                """;
        Files.writeString(file, partialBad, StandardCharsets.UTF_8);

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            JsonDocumentLoader.LoadOutcome<SampleSettings> outcome =
                    JsonDocumentLoader.load(runtime, settingsSpec(file, 1, Map.of()));

            assertEquals(SampleTheme.SYSTEM, outcome.value().theme(), "未知枚举应回退默认值");
            assertEquals(14, outcome.value().fontSize(), "超界字段应恢复默认值");
            assertEquals("保留的有效标题", outcome.value().label(), "有效字段必须保留");
            assertTrue(outcome.persistent());
            assertEquals(PersistenceNotice.Kind.RECOVERED_OR_REPAIRED, runtime.notices().get(0).kind());
        }
    }

    @Test
    void lowerSchemaVersionCopiesVersionBackupMigratesStepByStepAndWritesBack() throws Exception {
        Path dataRoot = temp.resolve("data");
        Path file = dataRoot.resolve("settings.json");
        Files.createDirectories(dataRoot);

        String v1Content = "{\"schemaVersion\":1,\"theme\":\"LIGHT\",\"fontSize\":15,\"oldLabel\":\"v1文本\"}";
        Files.writeString(file, v1Content, StandardCharsets.UTF_8);

        Map<Integer, SchemaMigration> migrations = Map.of(
                1, obj -> {
                    JsonObject copy = obj.deepCopy();
                    copy.addProperty("label", copy.get("oldLabel").getAsString() + "-m2");
                    copy.remove("oldLabel");
                    return copy;
                },
                2, obj -> {
                    JsonObject copy = obj.deepCopy();
                    copy.addProperty("label", copy.get("label").getAsString() + "-m3");
                    return copy;
                }
        );

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            JsonDocumentLoader.LoadOutcome<SampleSettings> outcome =
                    JsonDocumentLoader.load(runtime, settingsSpec(file, 3, migrations));
            assertTrue(runtime.awaitWrites(TIMEOUT));

            assertEquals(3, outcome.loadedSchemaVersion());
            assertEquals("v1文本-m2-m3", outcome.value().label(), "应逐级执行 v1->v2->v3 迁移");
            assertTrue(outcome.persistent());

            Path versionBackup = file.resolveSibling("settings.json.v1.bak");
            assertTrue(Files.exists(versionBackup), "低版本迁移前必须复制为 .v<旧版本号>.bak");
            assertEquals(v1Content, Files.readString(versionBackup, StandardCharsets.UTF_8));

            String upgraded = Files.readString(file, StandardCharsets.UTF_8);
            assertTrue(upgraded.contains("\"schemaVersion\": 3"), "迁移结果应写回主文件");
            assertTrue(upgraded.contains("v1文本-m2-m3"));
        }
    }

    @Test
    void migrationVersionBackupFailureAbortsWithoutQuarantiningOrOverwritingOriginal() throws Exception {
        Path dataRoot = temp.resolve("data-version-backup-fail");
        Path file = dataRoot.resolve("settings.json");
        Files.createDirectories(dataRoot);
        String v1Content = "{\"schemaVersion\":1,\"theme\":\"DARK\",\"fontSize\":16,\"label\":\"原配置\"}";
        Files.writeString(file, v1Content, StandardCharsets.UTF_8);
        // 目标备份路径被目录占住，模拟磁盘满 / 权限不足导致复制 v1 备份失败
        Path versionBackup = file.resolveSibling("settings.json.v1.bak");
        Files.createDirectory(versionBackup);
        Files.writeString(versionBackup.resolve("blocker"), "x", StandardCharsets.UTF_8);

        AtomicBoolean writeAttempted = new AtomicBoolean(false);
        List<PersistenceNotice> notices = new ArrayList<>();
        JsonDocumentLoader.LoadOutcome<SampleSettings> outcome = JsonDocumentLoader.load(
                CLOCK, AppLog.disabled(), false,
                (target, content) -> writeAttempted.set(true),
                notices::add,
                settingsSpec(file, 2, Map.of(1, document -> document)));

        assertEquals(SampleSettings.defaults(), outcome.value(), "备份失败应中止迁移并回退默认值");
        assertFalse(outcome.persistent(), "备份失败时本次运行必须禁止写回该文件");
        assertFalse(writeAttempted.get(), "备份失败后不得写回迁移结果");
        assertEquals(v1Content, Files.readString(file, StandardCharsets.UTF_8),
                "原文件必须原样保留，不能被当作损坏文件隔离");
        assertEquals(0, findFilesMatching(dataRoot, "settings.json.corrupt-").size(),
                "备份失败不能触发损坏隔离");
        assertEquals(1, notices.size());
        PersistenceNotice notice = notices.get(0);
        assertEquals(PersistenceNotice.Kind.RECOVERED_OR_REPAIRED, notice.kind());
        assertTrue(notice.persistent(), "备份失败导致本次只读时必须持续提示");
        assertTrue(notice.isWarning());
        assertTrue(notice.summary().contains("备份失败") && notice.summary().contains("本次只读"));
        assertTrue(notice.detail().contains("原文件"));
    }

    @Test
    void higherSchemaVersionReadsBestEffortDisablesWriteBackAndEmitsPersistentNotice() throws Exception {
        Path dataRoot = temp.resolve("data");
        Path file = dataRoot.resolve("settings.json");
        Files.createDirectories(dataRoot);

        String newerVersion = """
                {
                  "schemaVersion": 2,
                  "theme": "DARK",
                  "fontSize": 18,
                  "label": "新版保留",
                  "futureSetting": true
                }
                """;
        Files.writeString(file, newerVersion, StandardCharsets.UTF_8);

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            JsonDocumentLoader.LoadOutcome<SampleSettings> outcome =
                    JsonDocumentLoader.load(runtime, settingsSpec(file, 1, Map.of()));
            assertTrue(runtime.awaitWrites(TIMEOUT));

            assertFalse(outcome.persistent(), "高版本文件本次运行不能写回，以免覆盖新版本字段");
            assertEquals(SampleTheme.DARK, outcome.value().theme());
            assertEquals(18, outcome.value().fontSize());
            assertEquals("新版保留", outcome.value().label());
            assertEquals(newerVersion, Files.readString(file, StandardCharsets.UTF_8));

            assertEquals(1, runtime.notices().size());
            PersistenceNotice notice = runtime.notices().get(0);
            assertEquals(PersistenceNotice.Kind.HIGHER_SCHEMA_VERSION, notice.kind());
            assertTrue(notice.persistent());
            assertTrue(notice.offerOpenDataDirectory());
        }
    }

    @Test
    void higherSchemaVersionWithIncompatibleTopLevelStructureIsNotQuarantinedOrOverwritten() throws Exception {
        Path dataRoot = temp.resolve("data-higher-incompatible");
        Path file = dataRoot.resolve("repositories.json");
        Files.createDirectories(dataRoot);
        String futureLayout = "{\"schemaVersion\":9,\"items\":[{\"id\":\"1\"}]}";
        Files.writeString(file, futureLayout, StandardCharsets.UTF_8);

        JsonDocumentLoader.JsonDocumentSpec<List<String>> strictListSpec = new JsonDocumentLoader.JsonDocumentSpec<>(
                file, "仓库列表", "空列表", 1, Map.of(),
                (root, ctx) -> {
                    if (!root.has("repositories")) {
                        throw new IllegalStateException("repositories 缺失");
                    }
                    return List.of();
                },
                List::of,
                items -> "{\"schemaVersion\":1,\"repositories\":[]}",
                JsonDocumentLoader.ValidationMode.LIST
        );

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            JsonDocumentLoader.LoadOutcome<List<String>> outcome = JsonDocumentLoader.load(runtime, strictListSpec);
            assertTrue(runtime.awaitWrites(TIMEOUT));

            assertFalse(outcome.persistent());
            assertEquals(List.of(), outcome.value());
            assertEquals(futureLayout, Files.readString(file, StandardCharsets.UTF_8), "高版本原文件不得被改写或移走");
            assertEquals(0, findFilesMatching(dataRoot, "repositories.json.corrupt-").size());
            assertEquals(PersistenceNotice.Kind.HIGHER_SCHEMA_VERSION, runtime.notices().get(0).kind());
        }
    }

    @Test
    void rejectsNonObjectOrTrailingTokensAsCorruptAndRecoversFromBackup() throws Exception {
        Path dataRoot = temp.resolve("data");
        Path file = dataRoot.resolve("settings.json");
        Path backup = AtomicFileWriter.backupFileFor(file);
        Files.createDirectories(dataRoot);

        Files.writeString(file, "{\"schemaVersion\":1,\"theme\":\"LIGHT\",\"fontSize\":14,\"label\":\"ok\"} extra",
                StandardCharsets.UTF_8);
        Files.writeString(backup, "{\"schemaVersion\":1,\"theme\":\"DARK\",\"fontSize\":15,\"label\":\"备份\"}",
                StandardCharsets.UTF_8);

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            JsonDocumentLoader.LoadOutcome<SampleSettings> outcome =
                    JsonDocumentLoader.load(runtime, settingsSpec(file, 1, Map.of()));
            assertTrue(runtime.awaitWrites(TIMEOUT));

            assertEquals("备份", outcome.value().label());
            assertEquals(1, findFilesMatching(dataRoot, "settings.json.corrupt-").size());
        }
    }

    @Test
    void disablesPersistenceWhenCorruptBackupCopyFailsBeforeSkippingInvalidListRecords() throws Exception {
        Path dataRoot = temp.resolve("data-copy-fail");
        Path file = dataRoot.resolve("repositories.json");
        Files.createDirectories(dataRoot);
        String original = """
                {
                  "schemaVersion": 1,
                  "items": ["valid", 123]
                }
                """;
        Files.writeString(file, original, StandardCharsets.UTF_8);

        JsonDocumentLoader.JsonDocumentSpec<List<String>> listSpec = new JsonDocumentLoader.JsonDocumentSpec<>(
                file, "仓库列表", "空列表", 2,
                Map.of(1, doc -> doc),
                (root, ctx) -> {
                    List<String> valid = new ArrayList<>();
                    for (var el : root.getAsJsonArray("items")) {
                        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                            valid.add(el.getAsString());
                        } else {
                            ctx.markRecordSkipped("非法元素");
                        }
                    }
                    return List.copyOf(valid);
                },
                List::of,
                items -> "{\"schemaVersion\":2,\"items\":[]}",
                JsonDocumentLoader.ValidationMode.LIST
        );

        AtomicBoolean writeAttempted = new AtomicBoolean(false);
        List<PersistenceNotice> notices = new ArrayList<>();
        JsonDocumentLoader.LoadOutcome<List<String>> outcome = JsonDocumentLoader.load(
                CLOCK, AppLog.disabled(), false,
                (target, content) -> writeAttempted.set(true),
                notices::add,
                (src, dst, move) -> { throw new IOException("模拟复制 .corrupt 失败"); },
                listSpec);

        assertEquals(List.of("valid"), outcome.value(), "有效记录仍可加载到内存使用");
        assertFalse(outcome.persistent(), "跳过前复制 .corrupt 失败时，必须禁止本次写回，防止覆盖坏记录原文");
        assertFalse(writeAttempted.get(), "复制 .corrupt 失败时，迁移结果也不得覆盖写回原文件");
        assertEquals(original, Files.readString(file, StandardCharsets.UTF_8));
        assertEquals(1, notices.size());
        PersistenceNotice notice = notices.get(0);
        assertTrue(notice.persistent(), "备份失败导致本次禁写时，界面提示必须持续显示");
        assertTrue(notice.isWarning(), "备份失败触发禁写降级应以警告样式展示");
        assertTrue(notice.summary().contains("备份失败") && notice.summary().contains("本次只读"));
        assertTrue(notice.detail().contains("不会写回"));
    }

    @Test
    void disablesPersistenceAndEmitsPersistentWarningWhenQuarantineFailsInWritableMode() throws Exception {
        Path dataRoot = temp.resolve("data-quarantine-fail");
        Path file = dataRoot.resolve("settings.json");
        Path backup = AtomicFileWriter.backupFileFor(file);
        Files.createDirectories(dataRoot);
        String brokenMain = "{ 坏掉的原文件";
        String validBackup = "{\"schemaVersion\":1,\"theme\":\"DARK\",\"fontSize\":16,\"label\":\"从备份恢复\"}";
        Files.writeString(file, brokenMain, StandardCharsets.UTF_8);
        Files.writeString(backup, validBackup, StandardCharsets.UTF_8);

        AtomicBoolean writeAttempted = new AtomicBoolean(false);
        List<PersistenceNotice> notices = new ArrayList<>();
        JsonDocumentLoader.LoadOutcome<SampleSettings> recoveredOutcome = JsonDocumentLoader.load(
                CLOCK, AppLog.disabled(), false,
                (target, content) -> writeAttempted.set(true),
                notices::add,
                (src, dst, move) -> { throw new IOException("模拟改名隔离失败"); },
                settingsSpec(file, 1, Map.of()));

        assertEquals("从备份恢复", recoveredOutcome.value().label());
        assertFalse(recoveredOutcome.persistent(), "隔离失败时本次运行必须禁止写回");
        assertFalse(writeAttempted.get(), "隔离失败时不得写回主文件");
        assertEquals(brokenMain, Files.readString(file, StandardCharsets.UTF_8));
        assertEquals(1, notices.size());
        PersistenceNotice recoveredNotice = notices.get(0);
        assertTrue(recoveredNotice.persistent(), "可写状态下隔离失败禁写应持续警示");
        assertTrue(recoveredNotice.isWarning());
        assertTrue(recoveredNotice.summary().contains("本次只读"));
        assertFalse(recoveredNotice.detail().contains("只读状态下未改名"), "非只读模式不应误称只读状态下未改名");
        assertTrue(recoveredNotice.detail().contains("不会写回"));

        // 无可用备份且隔离失败时同样持续警示且禁写
        Files.delete(backup);
        notices.clear();
        JsonDocumentLoader.LoadOutcome<SampleSettings> fallbackOutcome = JsonDocumentLoader.load(
                CLOCK, AppLog.disabled(), false,
                (target, content) -> writeAttempted.set(true),
                notices::add,
                (src, dst, move) -> { throw new IOException("模拟改名隔离失败"); },
                settingsSpec(file, 1, Map.of()));

        assertEquals(SampleSettings.defaults(), fallbackOutcome.value());
        assertFalse(fallbackOutcome.persistent());
        assertFalse(writeAttempted.get());
        assertEquals(1, notices.size());
        PersistenceNotice fallbackNotice = notices.get(0);
        assertTrue(fallbackNotice.persistent());
        assertTrue(fallbackNotice.isWarning());
        assertTrue(fallbackNotice.summary().contains("本次只读"));
        assertTrue(fallbackNotice.detail().contains("不会写回"));
    }

    @Test
    void fieldsWithFallbackCoverDoubleAndOptionalStringForSettingsFiles() {
        JsonObject root = JsonFieldReader.parseStrictObject("""
                {
                  "gitExecutable": "C:\\\\Program Files\\\\Git\\\\bin\\\\git.exe",
                  "nullBrowseDir": null,
                  "blankExecutable": "",
                  "windowX": 120.5,
                  "windowY": null,
                  "badWindowY": "120",
                  "historySplit": 0.7,
                  "badSplit": 0.95,
                  "nanSplit": "NaN"
                }
                """);
        List<String> repairs = new ArrayList<>();

        assertEquals("C:\\Program Files\\Git\\bin\\git.exe",
                JsonFieldReader.optionalStringWithFallback(root, "gitExecutable", 1, 1024, null, repairs::add));
        assertNull(JsonFieldReader.optionalStringWithFallback(root, "nullBrowseDir", 1, 1024, null, repairs::add));
        assertNull(JsonFieldReader.optionalStringWithFallback(root, "missingKey", 1, 1024, null, repairs::add));
        assertEquals(0, repairs.size(), "缺失或 null 的可选字段不应算作修复");

        assertNull(JsonFieldReader.optionalStringWithFallback(root, "blankExecutable", 1, 1024, null, repairs::add));
        assertEquals(120.5, JsonFieldReader.optionalDoubleWithFallback(root, "windowX", repairs::add));
        assertNull(JsonFieldReader.optionalDoubleWithFallback(root, "windowY", repairs::add));
        assertNull(JsonFieldReader.optionalDoubleWithFallback(root, "badWindowY", repairs::add));
        assertEquals(0.7, JsonFieldReader.doubleInRangeWithFallback(root, "historySplit", 0.3, 0.8, 0.65, repairs::add));
        assertEquals(0.65, JsonFieldReader.doubleInRangeWithFallback(root, "badSplit", 0.3, 0.8, 0.65, repairs::add));
        assertEquals(0.65, JsonFieldReader.doubleInRangeWithFallback(root, "nanSplit", 0.3, 0.8, 0.65, repairs::add));
        assertEquals(4, repairs.size(), "空字符串、非数字坐标与超界比例均应记为修复");
    }

    private static JsonDocumentLoader.JsonDocumentSpec<SampleSettings> settingsSpec(
            Path file, int currentVersion, Map<Integer, SchemaMigration> migrations) {
        return new JsonDocumentLoader.JsonDocumentSpec<>(
                file,
                "设置",
                "默认设置",
                currentVersion,
                migrations,
                (root, ctx) -> {
                    SampleSettings defaults = SampleSettings.defaults();
                    SampleTheme theme = JsonFieldReader.enumWithFallback(
                            root, "theme", SampleTheme.class, defaults.theme(),
                            reason -> ctx.markFieldRepaired("theme: " + reason));
                    int fontSize = JsonFieldReader.intInRangeWithFallback(
                            root, "fontSize", 12, 20, defaults.fontSize(),
                            reason -> ctx.markFieldRepaired("fontSize: " + reason));
                    String label = JsonFieldReader.stringWithFallback(
                            root, "label", 1, 50, defaults.label(),
                            reason -> ctx.markFieldRepaired("label: " + reason));
                    return new SampleSettings(ctx.targetSchemaVersion(), theme, fontSize, label);
                },
                SampleSettings::defaults,
                GitVizJson::toJson,
                JsonDocumentLoader.ValidationMode.SETTINGS
        );
    }

    private static List<Path> findFilesMatching(Path dir, String prefix) throws IOException {
        try (Stream<Path> entries = Files.list(dir)) {
            return entries
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().startsWith(prefix))
                    .toList();
        }
    }
}
