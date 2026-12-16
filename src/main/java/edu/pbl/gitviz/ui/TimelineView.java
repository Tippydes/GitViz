package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.service.TimeDisplay;
import edu.pbl.gitviz.service.TimelineGroups;
import javafx.beans.binding.Bindings;
import javafx.beans.value.ObservableValue;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.skin.VirtualFlow;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.Set;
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
    private final Consumer<CommitRecord> onEditBookmark;
    private final Consumer<String> onOnlyAuthor;
    private Node placeholderNode = new Label("没有符合条件的提交");

    /** 当前显示的提交行，按哈希索引，供外层按哈希恢复选中。 */
    private final Map<String, TimelineGroups.CommitRow> rowsByHash = new HashMap<>();
    private final List<TimelineGroups.Row> allRows = new ArrayList<>();
    private Set<String> bookmarkedHashes = Set.of();
    private AuthorColors authorColors = AuthorColors.EMPTY;
    private boolean updatingSelection;
    private String selectedHash;

    public TimelineView(ObservableValue<TimeDisplay> timeDisplay,
                        Consumer<CommitRecord> onSelect,
                        Consumer<CommitRecord> onOpenDetail,
                        Consumer<CommitRecord> onEditBookmark,
                        Consumer<String> onOnlyAuthor) {
        this.timeDisplay = Objects.requireNonNull(timeDisplay, "timeDisplay");
        this.onSelect = Objects.requireNonNull(onSelect, "onSelect");
        this.onOpenDetail = Objects.requireNonNull(onOpenDetail, "onOpenDetail");
        this.onEditBookmark = Objects.requireNonNull(onEditBookmark, "onEditBookmark");
        this.onOnlyAuthor = Objects.requireNonNull(onOnlyAuthor, "onOnlyAuthor");

        getStyleClass().add("gv-timeline-view");
        list.getStyleClass().add("gv-timeline-list");
        placeholderNode.getStyleClass().add("muted");
        list.setCellFactory(view -> new TimelineCell());
        list.getSelectionModel().selectedItemProperty().addListener((obs, prev, curr) -> {
            if (updatingSelection || curr == null) {
                return;
            }
            if (!(curr instanceof TimelineGroups.CommitRow row)) {
                // 日期标题不是提交，不应改变摘要或清掉列表高亮（二轮复审收口）：
                // 恢复到先前提交的选中行，保证 Enter 仍能进 P5；没有选中项时才清空。
                TimelineGroups.CommitRow restore = selectedHash == null ? null : rowsByHash.get(selectedHash);
                updatingSelection = true;
                try {
                    if (restore == null) {
                        list.getSelectionModel().clearSelection();
                    } else {
                        list.getSelectionModel().select(restore);
                    }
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

    /** 更新当前仓库已加书签的提交集合，并立即刷新时间线中的 ★。 */
    public void setBookmarkedHashes(Set<String> hashes) {
        bookmarkedHashes = Set.copyOf(hashes);
        list.refresh();
    }

    /** 更新仓库内提交人配色映射，并立即刷新时间线节点与作者胶囊颜色。 */
    void setAuthorColors(AuthorColors colors) {
        this.authorColors = Objects.requireNonNull(colors, "colors");
        list.refresh();
    }

    public void clear() {
        selectedHash = null;
        bookmarkedHashes = Set.of();
        authorColors = AuthorColors.EMPTY;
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
        return commit.isMerge() ? List.of("gv-timeline-dot", "is-merge") : List.of("gv-timeline-dot");
    }

    /** 一行时间线：日期标题或提交节点（对齐 Gitviz Ui Design.svg 双行提交单元）。 */
    private final class TimelineCell extends ListCell<TimelineGroups.Row> {

        /** 顶部短轨高度，让圆点与主行提交标题齐平。 */
        private static final double UPPER_SEGMENT_HEIGHT = 12;

        private final Label dateLabel = new Label();
        private final Region upperLine = new Region();
        private final Region dot = new Region();
        private final Region lowerLine = new Region();
        private final VBox rail = new VBox(upperLine, dot, lowerLine);
        private final Label subjectLabel = new Label();
        private final Label starLabel = new Label("★");
        private final Label hashLabel = new Label();
        private final Region authorDot = new Region();
        private final Label authorLabel = new Label();
        private final HBox authorPill = new HBox(4, authorDot, authorLabel);
        private final Label timeLabel = new Label();
        private final Label addStatLabel = new Label();
        private final Label delStatLabel = new Label();
        private final Label pendingStatLabel = new Label("统计中");
        private final HBox statsBox = new HBox(4, addStatLabel, delStatLabel, pendingStatLabel);
        private final HBox titleLine = new HBox(8, subjectLabel, starLabel);
        private final Region metaSpacer = new Region();
        private final HBox metaLine = new HBox(8, hashLabel, authorPill, timeLabel, metaSpacer, statsBox);
        private final VBox contentBox = new VBox(4, titleLine, metaLine);
        private final HBox row = new HBox(8, rail, contentBox);
        private final ContextMenu commitMenu = UiSupport.commitContextMenu(
                this::currentCommit, onOpenDetail, onEditBookmark, onOnlyAuthor);

        TimelineCell() {
            dateLabel.getStyleClass().add("gv-timeline-date");
            dot.getStyleClass().add("gv-timeline-dot");
            dot.setMinSize(12, 12);
            dot.setPrefSize(12, 12);
            dot.setMaxSize(12, 12);

            // 首行/末行用透明占位保持圆点与标题齐平，竖线在末行止于圆点。
            upperLine.setMinHeight(UPPER_SEGMENT_HEIGHT);
            upperLine.setPrefHeight(UPPER_SEGMENT_HEIGHT);
            upperLine.setMaxHeight(UPPER_SEGMENT_HEIGHT);
            lowerLine.setMinHeight(UPPER_SEGMENT_HEIGHT);
            lowerLine.setMaxHeight(Double.MAX_VALUE);
            VBox.setVgrow(lowerLine, Priority.ALWAYS);
            rail.setAlignment(Pos.TOP_CENTER);
            rail.setMinWidth(16);
            rail.setPrefWidth(16);

            subjectLabel.getStyleClass().add("gv-commit-cell");
            subjectLabel.setMinWidth(0);
            subjectLabel.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(subjectLabel, Priority.ALWAYS);

            starLabel.getStyleClass().add("gv-bookmark-star");
            starLabel.setMinWidth(Region.USE_PREF_SIZE);

            titleLine.setAlignment(Pos.CENTER_LEFT);
            titleLine.setMinWidth(0);

            hashLabel.getStyleClass().addAll("mono", "gv-commit-hash");
            authorDot.getStyleClass().add("gv-author-pill-dot");
            authorDot.setMinSize(6, 6);
            authorDot.setPrefSize(6, 6);
            authorDot.setMaxSize(6, 6);
            authorLabel.getStyleClass().addAll("gv-commit-author", "gv-author-pill-text");
            authorPill.getStyleClass().add("gv-author-pill");
            authorPill.setAlignment(Pos.CENTER_LEFT);
            authorPill.setMinWidth(Region.USE_PREF_SIZE);
            authorPill.setMaxWidth(Region.USE_PREF_SIZE);
            timeLabel.getStyleClass().add("gv-commit-time");

            addStatLabel.getStyleClass().addAll("mono", "gv-stat-chip", "is-add");
            delStatLabel.getStyleClass().addAll("mono", "gv-stat-chip", "is-del");
            pendingStatLabel.getStyleClass().add("gv-commit-stats");
            statsBox.getStyleClass().add("gv-commit-stats");
            statsBox.setAlignment(Pos.CENTER_RIGHT);
            statsBox.setMinWidth(Region.USE_PREF_SIZE);

            HBox.setHgrow(metaSpacer, Priority.ALWAYS);
            metaLine.setAlignment(Pos.CENTER_LEFT);
            metaLine.setMinWidth(0);

            contentBox.getStyleClass().add("gv-timeline-content");
            contentBox.setMinWidth(0);
            HBox.setHgrow(contentBox, Priority.ALWAYS);

            // 行宽跟随单元格可用宽度（§7.3：不出现水平滚动条）。
            row.prefWidthProperty().bind(Bindings.createDoubleBinding(
                    () -> Math.max(0, getWidth() - snappedLeftInset() - snappedRightInset()),
                    widthProperty(), insetsProperty()));
            for (Label fixed : List.of(hashLabel, authorLabel, timeLabel, addStatLabel, delStatLabel, pendingStatLabel)) {
                fixed.setMinWidth(Region.USE_PREF_SIZE);
            }
            row.setAlignment(Pos.TOP_LEFT);
            row.setFillHeight(true);
            setPrefWidth(0);
        }

        @Override
        protected void updateItem(TimelineGroups.Row item, boolean empty) {
            super.updateItem(item, empty);
            setGraphic(null);
            setTooltip(null);
            setContextMenu(null);
            getStyleClass().removeAll("gv-timeline-date-cell", "gv-timeline-commit-cell");
            if (empty || item == null) {
                return;
            }
            if (item instanceof TimelineGroups.DateRow dateRow) {
                dateLabel.setText(dateRow.title());
                setGraphic(dateLabel);
                getStyleClass().add("gv-timeline-date-cell");
                return;
            }
            TimelineGroups.CommitRow commitRow = (TimelineGroups.CommitRow) item;
            CommitRecord commit = commitRow.commit();
            boolean bookmarked = bookmarkedHashes.contains(commit.hash());
            hashLabel.setText(commit.shortHash());
            subjectLabel.getStyleClass().remove("muted");
            if (commit.subject().isEmpty()) {
                subjectLabel.getStyleClass().add("muted");
            }
            subjectLabel.setText(UiSupport.commitSubjectText(commit.subject(), false));
            starLabel.setVisible(bookmarked);
            starLabel.setManaged(bookmarked);

            String authorColor = authorColors.styleClassFor(commit);
            authorLabel.setText(commit.authorName().isBlank() ? UiSupport.authorText(commit) : commit.authorName());
            UiSupport.applyAuthorColor(authorPill, authorColor);
            // 相对时间（§2.2.2 ④）：每次渲染都按当前时刻重算，跨过整点后切筛选或按 F5 就会更新。
            String relative = timeDisplay.getValue().relative(commit, OffsetDateTime.now()).orElse("");
            timeLabel.setText(relative);
            timeLabel.setVisible(!relative.isEmpty());
            timeLabel.setManaged(!relative.isEmpty());

            boolean ready = commit.statsReady();
            addStatLabel.setVisible(ready);
            addStatLabel.setManaged(ready);
            delStatLabel.setVisible(ready);
            delStatLabel.setManaged(ready);
            pendingStatLabel.setVisible(!ready);
            pendingStatLabel.setManaged(!ready);
            if (ready) {
                addStatLabel.setText("+" + commit.additions());
                delStatLabel.setText("−" + commit.deletions());
            }

            dot.getStyleClass().setAll(dotStyleClasses(commit));
            UiSupport.applyAuthorColor(dot, authorColor);
            // 首尾行用透明占位保持圆点居中；相邻行的下段/上段相接，竖线连续（§2.2.2 ④）
            upperLine.getStyleClass().setAll(commitRow.first() ? "gv-timeline-spacer" : "gv-timeline-line");
            lowerLine.getStyleClass().setAll(commitRow.last() ? "gv-timeline-spacer" : "gv-timeline-line");

            setTooltip(UiSupport.tooltip(
                    timeDisplay.getValue().formatWithOffset(commit) + "\n" + commit.hash()));
            setContextMenu(commitMenu);
            setGraphic(row);
            getStyleClass().add("gv-timeline-commit-cell");
        }

        private CommitRecord currentCommit() {
            return getItem() instanceof TimelineGroups.CommitRow commitRow ? commitRow.commit() : null;
        }
    }
}
