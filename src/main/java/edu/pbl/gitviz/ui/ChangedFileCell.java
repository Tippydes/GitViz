package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.ChangeType;
import edu.pbl.gitviz.model.FileChange;
import edu.pbl.gitviz.service.FileChangeFormat;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * P5 左侧变更文件列表单元格：类型字母徽标 + 简短路径（悬停完整路径） + 增删行或"二进制"。
 *
 * <p>徽标底色按变更语义分四族（ui-design-spec.md §6.6）：`A` 新增绿、`M` 修改琥珀、`D` 删除红、
 * `R`/`C`/`T` 属结构变化而非内容增删，留信息蓝。`M` 原先与 `R`/`C`/`T` 同族，
 * 分色后"改过内容"与"只是改名"一眼可分。状态类的映射见 {@link UiSupport#changeBadgeStyleClass}。
 */
final class ChangedFileCell extends ListCell<FileChange> {

    /**
     * 徽标可能挂上的全部状态类，切换行时整体换掉。
     * 由 {@link UiSupport#changeBadgeStyleClass} 反查生成，那个 switch 是唯一来源。
     */
    private static final List<String> BADGE_STYLE_CLASSES = Arrays.stream(ChangeType.values())
            .map(UiSupport::changeBadgeStyleClass)
            .distinct()
            .toList();

    private final Label badge = new Label();
    private final Label pathLabel = new Label();
    private final Label binaryBadge = new Label("二进制");
    private final Label additions = new Label();
    private final Label deletions = new Label();
    private final HBox statsBox = new HBox(8, additions, deletions);
    private final HBox row = new HBox(8, badge, pathLabel, statsBox);
    private final Function<String, Tooltip> tooltipFactory;

    ChangedFileCell(Function<String, Tooltip> tooltipFactory) {
        this.tooltipFactory = tooltipFactory;
        badge.getStyleClass().addAll("mono", "gv-change-badge");
        badge.setMinWidth(22);
        badge.setPrefWidth(22);
        badge.setMaxWidth(22);
        badge.setAlignment(Pos.CENTER);

        // 路径等宽（§6.6），超长时省略中间部分、保留首尾——目录层级和扩展名都比中段更有辨识度
        pathLabel.getStyleClass().add("mono");
        pathLabel.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        pathLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(pathLabel, Priority.ALWAYS);

        binaryBadge.getStyleClass().add("gv-binary-badge");
        additions.getStyleClass().add("additions");
        deletions.getStyleClass().add("deletions");
        statsBox.setAlignment(Pos.CENTER_RIGHT);

        row.setAlignment(Pos.CENTER_LEFT);
    }

    @Override
    protected void updateItem(FileChange change, boolean empty) {
        super.updateItem(change, empty);
        if (empty || change == null) {
            setGraphic(null);
            setTooltip(null);
            return;
        }
        badge.getStyleClass().removeAll(BADGE_STYLE_CLASSES);
        badge.setText(change.changeType().name());
        badge.getStyleClass().add(UiSupport.changeBadgeStyleClass(change.changeType()));
        badge.setTooltip(tooltipFactory.apply(change.changeType().label()));

        pathLabel.setText(FileChangeFormat.shortDisplay(change));
        setTooltip(tooltipFactory.apply(FileChangeFormat.fullDisplay(change)));

        if (change.binary()) {
            statsBox.getChildren().setAll(binaryBadge);
        } else {
            additions.setText("+" + change.additions());
            deletions.setText("−" + change.deletions());
            statsBox.getChildren().setAll(additions, deletions);
        }
        setGraphic(row);
    }
}
