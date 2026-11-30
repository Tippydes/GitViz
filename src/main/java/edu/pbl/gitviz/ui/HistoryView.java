package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.service.TimeDisplay;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.value.ObservableValue;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.skin.VirtualFlow;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;

/**
 * P3 提交历史页（§2.2.2）。本页展示提交列表，并支持通过双击、回车或右键菜单进入 P5 提交详情与差异页（T08）。
 *
 * <p>TableView 只渲染可见的行，上万条提交也能流畅滚动。
 */
public final class HistoryView extends VBox {

    private static final double ROW_HEIGHT = 30;

    private final TableView<CommitRecord> table = new TableView<>();
    private final Label summaryLabel = new Label();
    private final Label emptyRepositoryTitle = new Label();
    private final Label emptyRepositoryHint = new Label();
    private final ObservableValue<TimeDisplay> timeDisplay;
    private final BiConsumer<CommitRecord, List<String>> onOpenDetail;

    private double savedScrollPosition;
    private boolean hasSavedScroll;

    public HistoryView(ObservableValue<TimeDisplay> timeDisplay,
                       BiConsumer<CommitRecord, List<String>> onOpenDetail) {
        this.timeDisplay = Objects.requireNonNull(timeDisplay, "timeDisplay");
        this.onOpenDetail = Objects.requireNonNull(onOpenDetail, "onOpenDetail");
        getStyleClass().add("history-view");

        Label title = new Label("提交列表");
        title.getStyleClass().add("section-title");
        summaryLabel.getStyleClass().add("muted");
        HBox header = new HBox(12, title, summaryLabel);
        header.setAlignment(Pos.BASELINE_LEFT);

        configureTable();
        emptyRepositoryTitle.setText("该仓库还没有任何提交");
        emptyRepositoryTitle.getStyleClass().add("empty-state-title");
        emptyRepositoryHint.setText("可以先在命令行中完成第一次提交（git add、git commit），再回到这里按 F5 刷新。");
        emptyRepositoryHint.getStyleClass().add("muted");
        emptyRepositoryHint.setWrapText(true);
        emptyRepositoryHint.setMaxWidth(420);

        VBox.setVgrow(table, Priority.ALWAYS);
        getChildren().addAll(header, table);

        // 时间显示规则变化（设置页切换时区或格式）时重绘
        timeDisplay.addListener((observable, previous, current) -> table.refresh());
    }

    public void setCommits(List<CommitRecord> commits) {
        hasSavedScroll = false;
        savedScrollPosition = 0;
        table.setPlaceholder(new Label("没有可显示的提交"));
        table.setItems(FXCollections.observableArrayList(commits));
        summaryLabel.setText(commits.isEmpty() ? "" : "共 " + commits.size() + " 条，按提交时间倒序");
        if (!commits.isEmpty()) {
            table.scrollTo(0);
        }
    }

    /** 进入 P5 前记录当前列表滚动位置（T09）。 */
    public void saveScrollPosition() {
        if (table.lookup(".virtual-flow") instanceof VirtualFlow<?> flow) {
            savedScrollPosition = flow.getPosition();
            hasSavedScroll = true;
        }
    }

    /**
     * 从 P5 返回列表（T09）：恢复滚动位置；若最后查看的提交仍在当前列表中则选中它，
     * 否则（如经父提交链接跳出筛选范围）只恢复滚动位置。
     */
    public void restoreAfterDetail(String lastViewedHash) {
        if (lastViewedHash != null) {
            for (CommitRecord commit : table.getItems()) {
                if (commit.hash().equals(lastViewedHash)) {
                    table.getSelectionModel().select(commit);
                    break;
                }
            }
        }
        Platform.runLater(() -> {
            if (hasSavedScroll && table.lookup(".virtual-flow") instanceof VirtualFlow<?> flow) {
                flow.setPosition(savedScrollPosition);
            }
            table.requestFocus();
        });
    }

    private void openDetail(CommitRecord commit) {
        if (commit == null) {
            return;
        }
        List<String> snapshotHashes = table.getItems().stream().map(CommitRecord::hash).toList();
        onOpenDetail.accept(commit, snapshotHashes);
    }

