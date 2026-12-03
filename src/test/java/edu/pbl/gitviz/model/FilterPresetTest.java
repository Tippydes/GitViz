package edu.pbl.gitviz.model;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FilterPresetTest {

    private static final OffsetDateTime CREATED = OffsetDateTime.parse("2026-10-20T20:11:05+08:00");

    @Test
    void normalizesBlankKeywordAndMakesAuthorEmailsImmutable() {
        FilterPreset preset = new FilterPreset(
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString(),
                "  近一月-张同学  ",
                List.of("Zhang@Example.com"),
                RangeType.LAST_30_DAYS,
                null,
                null,
                "   ",
                false,
                CREATED,
                CREATED);

        assertEquals("近一月-张同学", preset.name());
        assertEquals(List.of("zhang@example.com"), preset.authorEmails());
        assertNull(preset.keyword());
        assertThrows(UnsupportedOperationException.class, () -> preset.authorEmails().clear());
    }

    @Test
    void rejectsInvalidDatesAndReversedTimestamps() {
        String id = UUID.randomUUID().toString();
        String repoId = UUID.randomUUID().toString();
        LocalDate from = LocalDate.parse("2026-10-01");
        LocalDate to = LocalDate.parse("2026-10-28");

        assertThrows(IllegalArgumentException.class, () -> new FilterPreset(
                id, repoId, "缺日期", List.of(), RangeType.CUSTOM, from, null, null, false, CREATED, CREATED));
        assertThrows(IllegalArgumentException.class, () -> new FilterPreset(
                id, repoId, "日期倒挂", List.of(), RangeType.CUSTOM, to, from, null, false, CREATED, CREATED));
        assertThrows(IllegalArgumentException.class, () -> new FilterPreset(
                id, repoId, "非自定义带日期", List.of(), RangeType.LAST_7_DAYS, from, to, null, false, CREATED, CREATED));
        assertThrows(IllegalArgumentException.class, () -> new FilterPreset(
                id, repoId, "时间倒挂", List.of(), RangeType.ALL, null, null, null, false, CREATED,
                CREATED.minusSeconds(1)));
    }

    @Test
    void overwrittenPreservesIdentityAndCreatedAtWhileUpdatingCriteria() {
        FilterPreset original = new FilterPreset(
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString(),
                "我的方案",
                List.of("a@example.com"),
                RangeType.LAST_30_DAYS,
                null,
                null,
                "fix",
                false,
                CREATED,
                CREATED);

        OffsetDateTime editedAt = CREATED.plusDays(2);
        FilterPreset updated = original.overwritten(
                List.of("b@example.com"),
                RangeType.CUSTOM,
                LocalDate.parse("2026-10-01"),
                LocalDate.parse("2026-10-20"),
                "feat",
                true,
                editedAt);

        assertEquals(original.presetId(), updated.presetId());
        assertEquals(original.repoId(), updated.repoId());
        assertEquals(original.name(), updated.name());
        assertEquals(original.createdAt(), updated.createdAt());
        assertEquals(editedAt, updated.updatedAt());
        assertEquals(List.of("b@example.com"), updated.authorEmails());
        assertEquals(RangeType.CUSTOM, updated.rangeType());
        assertEquals(LocalDate.parse("2026-10-01"), updated.dateFrom());
        assertEquals(LocalDate.parse("2026-10-20"), updated.dateTo());
        assertEquals("feat", updated.keyword());
        assertEquals(true, updated.includeMerges());
    }
}
