package edu.pbl.gitviz.persistence;

import edu.pbl.gitviz.model.FilterPreset;
import edu.pbl.gitviz.model.FilterPresetRules;
import edu.pbl.gitviz.model.PersistenceNotice;
import edu.pbl.gitviz.model.RangeType;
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
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FilterPresetStoreTest {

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
    void roundTripKeepsRelativeAndCustomPresetsAndNullFields() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        FilterPresetStore store = FilterPresetStore.load(data, executor(), CLOCK);
        String repoId = UUID.randomUUID().toString();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);

        FilterPreset relative = new FilterPreset(
                UUID.randomUUID().toString(), repoId, "近一月-张同学",
                List.of("zhang@example.com"), RangeType.LAST_30_DAYS,
                null, null, null, false, now, now);
        FilterPreset custom = new FilterPreset(
                UUID.randomUUID().toString(), repoId, "课设冲刺期",
                List.of(), RangeType.CUSTOM,
                LocalDate.parse("2026-10-01"), LocalDate.parse("2026-10-28"),
                "feat", true, now, now);

        store.put(relative);
        store.put(custom);
        awaitWrites();

        String json = GitVizJson.readString(data.filterPresetsFile());
        assertTrue(json.contains("\"schemaVersion\": 1"));
        assertTrue(json.contains("\"dateFrom\": null"));
        assertTrue(json.contains("\"keyword\": null"));
        assertTrue(json.contains("\"dateFrom\": \"2026-10-01\""));
        assertTrue(json.contains("近一月-张同学"));

        FilterPresetStore reloaded = FilterPresetStore.load(data, executor(), CLOCK);
        assertEquals(List.of(relative, custom), reloaded.presets());
        assertEquals(custom, reloaded.findByName(repoId, "  课设冲刺期 ").orElseThrow());
    }

    @Test
    void skipsCustomMissingDatesReversedDatesAndDuplicatesAfterCorruptBackup() throws Exception {
        Path dataRoot = temp.resolve("data-invalid");
        Files.createDirectories(dataRoot);
        Path file = new DataDirectory(dataRoot).filterPresetsFile();
        String repoId = UUID.randomUUID().toString();
        String validId = UUID.randomUUID().toString();
        String paddedBoundaryId = UUID.randomUUID().toString();
        String futureEnumId = UUID.randomUUID().toString();
        String json = """
                {
                  "schemaVersion": 1,
                  "presets": [
                    {
                      "presetId": "%s",
                      "repoId": "%s",
                      "name": "自定义缺结束日",
                      "authorEmails": [],
                      "rangeType": "CUSTOM",
                      "dateFrom": "2026-10-01",
                      "dateTo": null,
                      "keyword": null,
                      "includeMerges": false,
                      "createdAt": "2026-10-20T20:11:05+08:00",
                      "updatedAt": "2026-10-20T20:11:05+08:00"
                    },
                    {
                      "presetId": "%s",
                      "repoId": "%s",
                      "name": "自定义日期倒挂",
                      "authorEmails": [],
                      "rangeType": "CUSTOM",
                      "dateFrom": "2026-10-28",
                      "dateTo": "2026-10-01",
                      "keyword": null,
                      "includeMerges": false,
                      "createdAt": "2026-10-20T20:11:05+08:00",
                      "updatedAt": "2026-10-20T20:11:05+08:00"
                    },
                    {
                      "presetId": "%s",
                      "repoId": "%s",
                      "name": "合法方案",
                      "authorEmails": ["Zhang@Example.com"],
                      "rangeType": "LAST_7_DAYS",
                      "dateFrom": null,
                      "dateTo": null,
                      "keyword": null,
                      "includeMerges": false,
                      "createdAt": "2026-10-20T20:11:05+08:00",
                      "updatedAt": "2026-10-20T20:11:05+08:00"
                    },
                    {
                      "presetId": "%s",
                      "repoId": "%s",
                      "name": "  合法方案  ",
                      "authorEmails": [],
                      "rangeType": "ALL",
                      "dateFrom": null,
                      "dateTo": null,
                      "keyword": null,
                      "includeMerges": false,
                      "createdAt": "2026-10-20T20:11:05+08:00",
                      "updatedAt": "2026-10-20T20:11:05+08:00"
                    },
                    {
                      "presetId": "%s",
                      "repoId": "%s",
                      "name": "  %s  ",
                      "authorEmails": [],
                      "rangeType": "ALL",
                      "dateFrom": null,
                      "dateTo": null,
                      "keyword": "  %s  ",
                      "includeMerges": false,
                      "createdAt": "2026-10-20T20:11:05+08:00",
                      "updatedAt": "2026-10-20T20:11:05+08:00"
                    },
                    {
                      "presetId": "%s",
                      "repoId": "%s",
                      "name": "未知枚举回退",
                      "authorEmails": [],
                      "rangeType": "LAST_365_DAYS",
                      "dateFrom": null,
                      "dateTo": null,
                      "keyword": null,
                      "includeMerges": false,
                      "createdAt": "2026-10-20T20:11:05+08:00",
                      "updatedAt": "2026-10-20T20:11:05+08:00"
                    }
                  ]
                }
                """.formatted(
                UUID.randomUUID(), repoId,
                UUID.randomUUID(), repoId,
                validId, repoId,
                UUID.randomUUID(), repoId,
                paddedBoundaryId, repoId, "字".repeat(30), "关".repeat(100),
                futureEnumId, repoId);
        Files.writeString(file, json, StandardCharsets.UTF_8);

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            FilterPresetStore store = FilterPresetStore.load(runtime);
            assertEquals(3, store.presets().size(), "无效与同名记录应跳过，去空白后恰好满额与未知枚举应保留");
            assertEquals("合法方案", store.findById(validId).orElseThrow().name());
            assertEquals(List.of("zhang@example.com"), store.findById(validId).orElseThrow().authorEmails());
            assertEquals("字".repeat(30), store.findById(paddedBoundaryId).orElseThrow().name());
            assertEquals("关".repeat(100), store.findById(paddedBoundaryId).orElseThrow().keyword());
            assertEquals(RangeType.ALL, store.findById(futureEnumId).orElseThrow().rangeType());
            assertNull(store.findById(futureEnumId).orElseThrow().dateFrom());
            assertEquals(1, findCorruptCopies(dataRoot).size());
        }
    }

    @Test
    void enforcesTwentyPresetsPerRepositoryAndAllowsOverwritingAtLimit() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data-cap"));
        data.createIfMissing();
        FilterPresetStore store = FilterPresetStore.load(data, executor(), CLOCK);
        String repoId = UUID.randomUUID().toString();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);

        FilterPreset first = null;
        for (int i = 1; i <= FilterPresetRules.MAX_PRESETS_PER_REPO; i++) {
            FilterPreset p = new FilterPreset(
                    UUID.randomUUID().toString(), repoId, "方案-" + i,
                    List.of(), RangeType.LAST_7_DAYS, null, null, null, false, now, now);
            if (i == 1) {
                first = p;
            }
            store.put(p);
        }
        assertEquals(20, store.forRepository(repoId).size());

        FilterPreset twentyFirst = new FilterPreset(
                UUID.randomUUID().toString(), repoId, "第21个",
                List.of(), RangeType.LAST_7_DAYS, null, null, null, false, now, now);
        assertThrows(IllegalArgumentException.class, () -> store.put(twentyFirst));

        // 同名覆盖（复用原 presetId）在达到 20 上限时仍应成功，且总数保持 20
        FilterPreset overwritten = first.overwritten(
                List.of("a@example.com"), RangeType.LAST_30_DAYS, null, null, "fix", true, now.plusMinutes(5));
        store.put(overwritten);
        awaitWrites();

        assertEquals(20, store.forRepository(repoId).size());
        assertEquals("fix", store.findById(first.presetId()).orElseThrow().keyword());

        // 另一个仓库仍可独立保存方案
        String otherRepoId = UUID.randomUUID().toString();
        store.put(new FilterPreset(
                UUID.randomUUID().toString(), otherRepoId, "方案-1",
                List.of(), RangeType.LAST_7_DAYS, null, null, null, false, now, now));
        assertEquals(1, store.forRepository(otherRepoId).size());
    }

    @Test
    void recoversFromBackupWhenMainFileIsCorrupted() throws Exception {
        Path dataRoot = temp.resolve("data-corrupt");
        Files.createDirectories(dataRoot);
        DataDirectory data = new DataDirectory(dataRoot);
        String repoId = UUID.randomUUID().toString();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        FilterPreset preset = new FilterPreset(
                UUID.randomUUID().toString(), repoId, "备份恢复",
                List.of(), RangeType.LAST_7_DAYS, null, null, null, false, now, now);

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            FilterPresetStore store = FilterPresetStore.load(runtime);
            store.put(preset);
            assertTrue(runtime.awaitWrites(TIMEOUT));
        }

        // 先写一次触发 .bak 存在，再破坏主文件
        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            FilterPresetStore store = FilterPresetStore.load(runtime);
            store.put(preset.overwritten(List.of(), RangeType.LAST_30_DAYS, null, null, "v2", false,
                    now.plusMinutes(1)));
            assertTrue(runtime.awaitWrites(TIMEOUT));
        }
        Files.writeString(data.filterPresetsFile(), "{ 截断损坏", StandardCharsets.UTF_8);

        try (PersistenceRuntime runtime = PersistenceRuntime.open(dataRoot, CLOCK)) {
            FilterPresetStore recovered = FilterPresetStore.load(runtime);
            assertEquals(1, recovered.presets().size());
            assertEquals("备份恢复", recovered.presets().get(0).name());
            assertEquals(PersistenceNotice.Kind.RECOVERED_OR_REPAIRED, runtime.notices().get(0).kind());
        }
    }

    @Test
    void deleteForRepositoryRemovesOnlyThatRepositorysPresets() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        FilterPresetStore store = FilterPresetStore.load(data, executor(), CLOCK);

        String removedRepo = UUID.randomUUID().toString();
        String keptRepo = UUID.randomUUID().toString();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        FilterPreset p1 = presetIn(removedRepo, "方案一", now);
        FilterPreset p2 = presetIn(removedRepo, "方案二", now);
        FilterPreset kept = presetIn(keptRepo, "保留", now);
        store.put(p1);
        store.put(p2);
        store.put(kept);
        awaitWrites();

        assertEquals(2, store.deleteForRepository(removedRepo));
        awaitWrites();

        assertEquals(List.of(kept), store.presets());
        assertTrue(store.findById(p1.presetId()).isEmpty());
        assertTrue(store.findByName(removedRepo, "方案一").isEmpty(), "同名索引也要一起清掉");
        assertEquals(Optional.of(kept), store.findByName(keptRepo, "保留"));
        assertEquals(0, store.deleteForRepository(removedRepo));

        FilterPresetStore reloaded = FilterPresetStore.load(data, executor(), CLOCK);
        assertEquals(List.of(kept), reloaded.presets());
    }

    private static FilterPreset presetIn(String repoId, String name, OffsetDateTime now) {
        return new FilterPreset(UUID.randomUUID().toString(), repoId, name, List.of(),
                RangeType.LAST_7_DAYS, null, null, null, false, now, now);
    }

    private static List<Path> findCorruptCopies(Path dir) throws IOException {
        try (Stream<Path> entries = Files.list(dir)) {
            return entries
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().startsWith("filter_presets.json.corrupt-"))
                    .toList();
        }
    }

    private PersistenceExecutor executor() {
        if (executor == null) {
            executor = new PersistenceExecutor();
        }
        return executor;
    }

    private void awaitWrites() {
        try {
            assertTrue(executor().awaitIdle(TIMEOUT), "等待写盘超时");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
