package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.service.TimeDisplay;
import edu.pbl.gitviz.service.TimelineGroups;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * P3 时间线视图（§2.2.2 ④）：按显示时区把提交分到日期组，用竖线与圆点串联；
 * 合并提交以空心节点表示。与列表视图共用同一份筛选结果，切换时选中项由外层保持。
 *
 * <p>用 {@link ListView} 虚拟化渲染分组摊平后的行（{@link TimelineGroups.Row}），
 * 上万条提交也只绘制可见行。单击行更新摘要、双击或 Enter 进 P5（由回调处理）。
 */
public final class TimelineView extends VBox {

    private final ListView<TimelineGroups.Row> list = new ListView<>();
    private final ObservableValue<TimeDisplay> timeDisplay;
    private final Consumer<CommitRecord> onSelect;
    private final Consumer<CommitRecord> onOpenDetail;
    private final Label emptyLabel = new Label("没有符合条件的提交");

    /** 当前显示的提交行，按哈希索引，供外层按哈希恢复选中。 */
    private final Map<String, TimelineGroups.CommitRow> rowsByHash = new HashMap<>();
    private final List<TimelineGroups.Row> allRows = new ArrayList<>();
    private boolean updatingSelection;
    private String selectedHash;

    public TimelineView(ObservableValue<TimeDisplay> timeDisplay,
                        Consumer<CommitRecord> onSelect,
                        Consumer<CommitRecord> onOpenDetail) {
        this.timeDisplay = Objects.requireNonNull(timeDisplay, "timeDisplay");
        this.onSelect = Objects.requireNonNull(onSelect, "onSelect");
        this.onOpenDetail = Objects.requireNonNull(onOpenDetail, "onOpenDetail");

        getStyleClass().add("timeline-view");
        list.getStyleClass().add("timeline-list");
        list.setCellFactory(view -> new TimelineCell(timeDisplay, TimelineView::tooltip));
        list.getSelectionModel().selectedItemProperty().addListener((obs, prev, curr) -> {
            if (updatingSelection || !(curr instanceof TimelineGroups.CommitRow row)) {
                return;
            }
            selectedHash = row.commit().hash();
            onSelect.accept(row.commit());
        });
        list.setOnMouseClicked(event -> {
            if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2
                    && list.getSelectionModel().getSelectedItem() instanceof TimelineGroups.CommitRow row) {
                event.consume();
                onOpenDetail.accept(row.commit());
            }
        });
        list.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER
                    && list.getSelectionModel().getSelectedItem() instanceof TimelineGroups.CommitRow row) {
                event.consume();
                onOpenDetail.accept(row.commit());
            }
        });
        VBox.setVgrow(list, Priority.ALWAYS);
        getChildren().add(list);
    }

    /** 用当前筛选结果替换时间线内容。 */
    public void setCommits(List<CommitRecord> commits) {
        rowsByHash.clear();
        allRows.clear();
        for (TimelineGroups.Row row : TimelineGroups.rows(
                TimelineGroups.group(commits, timeDisplay.getValue()))) {
            allRows.add(row);
            if (row instanceof TimelineGroups.CommitRow commitRow) {
                rowsByHash.put(commitRow.commit().hash(), commitRow);
            }
        }
        list.setItems(javafx.collections.FXCollections.observableArrayList(allRows));
        if (selectedHash != null && rowsByHash.containsKey(selectedHash)) {
            selectByHash(selectedHash);
        } else {
            list.getSelectionModel().clearSelection();
            list.scrollTo(0);
        }
        updatePlaceholder();
    }

    /** 按哈希选中一条提交；不存在时清空选中。设置 {@code updatingSelection} 避免递归触发 onSelect。 */
    public void selectByHash(String hash) {
        this.selectedHash = hash;
        TimelineGroups.CommitRow row = hash == null ? null : rowsByHash.get(hash);
        updatingSelection = true;
        try {
            if (row == null) {
                list.getSelectionModel().clearSelection();
            } else {
                list.getSelectionModel().select(row);
                list.scrollTo(list.getItems().indexOf(row));
            }
        } finally {
            updatingSelection = false;
        }
    }

    public void clear() {
        selectedHash = null;
        rowsByHash.clear();
        allRows.clear();
        list.getItems().clear();
        list.getSelectionModel().clearSelection();
    }

    private void updatePlaceholder() {
        if (allRows.isEmpty()) {
            emptyLabel.getStyleClass().add("muted");
            list.setPlaceholder(emptyLabel);
        } else {
            list.setPlaceholder(null);
        }
    }

    private static Tooltip tooltip(String text) {
        Tooltip tip = new Tooltip(text);
        tip.setShowDelay(Duration.millis(300));
        tip.setWrapText(true);
        tip.setMaxWidth(360);
        return tip;
    }

    /** 一行时间线：日期标题或提交节点。 */
    private static final class TimelineCell extends ListCell<TimelineGroups.Row> {

        private final Label dateLabel = new Label();
        private final Region dot = new Region();
        private final VBox rail = new VBox(dot);
        private final Label hashLabel = new Label();
        private final Label subjectLabel = new Label();
        private final Label authorLabel = new Label();
        private final Label statsLabel = new Label();
        private final HBox row = new HBox(2, rail, hashLabel, subjectLabel, authorLabel, statsLabel);
        private final ObservableValue<TimeDisplay> timeDisplay;
        private final java.util.function.Function<String, Tooltip> tooltipFactory;

        TimelineCell(ObservableValue<TimeDisplay> timeDisplay,
                     java.util.function.Function<String, Tooltip> tooltipFactory) {
            this.timeDisplay = timeDisplay;
            this.tooltipFactory = tooltipFactory;
            dateLabel.getStyleClass().add("timeline-date");
            dot.getStyleClass().add("timeline-dot");
            dot.setMinSize(12, 12);
            dot.setPrefSize(12, 12);
            dot.setMaxSize(12, 12);
            rail.setAlignment(Pos.TOP_CENTER);
            rail.setPrefWidth(14);
            hashLabel.getStyleClass().addAll("mono", "timeline-hash");
            subjectLabel.getStyleClass().add("timeline-subject");
            subjectLabel.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(subjectLabel, Priority.ALWAYS);
            authorLabel.getStyleClass().add("timeline-author");
            statsLabel.getStyleClass().add("timeline-stats");
            row.setAlignment(Pos.CENTER_LEFT);
        }

        @Override
        protected void updateItem(TimelineGroups.Row item, boolean empty) {
            super.updateItem(item, empty);
            setGraphic(null);
            setTooltip(null);
            getStyleClass().removeAll("timeline-date-cell", "timeline-commit-cell");
            if (empty || item == null) {
                return;
            }
            if (item instanceof TimelineGroups.DateRow dateRow) {
                dateLabel.setText(dateRow.title());
                setGraphic(dateLabel);
                getStyleClass().add("timeline-date-cell");
                return;
            }
            TimelineGroups.CommitRow commitRow = (TimelineGroups.CommitRow) item;
            CommitRecord commit = commitRow.commit();
            hashLabel.setText(commit.shortHash());
            subjectLabel.setText(commit.subject().isEmpty() ? "（无提交说明）" : commit.subject());
            authorLabel.setText(commit.authorName());
            statsLabel.setText("+" + commit.additions() + " −" + commit.deletions());

            dot.getStyleClass().remove("merge");
            if (commit.isMerge()) {
                dot.getStyleClass().add("merge");
            }
            // 竖线从圆点下方延伸到本行底部；组内最后一行只留圆点，让线自然收尾
            if (commitRow.last()) {
                if (rail.getChildren().size() > 1) {
                    rail.getChildren().remove(1);
                }
            } else if (rail.getChildren().size() == 1) {
                Region line = new Region();
                line.getStyleClass().add("timeline-line");
                line.setMinHeight(30);
                line.setPrefHeight(30);
                rail.getChildren().add(line);
            }

            setTooltip(tooltipFactory.apply(timeDisplay.getValue().formatWithOffset(commit) + "\n" + commit.hash()));
            setGraphic(row);
            getStyleClass().add("timeline-commit-cell");
        }
    }
}
