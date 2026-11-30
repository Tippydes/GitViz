package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.ChangeType;
import edu.pbl.gitviz.model.FileChange;
import edu.pbl.gitviz.service.FileChangeFormat;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

import java.util.Locale;
import java.util.function.Function;

/**
 * P5 左侧变更文件列表单元格：类型字母徽标 + 简短路径（悬停完整路径） + 增删行或"二进制"。
 */
final class ChangedFileCell extends ListCell<FileChange> {

    private final Label badge = new Label();
    private final Label pathLabel = new Label();
    private final Label binaryBadge = new Label("二进制");
    private final Label additions = new Label();
    private final Label deletions = new Label();
    private final HBox statsBox = new HBox(6, additions, deletions);
    private final HBox row = new HBox(8, badge, pathLabel, statsBox);
    private final Function<String, Tooltip> tooltipFactory;

    ChangedFileCell(Function<String, Tooltip> tooltipFactory) {
        this.tooltipFactory = tooltipFactory;
        badge.getStyleClass().addAll("mono", "change-badge");
        badge.setMinWidth(22);
        badge.setPrefWidth(22);
        badge.setMaxWidth(22);
        badge.setAlignment(Pos.CENTER);

        pathLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(pathLabel, Priority.ALWAYS);

        binaryBadge.getStyleClass().add("binary-badge");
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
        for (ChangeType type : ChangeType.values()) {
            badge.getStyleClass().remove("change-type-" + type.name().toLowerCase(Locale.ROOT));
        }
        badge.setText(change.changeType().name());
        badge.getStyleClass().add("change-type-" + change.changeType().name().toLowerCase(Locale.ROOT));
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
