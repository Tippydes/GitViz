package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.RangeType;
import edu.pbl.gitviz.service.Authors;
import edu.pbl.gitviz.service.FilterSnapshot;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SavePresetStateTest {

    private static final FilterSnapshot VALID_SNAPSHOT = new FilterSnapshot(
            List.of("zhang@example.com"), RangeType.LAST_30_DAYS, null, null, null, false);

    @Test
    void duplicateNameRequiresOverwriteCheckboxAndResetsWhenNameChanges() {
        SavePresetState state = new SavePresetState(
                VALID_SNAPSHOT, Set.of("近一月-张同学", "已有方案"), false, true, true);

        state.setName("  近一月-张同学  ");
        assertTrue(state.isDuplicateName());
        assertTrue(state.showOverwriteOption());
        assertFalse(state.canSave(), "重名且未勾选覆盖时禁用保存");
        assertEquals("保存", state.saveButtonText());

        state.setOverwrite(true);
        assertTrue(state.canSave());
        assertEquals("覆盖保存", state.saveButtonText());

        // 改名到另一个已存在方案时，覆盖勾选自动复位，防止误覆盖
        state.setName("已有方案");
        assertFalse(state.isOverwrite());
        assertFalse(state.canSave());
    }

    @Test
    void atLimitBlocksNewNamesButAllowsOverwritingExistingName() {
        SavePresetState state = new SavePresetState(
                VALID_SNAPSHOT, Set.of("已有方案"), true, true, true);

        assertTrue(state.isLimitBlocked());
        assertNotNull(state.liveProblem(false));
        state.setName("第21个新方案");
        assertTrue(state.isLimitBlocked());
        assertFalse(state.canSave());

        state.setName("已有方案");
        assertFalse(state.isLimitBlocked());
        assertTrue(state.showOverwriteOption());
        state.setOverwrite(true);
        assertTrue(state.canSave());
    }

    @Test
    void rejectsIncompleteCustomDatesAndReadOnlyMode() {
        FilterSnapshot missingEnd = new FilterSnapshot(
                List.of(), RangeType.CUSTOM, LocalDate.parse("2026-10-01"), null, null, false);
        SavePresetState badDates = new SavePresetState(missingEnd, Set.of(), false, true, true);
        badDates.setName("缺少结束日");
        assertNotNull(badDates.snapshotProblem());
        assertFalse(badDates.canSave());

        SavePresetState readOnly = new SavePresetState(VALID_SNAPSHOT, Set.of(), false, false, false);
        readOnly.setName("只读");
        assertNotNull(readOnly.persistenceWarning());
        assertFalse(readOnly.canSave());

        SavePresetState repoReadOnly = new SavePresetState(VALID_SNAPSHOT, Set.of(), false, true, false);
        repoReadOnly.setName("仅方案可写");
        assertTrue(repoReadOnly.canSave());
        repoReadOnly.setAsDefault(true);
        assertNotNull(repoReadOnly.persistenceWarning());
        assertFalse(repoReadOnly.canSave());
    }

    @Test
    void describesConditionsWithRelativeTimeAnnotation() {
        List<Authors.Summary> authors = List.of(new Authors.Summary("zhang@example.com", "张同学", 5));
        List<String> lines = SavePresetState.describeConditions(VALID_SNAPSHOT, authors);

        assertEquals(List.of(
                "作者：张同学",
                "时间：近 30 天（相对时间）",
                "关键词：（无）",
                "合并提交：不包含"
        ), lines);
        assertNull(new SavePresetState(VALID_SNAPSHOT, Set.of(), false, true, true).snapshotProblem());
    }
}
