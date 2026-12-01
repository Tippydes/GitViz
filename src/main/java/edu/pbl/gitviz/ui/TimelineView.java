package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.service.TimeDisplay;
import edu.pbl.gitviz.service.TimelineGroups;
import javafx.beans.value.ObservableValue;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Tooltip;
import javafx.scene.control.skin.VirtualFlow;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.function.Consumer;
import java.util.function.Function;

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
    private Node placeholderNode = new Label("没有符合条件的提交");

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
        placeholderNode.getStyleClass().add("muted");
        list.setCellFactory(view -> new TimelineCell(timeDisplay, UiSupport::tooltip));
        list.getSelectionModel().selectedItemProperty().addListener((obs, prev, curr) -> {
            if (updatingSelection || curr == null) {
                return;
            }
            if (!(curr instanceof TimelineGroups.CommitRow row)) {
                // 日期标题不是提交，点击不应选中或改变摘要（§2.2.2 ④）
                updatingSelection = true;
                try {
                    list.getSelectionModel().clearSelection();
                } finally {
                    updatingSelection = false;
                }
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
        list.setItems(FXCollections.observableArrayList(allRows));
        if (selectedHash != null && rowsByHash.containsKey(selectedHash)) {
            selectByHash(selectedHash, false);
        } else {
            selectedHash = null;
            list.getSelectionModel().clearSelection();
            list.scrollTo(0);
        }
        updatePlaceholder();
    }

    /**
     * 按哈希选中一条提交；不存在时清空选中。设置 {@code updatingSelection} 避免递归触发 onSelect。
     *
     * @param reveal 是否把该行滚动到可见区域；普通单击不滚动，避免打断双击进入 P5
     */
    public void selectByHash(String hash, boolean reveal) {
        this.selectedHash = hash;
        TimelineGroups.CommitRow row = hash == null ? null : rowsByHash.get(hash);
        updatingSelection = true;
        try {
            if (row == null) {
                list.getSelectionModel().clearSelection();
            } else {
                list.getSelectionModel().select(row);
                if (reveal) {
                    list.scrollTo(list.getItems().indexOf(row));
                }
            }
        } finally {
            updatingSelection = false;
        }
    }

    public void selectByHash(String hash) {
        selectByHash(hash, false);
    }

    /** 时间线当前滚动位置：进入 P5 前由外层保存（T09）。 */
    public OptionalDouble scrollPosition() {
        if (list.lookup(".virtual-flow") instanceof VirtualFlow<?> flow) {
            return OptionalDouble.of(flow.getPosition());
        }
        return OptionalDouble.empty();
    }

    /** 从 P5 返回时恢复时间线滚动位置（T09）。 */
    public void restoreScrollPosition(double position) {
        if (list.lookup(".virtual-flow") instanceof VirtualFlow<?> flow) {
            flow.setPosition(position);
        }
    }

    /** 从 P5 返回时把焦点放到可见的时间线控件，保证 Enter 仍能进入 P5。 */
    public void focusList() {
        list.requestFocus();
    }

    /** 空状态与列表视图共用同一套节点（含"重置筛选"链接）。 */
    public void setPlaceholder(Node placeholder) {
        placeholderNode = Objects.requireNonNull(placeholder, "placeholder");
        updatePlaceholder();
    }

    public void clear() {
        selectedHash = null;
        rowsByHash.clear();
        allRows.clear();
        list.getItems().clear();
        list.getSelectionModel().clearSelection();
        updatePlaceholder();
    }

    private void updatePlaceholder() {
        list.setPlaceholder(allRows.isEmpty() ? placeholderNode : null);
    }

    /** 普通提交为实心节点，合并提交为空心节点；样式类与 CSS 的对应关系可单测。 */
    static List<String> dotStyleClasses(CommitRecord commit) {
        Objects.requireNonNull(commit, "commit");
        return commit.isMerge() ? List.of("timeline-dot", "merge") : List.of("timeline-dot");
    }

    /** 一行时间线：日期标题或提交节点。 */
    private static final class TimelineCell extends ListCell<TimelineGroups.Row> {

        /** 30px 行高中的半段：9 + 12（圆点）+ 9，让圆点与文字垂直居中。 */
        private static final double SEGMENT_HEIGHT = 9;

        private final Label dateLabel = new Label();
        private final Region upperLine = new Region();
        private final Region dot = new Region();
        private final Region lowerLine = new Region();
        private final VBox rail = new VBox(upperLine, dot, lowerLine);
        private final Label hashLabel = new Label();
        private final Label subjectLabel = new Label();
        private final Label authorLabel = new Label();
        private final Label statsLabel = new Label();
        private final HBox row = new HBox(2, rail, hashLabel, subjectLabel, authorLabel, statsLabel);
        private final ObservableValue<TimeDisplay> timeDisplay;
        private final Function<String, Tooltip> tooltipFactory;

        TimelineCell(ObservableValue<TimeDisplay> timeDisplay,
                     Function<String, Tooltip> tooltipFactory) {
            this.timeDisplay = timeDisplay;
            this.tooltipFactory = tooltipFactory;
            dateLabel.getStyleClass().add("timeline-date");
            dot.getStyleClass().add("timeline-dot");
            dot.setMinSize(12, 12);
            dot.setPrefSize(12, 12);
            dot.setMaxSize(12, 12);

            // 首行/末行用透明占位而不是不渲染：圆点始终垂直居中，竖线在末行止于圆点。
            upperLine.setMinHeight(SEGMENT_HEIGHT);
            upperLine.setPrefHeight(SEGMENT_HEIGHT);
            upperLine.setMaxHeight(SEGMENT_HEIGHT);
            lowerLine.setMinHeight(SEGMENT_HEIGHT);
            lowerLine.setMaxHeight(Double.MAX_VALUE);
            VBox.setVgrow(lowerLine, Priority.ALWAYS);
            rail.setAlignment(Pos.TOP_CENTER);
            rail.setMinHeight(SEGMENT_HEIGHT * 2 + 12);
            rail.setPrefWidth(14);
            hashLabel.getStyleClass().addAll("mono", "timeline-hash");
            subjectLabel.getStyleClass().add("timeline-subject");
            subjectLabel.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(subjectLabel, Priority.ALWAYS);
            authorLabel.getStyleClass().add("timeline-author");
            statsLabel.getStyleClass().add("timeline-stats");
            row.setAlignment(Pos.CENTER_LEFT);
            row.setFillHeight(true);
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

            dot.getStyleClass().setAll(dotStyleClasses(commit));
            // 首尾行用透明占位保持圆点居中；相邻行的下段/上段相接，竖线连续（§2.2.2 ④）
            upperLine.getStyleClass().setAll(commitRow.first() ? "timeline-spacer" : "timeline-line");
            lowerLine.getStyleClass().setAll(commitRow.last() ? "timeline-spacer" : "timeline-line");

            setTooltip(tooltipFactory.apply(timeDisplay.getValue().formatWithOffset(commit) + "\n" + commit.hash()));
            setGraphic(row);
            getStyleClass().add("timeline-commit-cell");
        }
    }
}
