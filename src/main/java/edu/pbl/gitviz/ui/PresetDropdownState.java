package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.FilterPreset;

import java.util.List;
import java.util.Objects;

/**
 * P3 筛选方案下拉框与“（已修改）”指示器的纯状态机（§2.2.2 ③），不依赖 JavaFX。
 */
final class PresetDropdownState {

    private FilterPreset activePreset;
    private String defaultPresetId;
    private boolean modified;

    FilterPreset activePreset() {
        return activePreset;
    }

    String defaultPresetId() {
        return defaultPresetId;
    }

    boolean isModified() {
        return modified;
    }

    void setDefaultPresetId(String defaultPresetId) {
        this.defaultPresetId = defaultPresetId;
    }

    /** 应用或选中某个方案：清除“（已修改）”标记。 */
    void selectPreset(FilterPreset preset) {
        this.activePreset = Objects.requireNonNull(preset, "preset");
        this.modified = false;
    }

    /** 回到“(未选择)”状态。 */
    void clearSelection() {
        this.activePreset = null;
        this.modified = false;
    }

    /** 当前有激活方案且用户手动修改了筛选条件时，标记“（已修改）”。 */
    void markModifiedIfActive() {
        if (activePreset != null) {
            this.modified = true;
        }
    }

    /**
     * 刷新方案列表（例如删除或重开后）：若当前选中的方案已不在新列表中则清空选择，
     * 否则同步替换为最新的不可变实例（保持 modified 状态）。
     */
    void syncPresets(List<FilterPreset> latestPresets, String latestDefaultPresetId) {
        this.defaultPresetId = latestDefaultPresetId;
        if (activePreset == null) {
            return;
        }
        FilterPreset refreshed = latestPresets.stream()
                .filter(p -> p.presetId().equals(activePreset.presetId()))
                .findFirst()
                .orElse(null);
        if (refreshed == null) {
            clearSelection();
        } else {
            this.activePreset = refreshed;
        }
    }

    boolean isDefault(FilterPreset preset) {
        return preset != null && preset.presetId().equals(defaultPresetId);
    }

    /** 下拉框列表项的显示文字（默认方案加 ★ 前缀）。 */
    String itemText(FilterPreset preset) {
        if (preset == null) {
            return "(未选择)";
        }
        return (isDefault(preset) ? "★ " : "") + preset.name();
    }

    /** 收起态按钮区的显示文字：未选择时显示“(未选择)”，已修改时附加“（已修改）”。 */
    String buttonText() {
        if (activePreset == null) {
            return "(未选择)";
        }
        return itemText(activePreset) + (modified ? "（已修改）" : "");
    }

    /** 应用方案后若有部分或全部作者不在当前仓库，生成状态栏提示；无缺失时返回 null。 */
    static String missingAuthorsHint(List<String> missingEmails) {
        if (missingEmails == null || missingEmails.isEmpty()) {
            return null;
        }
        List<String> labels = missingEmails.stream()
                .map(email -> email.isEmpty() ? "（无邮箱）" : email)
                .toList();
        if (labels.size() <= 3) {
            return "筛选方案中以下作者邮箱在当前仓库中不存在，已忽略：" + String.join("、", labels);
        }
        return "筛选方案中有 " + labels.size() + " 个作者邮箱在当前仓库中不存在，已忽略："
                + String.join("、", labels.subList(0, 3)) + " 等";
    }
}
