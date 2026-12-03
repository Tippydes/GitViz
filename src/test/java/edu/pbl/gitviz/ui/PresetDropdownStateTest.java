package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.FilterPreset;
import edu.pbl.gitviz.model.RangeType;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PresetDropdownStateTest {

    private static final String REPO_ID = UUID.randomUUID().toString();
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-11-02T10:00:00+08:00");

    @Test
    void tracksModifiedStateDefaultStarAndButtonTexts() {
        FilterPreset presetA = preset("近一月-张同学");
        FilterPreset presetB = preset("仅非合并");
        PresetDropdownState state = new PresetDropdownState();

        assertEquals("(未选择)", state.buttonText());

        // 未选择方案时手动修改筛选条件，不应变成"（已修改）"
        state.markModifiedIfActive();
        assertEquals("(未选择)", state.buttonText());

        // 应用方案且设为默认
        state.setDefaultPresetId(presetA.presetId());
        state.selectPreset(presetA);
        assertFalse(state.isModified());
        assertEquals("★ 近一月-张同学", state.itemText(presetA));
        assertEquals("★ 近一月-张同学", state.buttonText());

        // 手动修改任一条件后显示"（已修改）"
        state.markModifiedIfActive();
        assertTrue(state.isModified());
        assertEquals("★ 近一月-张同学（已修改）", state.buttonText());

        // 再次选中同一方案：消除"（已修改）"
        state.selectPreset(presetA);
        assertFalse(state.isModified());
        assertEquals("★ 近一月-张同学", state.buttonText());

        // 切换到非默认方案再重置
        state.selectPreset(presetB);
        assertEquals("仅非合并", state.buttonText());
        state.clearSelection();
        assertEquals("(未选择)", state.buttonText());
        assertNull(state.activePreset());
    }

    @Test
    void syncPresetsClearsSelectionOnlyWhenActivePresetWasRemoved() {
        FilterPreset presetA = preset("方案A");
        FilterPreset presetB = preset("方案B");
        PresetDropdownState state = new PresetDropdownState();
        state.selectPreset(presetA);
        state.markModifiedIfActive();

        state.syncPresets(List.of(presetA, presetB), presetB.presetId());
        assertEquals(presetA, state.activePreset());
        assertTrue(state.isModified());
        assertEquals("★ 方案B", state.itemText(presetB));

        state.syncPresets(List.of(presetB), presetB.presetId());
        assertNull(state.activePreset());
        assertFalse(state.isModified());
        assertEquals("(未选择)", state.buttonText());
    }

    @Test
    void formatsMissingAuthorsStatusHint() {
        assertNull(PresetDropdownState.missingAuthorsHint(List.of()));
        assertEquals("筛选方案中以下作者邮箱在当前仓库中不存在，已忽略：gone@example.com",
                PresetDropdownState.missingAuthorsHint(List.of("gone@example.com")));
        assertEquals("筛选方案中有 4 个作者邮箱在当前仓库中不存在，已忽略：a@x.com、b@x.com、c@x.com 等",
                PresetDropdownState.missingAuthorsHint(
                        List.of("a@x.com", "b@x.com", "c@x.com", "d@x.com")));
    }

    private static FilterPreset preset(String name) {
        return new FilterPreset(
                UUID.randomUUID().toString(),
                REPO_ID,
                name,
                List.of(),
                RangeType.LAST_30_DAYS,
                null,
                null,
                null,
                false,
                NOW,
                NOW);
    }
}
