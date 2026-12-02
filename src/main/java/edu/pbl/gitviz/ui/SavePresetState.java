package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.FilterPresetRules;
import edu.pbl.gitviz.model.RangeType;
import edu.pbl.gitviz.service.Authors;
import edu.pbl.gitviz.service.DateRange;
import edu.pbl.gitviz.service.FilterSnapshot;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * P10 保存筛选方案对话框的纯编辑与校验状态（§2.2.7(b)、§3.4.4 表 12），不依赖 JavaFX。
 */
final class SavePresetState {

    private final FilterSnapshot snapshot;
    private final Set<String> existingNames;
    private final boolean atLimit;
    private final boolean canPersist;
    private final boolean canPersistDefault;

    private String name = "";
    private boolean overwrite;
    private boolean setAsDefault;

    SavePresetState(FilterSnapshot snapshot, Set<String> existingNames, boolean atLimit,
                    boolean canPersist, boolean canPersistDefault) {
        this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
        this.existingNames = Set.copyOf(Objects.requireNonNull(existingNames, "existingNames"));
        this.atLimit = atLimit;
        this.canPersist = canPersist;
        this.canPersistDefault = canPersistDefault;
    }

    FilterSnapshot snapshot() {
        return snapshot;
    }

    String name() {
        return name;
    }

    String strippedName() {
        return name.strip();
    }

    /** 修改名称时自动复位“覆盖已有方案”勾选，避免切换成另一个重名方案时误覆盖。 */
    void setName(String newName) {
        String normalized = newName == null ? "" : newName;
        if (!normalized.strip().equals(this.name.strip())) {
            this.overwrite = false;
        }
        this.name = normalized;
    }

    boolean isOverwrite() {
        return overwrite;
    }

    void setOverwrite(boolean overwrite) {
        this.overwrite = overwrite;
    }

    boolean isSetAsDefault() {
        return setAsDefault;
    }

    void setAsDefault(boolean setAsDefault) {
        this.setAsDefault = setAsDefault;
    }

    boolean isAtLimit() {
        return atLimit;
    }

    /** 当前输入（去首尾空白后）是否与本仓库已有方案重名。 */
    boolean isDuplicateName() {
        String stripped = strippedName();
        return !stripped.isEmpty() && existingNames.contains(stripped);
    }

    /** 只有条件合法、名称合法且与已有方案重名时，才显示“已存在同名方案 + 覆盖已有方案”。 */
    boolean showOverwriteOption() {
        return snapshotProblem() == null
                && FilterPresetRules.nameProblem(name) == null
                && isDuplicateName();
    }

    /** 已达 20 个上限且本次不是覆盖已有同名方案时，禁止新增。 */
    boolean isLimitBlocked() {
        return atLimit && !isDuplicateName();
    }

    /** 当前快照本身是否不满足持久化约束（例如 CUSTOM 缺一端日期）。 */
    String snapshotProblem() {
        return snapshot.validationProblem();
    }

    /**
     * 仅在用户确实输入了内容（或达到上限/快照不合法）时返回的错误提示；空输入在未提交前不报红。
     */
    String liveProblem(boolean showEmptyNameError) {
        String snapProblem = snapshotProblem();
        if (snapProblem != null) {
            return snapProblem;
        }
        if (atLimit && !isDuplicateName()) {
            return "当前仓库已保存 " + FilterPresetRules.MAX_PRESETS_PER_REPO
                    + " 个方案（已达上限），请先删除旧方案，或输入已有方案名称进行覆盖。";
        }
        if (showEmptyNameError || !name.isEmpty()) {
            String nameProblem = FilterPresetRules.nameProblem(name);
            if (nameProblem != null) {
                return nameProblem;
            }
        }
        return null;
    }

    /** 只读或不可写警告；正常可写且允许设默认时返回 null。 */
    String persistenceWarning() {
        if (!canPersist) {
            return "当前无法写入 filter_presets.json，无法保存筛选方案。请检查数据目录权限或磁盘空间。";
        }
        if (setAsDefault && !canPersistDefault) {
            return "当前无法写入 repositories.json，暂不能设为默认方案（可取消勾选“设为该仓库的默认方案”后仅保存方案）。";
        }
        return null;
    }

    String saveButtonText() {
        return showOverwriteOption() && overwrite ? "覆盖保存" : "保存";
    }

    boolean canSave() {
        if (snapshotProblem() != null) {
            return false;
        }
        if (FilterPresetRules.nameProblem(name) != null) {
            return false;
        }
        if (isLimitBlocked()) {
            return false;
        }
        if (isDuplicateName() && !overwrite) {
            return false;
        }
        return persistenceWarning() == null;
    }

    /** 按 §2.2.7(b) 与原型图生成“将保存以下条件”摘要，相对时间明确标注“（相对时间）”。 */
    static List<String> describeConditions(FilterSnapshot snapshot, List<Authors.Summary> repoAuthors) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(repoAuthors, "repoAuthors");

        Map<String, String> namesByEmail = new HashMap<>();
        for (Authors.Summary author : repoAuthors) {
            namesByEmail.putIfAbsent(author.email(), author.displayName());
        }

        String authorsText;
        if (snapshot.authorEmails().isEmpty()) {
            authorsText = "全部";
        } else {
            List<String> displayNames = new ArrayList<>(snapshot.authorEmails().size());
            for (String email : snapshot.authorEmails()) {
                displayNames.add(namesByEmail.getOrDefault(email, email.isEmpty() ? "（未知作者）" : email));
            }
            if (displayNames.size() <= 4) {
                authorsText = String.join("、", displayNames);
            } else {
                authorsText = String.join("、", displayNames.subList(0, 4)) + " 等 " + displayNames.size() + " 位";
            }
        }

        String timeText = switch (snapshot.rangeType()) {
            case ALL -> "全部";
            case LAST_7_DAYS, LAST_30_DAYS, LAST_90_DAYS ->
                    DateRange.fromRangeType(snapshot.rangeType()).label() + "（相对时间）";
            case CUSTOM -> formatCustomRange(snapshot);
        };

        String keywordText = snapshot.keyword() == null ? "（无）" : snapshot.keyword();
        String mergesText = snapshot.includeMerges() ? "包含" : "不包含";

        return List.of(
                "作者：" + authorsText,
                "时间：" + timeText,
                "关键词：" + keywordText,
                "合并提交：" + mergesText
        );
    }

    private static String formatCustomRange(FilterSnapshot snapshot) {
        String from = snapshot.dateFrom() == null ? "（未填写起始日）" : snapshot.dateFrom().toString();
        String to = snapshot.dateTo() == null ? "（未填写结束日）" : snapshot.dateTo().toString();
        return from + " ~ " + to;
    }
}
