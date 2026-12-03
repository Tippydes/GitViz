package edu.pbl.gitviz.model;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FilterPresetRulesTest {

    @Test
    void validatesAndNormalizesNameBoundaries() {
        assertNull(FilterPresetRules.nameProblem("  近一月-张同学  "));
        assertEquals("近一月-张同学", FilterPresetRules.normalizeName("  近一月-张同学  "));
        assertNull(FilterPresetRules.nameProblem("一".repeat(30)));

        assertNotNull(FilterPresetRules.nameProblem(null));
        assertNotNull(FilterPresetRules.nameProblem("   "));
        assertNotNull(FilterPresetRules.nameProblem("一".repeat(31)));
        assertThrows(IllegalArgumentException.class, () -> FilterPresetRules.normalizeName("一".repeat(31)));
    }

    @Test
    void normalizesAuthorEmailsToLowercaseAndCapsAtFifty() {
        List<String> normalized = FilterPresetRules.normalizeAuthorEmails(
                List.of("Zhang@Example.com", "li@example.com", "zhang@example.com"));
        assertEquals(List.of("zhang@example.com", "li@example.com"), normalized);
        assertEquals(List.of(), FilterPresetRules.normalizeAuthorEmails(List.of()));

        List<String> fifty = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            fifty.add("u" + i + "@example.com");
        }
        assertNull(FilterPresetRules.authorEmailsProblem(fifty));
        assertEquals(50, FilterPresetRules.normalizeAuthorEmails(fifty).size());

        List<String> fiftyOne = new ArrayList<>(fifty);
        fiftyOne.add("extra@example.com");
        assertNotNull(FilterPresetRules.authorEmailsProblem(fiftyOne));
        assertThrows(IllegalArgumentException.class, () -> FilterPresetRules.normalizeAuthorEmails(fiftyOne));
    }

    @Test
    void enforcesConditionalDateRangeRulesAndKeywordMaxLength() {
        LocalDate from = LocalDate.parse("2026-10-01");
        LocalDate to = LocalDate.parse("2026-10-28");

        assertNull(FilterPresetRules.dateRangeProblem(RangeType.CUSTOM, from, to));
        assertNull(FilterPresetRules.dateRangeProblem(RangeType.CUSTOM, from, from));
        assertNull(FilterPresetRules.dateRangeProblem(RangeType.LAST_30_DAYS, null, null));

        assertNotNull(FilterPresetRules.dateRangeProblem(RangeType.CUSTOM, from, null));
        assertNotNull(FilterPresetRules.dateRangeProblem(RangeType.CUSTOM, null, to));
        assertNotNull(FilterPresetRules.dateRangeProblem(RangeType.CUSTOM, to, from));
        assertNotNull(FilterPresetRules.dateRangeProblem(RangeType.LAST_30_DAYS, from, null));
        assertNotNull(FilterPresetRules.dateRangeProblem(RangeType.ALL, null, to));

        assertNull(FilterPresetRules.normalizeKeyword(null));
        assertNull(FilterPresetRules.normalizeKeyword("   "));
        assertEquals("修复", FilterPresetRules.normalizeKeyword("  修复  "));
        assertNull(FilterPresetRules.keywordProblem("一".repeat(100)));
        assertNotNull(FilterPresetRules.keywordProblem("一".repeat(101)));
        assertThrows(IllegalArgumentException.class, () -> FilterPresetRules.normalizeKeyword("一".repeat(101)));
    }
}