    /** 空仓库：内容区显示"该仓库还没有任何提交"以及下一步该做什么（§2.2.2 空状态）。 */
    public void setEmptyRepository(boolean empty) {
        if (empty) {
            VBox placeholder = new VBox(6, emptyRepositoryTitle, emptyRepositoryHint);
            placeholder.setAlignment(Pos.CENTER);
            table.setPlaceholder(placeholder);
        }
    }
    private void configureTable() {
        TableColumn<CommitRecord, String> hashColumn = new TableColumn<>("哈希");
        hashColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().shortHash()));
        hashColumn.getStyleClass().add("hash-column");
        sized(hashColumn, 80, 90, 110);

        TableColumn<CommitRecord, String> subjectColumn = new TableColumn<>("提交说明");
        subjectColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().subject()));
        subjectColumn.setCellFactory(column -> new SubjectCell());
        sized(subjectColumn, 200, 520, Double.MAX_VALUE);

        TableColumn<CommitRecord, String> authorColumn = new TableColumn<>("作者");
        authorColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().authorName()));
        sized(authorColumn, 90, 140, 220);

        TableColumn<CommitRecord, CommitRecord> timeColumn = new TableColumn<>("提交时间");
        timeColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue()));
        timeColumn.setCellFactory(column -> new TimeCell());
        sized(timeColumn, 130, 150, 200);

        TableColumn<CommitRecord, CommitRecord> changesColumn = new TableColumn<>("变更");
        changesColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue()));
        changesColumn.setCellFactory(column -> new ChangesCell());
        sized(changesColumn, 100, 130, 170);

        List<TableColumn<CommitRecord, ?>> columns =
                List.of(hashColumn, subjectColumn, authorColumn, timeColumn, changesColumn);
        for (TableColumn<CommitRecord, ?> column : columns) {
            // 顺序固定为作者时间倒序，不允许点表头重排
            column.setSortable(false);
            column.setReorderable(false);
        }
        table.getColumns().setAll(columns);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);
        table.setFixedCellSize(ROW_HEIGHT);
        table.setPlaceholder(new Label("没有可显示的提交"));
        table.getStyleClass().add("commit-table");
        table.setRowFactory(tv -> createRow());
        table.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER) {
                CommitRecord selected = table.getSelectionModel().getSelectedItem();
                if (selected != null) {
                    event.consume();
                    openDetail(selected);
                }
            }
        });
    }

    private TableRow<CommitRecord> createRow() {
        TableRow<CommitRecord> row = new TableRow<>();
        MenuItem viewDiff = new MenuItem("查看差异");
        viewDiff.setOnAction(event -> openDetail(row.getItem()));
        ContextMenu menu = new ContextMenu(viewDiff);
        row.contextMenuProperty().bind(
                Bindings.when(row.emptyProperty()).then((ContextMenu) null).otherwise(menu));
        row.setOnMouseClicked(event -> {
            if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2 && !row.isEmpty()) {
                openDetail(row.getItem());
            }
        });
        return row;
    }

    private static void sized(TableColumn<?, ?> column, double min, double pref, double max) {
        column.setMinWidth(min);
        column.setPrefWidth(pref);
        column.setMaxWidth(max);
    }

    /** 提交说明可能为空串，显示为灰色的占位文字。 */
    private static final class SubjectCell extends TableCell<CommitRecord, String> {
        @Override
        protected void updateItem(String subject, boolean empty) {
            super.updateItem(subject, empty);
            getStyleClass().remove("muted");
            if (empty || subject == null) {
                setText(null);
            } else if (subject.isEmpty()) {
                setText("（无提交说明）");
                getStyleClass().add("muted");
            } else {
                setText(subject);
            }
        }
    }

    private final class TimeCell extends TableCell<CommitRecord, CommitRecord> {
        @Override
        protected void updateItem(CommitRecord commit, boolean empty) {
            super.updateItem(commit, empty);
            setText(empty || commit == null ? null : timeDisplay.getValue().format(commit));
        }
    }

    /** "+128 −36"：新增绿色、删除红色；二进制文件不计入。 */
    private static final class ChangesCell extends TableCell<CommitRecord, CommitRecord> {

        private final Label additions = new Label();
        private final Label deletions = new Label();
        private final HBox box = new HBox(6, additions, deletions);

        ChangesCell() {
            additions.getStyleClass().add("additions");
            deletions.getStyleClass().add("deletions");
            box.setAlignment(Pos.CENTER_LEFT);
        }

        @Override
        protected void updateItem(CommitRecord commit, boolean empty) {
            super.updateItem(commit, empty);
            if (empty || commit == null) {
                setGraphic(null);
            } else {
                additions.setText("+" + commit.additions());
                deletions.setText("−" + commit.deletions());
                setGraphic(box);
            }
        }
    }
}
