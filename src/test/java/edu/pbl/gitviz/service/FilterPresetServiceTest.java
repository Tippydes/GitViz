package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.ActiveTab;
import edu.pbl.gitviz.model.FilterPreset;
import edu.pbl.gitviz.model.FilterPresetRules;
import edu.pbl.gitviz.model.RangeType;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.persistence.DataDirectory;
import edu.pbl.gitviz.persistence.FilterPresetStore;
import edu.pbl.gitviz.persistence.RepositoryStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FilterPresetServiceTest {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-11-02T02:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @TempDir
    Path temp;

    @Test
    void relativePresetRecalculatesDatesAgainstDifferentTodays() throws Exception {
        try (PersistenceService persistence = PersistenceService.open(temp.resolve("data"), CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryRecord repo = registerRepo(registry, temp.resolve("仓库"));
            FilterPresetService service = FilterPresetService.open(persistence, registry);

            FilterSnapshot snapshot = new FilterSnapshot(
                    List.of("zhang@example.com"), RangeType.LAST_30_DAYS, null, null, null, false);
            FilterPreset saved = service.save(new FilterPresetService.SaveRequest(
                    repo.repoId(), "近一月-张同学", snapshot, false, false)).preset();

            FilterState state = new FilterState();
            List<Authors.Summary> authors = List.of(new Authors.Summary("zhang@example.com", "张同学", 5));
            FilterPresetService.ApplyResult applied = service.apply(saved, authors, state);
            assertTrue(applied.missingAuthorEmails().isEmpty());

            FilterCriteria day1 = state.criteria(LocalDate.parse("2026-11-02"));
            assertEquals(LocalDate.parse("2026-10-03"), day1.from());
            assertEquals(LocalDate.parse("2026-11-02"), day1.to());

            FilterCriteria day2 = state.criteria(LocalDate.parse("2026-12-02"));
            assertEquals(LocalDate.parse("2026-11-02"), day2.from());
            assertEquals(LocalDate.parse("2026-12-02"), day2.to());
        }
    }

    @Test
    void applyingPresetIgnoresAbsentAuthorsAndReportsMissingEmails() throws Exception {
        try (PersistenceService persistence = PersistenceService.open(temp.resolve("data"), CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryRecord repo = registerRepo(registry, temp.resolve("仓库"));
            FilterPresetService service = FilterPresetService.open(persistence, registry);

            FilterPreset saved = service.save(new FilterPresetService.SaveRequest(
                    repo.repoId(),
                    "两位作者",
                    new FilterSnapshot(List.of("alice@example.com", "gone@example.com"),
                            RangeType.CUSTOM, LocalDate.parse("2026-10-01"), LocalDate.parse("2026-10-20"),
                            "fix", true),
                    false, false)).preset();

            FilterState state = new FilterState();
            List<Authors.Summary> currentAuthors = List.of(new Authors.Summary("alice@example.com", "Alice", 3));
            FilterPresetService.ApplyResult result = service.apply(saved, currentAuthors, state);

            assertEquals(List.of("gone@example.com"), result.missingAuthorEmails());
            assertEquals(Set.of("alice@example.com"), Set.copyOf(state.authorEmails()));
            assertEquals(DateRange.CUSTOM, state.dateRangeProperty().get());
            assertEquals(LocalDate.parse("2026-10-01"), state.startDateProperty().get());
            assertEquals(LocalDate.parse("2026-10-20"), state.endDateProperty().get());
            assertEquals("fix", state.keywordProperty().get());
            assertTrue(state.includeMergesProperty().get());
        }
    }

    @Test
    void rejectsTwentyFirstPresetAndAllowsOverwriteKeepingCountAndDefaultStatus() throws Exception {
        try (PersistenceService persistence = PersistenceService.open(temp.resolve("data"), CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryRecord repo = registerRepo(registry, temp.resolve("仓库"));
            FilterPresetService service = FilterPresetService.open(persistence, registry);

            FilterSnapshot base = new FilterSnapshot(List.of(), RangeType.LAST_7_DAYS, null, null, null, false);
            FilterPreset first = service.save(new FilterPresetService.SaveRequest(
                    repo.repoId(), "方案-1", base, false, true)).preset();
            for (int i = 2; i <= FilterPresetRules.MAX_PRESETS_PER_REPO; i++) {
                service.save(new FilterPresetService.SaveRequest(
                        repo.repoId(), "方案-" + i, base, false, false));
            }
            assertTrue(service.isAtLimit(repo.repoId()));
            assertEquals(20, service.forRepository(repo.repoId()).size());

            assertThrows(IllegalArgumentException.class, () -> service.save(new FilterPresetService.SaveRequest(
                    repo.repoId(), "方案-21", base, false, false)));

            // 不勾选覆盖时重名也应拒绝
            assertThrows(IllegalArgumentException.class, () -> service.save(new FilterPresetService.SaveRequest(
                    repo.repoId(), "方案-1", base, false, false)));

            // 勾选覆盖：达到 20 上限时允许覆盖，数量仍为 20；且未勾选设为默认时保留原默认不变
            FilterSnapshot updatedSnapshot = new FilterSnapshot(
                    List.of("a@example.com"), RangeType.LAST_90_DAYS, null, null, "refactor", true);
            FilterPresetService.SaveResult overwritten = service.save(new FilterPresetService.SaveRequest(
                    repo.repoId(), "  方案-1 ", updatedSnapshot, true, false));

            assertTrue(overwritten.overwritten());
            assertTrue(overwritten.isDefault(), "原默认方案被覆盖且未勾选设默认时，保持默认不变");
            assertEquals(first.presetId(), overwritten.preset().presetId());
            assertEquals(20, service.forRepository(repo.repoId()).size());
            assertEquals(first.presetId(), registry.findById(repo.repoId()).orElseThrow().defaultPresetId());
        }
    }

    @Test
    void deletingDefaultPresetClearsDefaultPresetIdBeforeRemovingPreset() throws Exception {
        Path dataRoot = temp.resolve("data");
        String repoId;
        String presetId;
        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryRecord repo = registerRepo(registry, temp.resolve("仓库"));
            repoId = repo.repoId();
            FilterPresetService service = FilterPresetService.open(persistence, registry);
            presetId = service.save(new FilterPresetService.SaveRequest(
                    repoId, "默认方案",
                    new FilterSnapshot(List.of(), RangeType.LAST_30_DAYS, null, null, null, false),
                    false, true)).preset().presetId();

            assertEquals(presetId, registry.findById(repoId).orElseThrow().defaultPresetId());

            FilterPresetService.DeleteResult deleted = service.delete(repoId, presetId);
            assertTrue(deleted.removed());
            assertTrue(deleted.wasDefault());
            assertTrue(deleted.persisted());
            assertNull(registry.findById(repoId).orElseThrow().defaultPresetId());
            assertTrue(service.forRepository(repoId).isEmpty());
            assertTrue(persistence.awaitWrites(TIMEOUT));
        }

        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            FilterPresetService service = FilterPresetService.open(persistence, registry);
            assertNull(registry.findById(repoId).orElseThrow().defaultPresetId());
            assertTrue(service.forRepository(repoId).isEmpty());
        }
    }

    @Test
    void repairsDanglingAndCrossRepositoryDefaultPresetIdsOnLoadAndPersistsOnNextSave() throws Exception {
        Path dataRoot = temp.resolve("data-repair");
        String repoAId;
        String repoBId;
        String presetInBId;

        // 构造：repoA 指向不存在的 UUID；repoB 原本合法，随后手工把 repoA 改指 repoB 的方案
        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryRecord repoA = registerRepo(registry, temp.resolve("仓A"));
            RepositoryRecord repoB = registerRepo(registry, temp.resolve("仓B"));
            repoAId = repoA.repoId();
            repoBId = repoB.repoId();

            FilterPresetService service = FilterPresetService.open(persistence, registry);
            presetInBId = service.save(new FilterPresetService.SaveRequest(
                    repoBId, "B的方案",
                    new FilterSnapshot(List.of(), RangeType.LAST_7_DAYS, null, null, null, false),
                    false, true)).preset().presetId();

            // 制造：repoA 指向属于 repoB 的 presetInBId，repoB 指向不存在的 UUID
            registry.setDefaultPreset(repoAId, presetInBId);
            registry.setDefaultPreset(repoBId, UUID.randomUUID().toString());
            assertTrue(persistence.awaitWrites(TIMEOUT));
        }

        // 重启加载：在内存中修复两个悬空/跨仓引用，但不立刻触发写盘；直到下次写 repositories.json 时写回 null
        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            assertEquals(presetInBId, registry.findById(repoAId).orElseThrow().defaultPresetId());

            FilterPresetService service = FilterPresetService.open(persistence, registry);

            assertNull(registry.findById(repoAId).orElseThrow().defaultPresetId(), "跨仓库的 defaultPresetId 应修复为 null");
            assertNull(registry.findById(repoBId).orElseThrow().defaultPresetId(), "找不到的 defaultPresetId 应修复为 null");
            assertTrue(service.defaultPresetFor(repoAId).isEmpty());
            assertTrue(service.defaultPresetFor(repoBId).isEmpty());

            // 触发一次正常的 repositories.json 保存（如切换子页）
            registry.updateLastActiveTab(repoAId, ActiveTab.STATS);
            assertTrue(persistence.awaitWrites(TIMEOUT));
        }

        // 再次直接读取 RepositoryStore，确认磁盘上已写回 null
        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK)) {
            RepositoryStore reloaded = RepositoryStore.load(persistence.runtime());
            assertNull(reloaded.findById(repoAId).orElseThrow().defaultPresetId());
            assertNull(reloaded.findById(repoBId).orElseThrow().defaultPresetId());
        }
    }

    @Test
    void orphanPresetsAreHiddenButPreservedOnDisk() throws Exception {
        Path dataRoot = temp.resolve("data-orphan");
        String orphanRepoId = UUID.randomUUID().toString();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        FilterPreset orphan = new FilterPreset(
                UUID.randomUUID().toString(), orphanRepoId, "孤儿方案",
                List.of(), RangeType.LAST_7_DAYS, null, null, null, false, now, now);

        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            FilterPresetStore direct = FilterPresetStore.load(persistence.runtime());
            direct.put(orphan);
            assertTrue(persistence.awaitWrites(TIMEOUT));

            FilterPresetService service = FilterPresetService.open(persistence, registry);
            assertTrue(service.forRepository(orphanRepoId).isEmpty(), "孤儿方案不显示");
            assertTrue(service.findById(orphanRepoId, orphan.presetId()).isEmpty());
            assertTrue(service.findByName(orphanRepoId, orphan.name()).isEmpty());
        }

        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK)) {
            FilterPresetStore reloaded = FilterPresetStore.load(persistence.runtime());
            assertEquals(List.of(orphan), reloaded.presets(), "孤儿方案不删除");
        }
    }

    @Test
    void doesNotWriteDefaultPresetIdToRepositoriesWhenPresetsFileIsHigherVersion() throws Exception {
        Path dataRoot = temp.resolve("data-mixed-ro");
        Files.createDirectories(dataRoot);
        Files.writeString(new DataDirectory(dataRoot).filterPresetsFile(), """
                {
                  "schemaVersion": 99,
                  "presets": []
                }
                """, StandardCharsets.UTF_8);

        String repoId;
        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence)) {
            RepositoryRecord repo = registerRepo(registry, temp.resolve("仓库"));
            repoId = repo.repoId();
            FilterPresetService service = FilterPresetService.open(persistence, registry);

            assertFalse(service.canPersist());
            assertFalse(service.canPersistDefault());

            FilterPresetService.SaveResult result = service.save(new FilterPresetService.SaveRequest(
                    repoId, "高版本不可写",
                    new FilterSnapshot(List.of(), RangeType.LAST_7_DAYS, null, null, null, false),
                    false, true));

            assertFalse(result.persisted());
            assertFalse(result.isDefault());
            assertNull(registry.findById(repoId).orElseThrow().defaultPresetId());
            assertTrue(persistence.awaitWrites(TIMEOUT));
        }

        try (PersistenceService persistence = PersistenceService.open(dataRoot, CLOCK)) {
            RepositoryStore reloaded = RepositoryStore.load(persistence.runtime());
            assertNull(reloaded.findById(repoId).orElseThrow().defaultPresetId(),
                    "filter_presets.json 不可写时不能把悬空 defaultPresetId 写入 repositories.json");
        }
    }

    private static RepositoryRecord registerRepo(RepositoryRegistry registry, Path path) {
        RepositoryRecord record = RepositoryRecord.firstOpened(
                UUID.randomUUID(), path.toAbsolutePath().normalize(), "a".repeat(40), 1, OffsetDateTime.now(CLOCK));
        registry.recordOpened(record);
        return record;
    }
}
