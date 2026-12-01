package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.service.CommitFilter;
import edu.pbl.gitviz.service.DateRange;
import edu.pbl.gitviz.service.FilterCriteria;
import edu.pbl.gitviz.service.FilterState;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.service.TimeDisplay;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.ObjectBinding;
import javafx.beans.property.ReadOnlyIntegerProperty;
import javafx.beans.property.ReadOnlyIntegerWrapper;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.value.ObservableValue;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Hyperlink;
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

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;

/**
 * P3 提交历史页（§2.2.2）：筛选栏 + 提交列表，并可双击、回车或右键进入 P5 提交详情与差异页（T08）。
 *
 * <p>列表只显示符合 {@link FilterState} 当前条件的提交，标题旁显示"显示 X / Y 条"。
 * 筛选在内存中完成（{@link CommitFilter}），不调用 Git；一万条提交也只是一次遍历。
 *
 * <p>TableView 只渲染可见的行，上万条提交也能流畅滚动。
 */
public final class HistoryView extends VBox {

    private static final double ROW_HEIGHT = 30;

    private final TableView<CommitRecord> table = new TableView<>();
    private final Label summaryLabel = new Label();
    private final Label emptyRepositoryTitle = new Label();
    private final Label emptyRepositoryHint = new Label();
    private final FilterBar filterBar;
    private final FilterState filterState;
    private final ObservableValue<TimeDisplay> timeDisplay;
    private final BiConsumer<CommitRecord, List<String>> onOpenDetail;
    private final ObjectBinding<FilterCriteria> criteria;
    private final ReadOnlyIntegerWrapper visibleCount = new ReadOnlyIntegerWrapper();
    private final ReadOnlyObjectWrapper<FilterResult> filterResult =
            new ReadOnlyObjectWrapper<>(new FilterResult(DateRange.ALL, FilterCriteria.all(), List.of()));
    /** 每显示一次会话就 +1，让 {@link #criteria} 失效：跨天后按 F5，相对范围要按新的"今天"重算。 */
    private final ReadOnlyIntegerWrapper sessionGeneration = new ReadOnlyIntegerWrapper();

    private List<CommitRecord> allCommits = List.of();
    private boolean emptyRepository;
    /** 正在整体切换会话：此时状态变动不需要逐项重新筛选，最后统一筛一次。 */
    private boolean applyingSession;
    private double savedScrollPosition;
    private boolean hasSavedScroll;

    public HistoryView(ObservableValue<TimeDisplay> timeDisplay, FilterState filterState,
                       BiConsumer<CommitRecord, List<String>> onOpenDetail) {
        this.timeDisplay = Objects.requireNonNull(timeDisplay, "timeDisplay");
        this.filterState = Objects.requireNonNull(filterState, "filterState");
        this.onOpenDetail = Objects.requireNonNull(onOpenDetail, "onOpenDetail");
        this.filterBar = new FilterBar(filterState, LocalDate::now);
        // 换会话也会让绑定失效：跨过午夜后按 F5，相对范围要按新的"今天"重算
        this.criteria = filterState.criteriaBinding(LocalDate::now, sessionGeneration);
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
        getChildren().addAll(filterBar, header, table);

        // 条件变化时重新筛选；正在整体切换会话时由 setSession 统一筛一次
        criteria.addListener((observable, previous, current) -> {
            if (!applyingSession) {
                // 相对范围是"应用时以当天为基准"换算的：跨过午夜后只改作者/关键词，
                // 只读日期框也要跟着换到新的"今天"，否则界面显示的范围和实际筛选会不一致
                filterBar.refreshDates();
                applyFilter();
            }
        });
        // 时间显示规则变化（设置页切换时区或格式）时重绘：日期按显示时区换算，筛选结果也可能变
        timeDisplay.addListener((observable, previous, current) -> applyFilter());
    }

    /**
     * 显示一个打开（或刷新后）的仓库：记下全部提交，再按当前条件筛一次。
     *
     * @param resetFilters true 表示这是一次新的打开：条件回到"全部"，并丢掉挂起的关键词输入；
     *                     false 表示 F5 刷新，条件保留（T22），但相对范围按今天重算
     */
    public void setSession(RepositorySession session, boolean resetFilters) {
        hasSavedScroll = false;
        savedScrollPosition = 0;
        applyingSession = true;
        try {
            allCommits = session.commits();
            emptyRepository = !session.hasCommits();
            filterBar.setAuthors(session.authors());
            if (resetFilters) {
                // 顺序要紧：先丢掉挂起的输入与旧条件，再换成新仓库的提交，避免在旧数据上反复重筛
                filterBar.discardPendingKeyword();
                filterState.reset();
            }
        } finally {
            applyingSession = false;
        }
        // 会话换了就重算一次：跨过午夜再按 F5 时，"今天"已经变了
        sessionGeneration.set(sessionGeneration.get() + 1);
        filterBar.refreshDates();
        applyFilter();
        if (!allCommits.isEmpty()) {
            // TableView 换 items 不会复位滚动条：新打开的仓库要从第一条看起
            table.scrollTo(0);
        }
    }

    /** 离开工作区时释放对提交数据的引用。 */
    public void clear() {
        filterBar.discardPendingKeyword();
        allCommits = List.of();
        emptyRepository = false;
        filterBar.setAuthors(List.of());
        applyFilter();
    }

    /** 当前筛选结果的条数，状态栏用它显示"当前显示数"。 */
    public ReadOnlyIntegerProperty visibleCountProperty() {
        return visibleCount.getReadOnlyProperty();
    }

    /** 最近一次筛选生效后的不可变结果快照，供工作区与 P4 统计页共享。 */
    public javafx.beans.property.ReadOnlyObjectProperty<FilterResult> filterResultProperty() {
        return filterResult.getReadOnlyProperty();
    }

    /** 恢复全部筛选条件（供 P4 空状态里的"重置筛选"调用）。 */
    public void resetFilters() {
        filterBar.resetFilters();
    }

    /** Ctrl+F：把光标移到筛选栏的关键词框（§2.2.2 ③）。 */
    public void focusKeyword() {
        filterBar.focusKeyword();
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

    private void applyFilter() {
        FilterCriteria activeCriteria = criteria.get();
        List<CommitRecord> visible = CommitFilter.matching(allCommits, activeCriteria, timeDisplay.getValue());
        table.setItems(FXCollections.observableArrayList(visible));
        visibleCount.set(visible.size());
        summaryLabel.setText("显示 " + visible.size() + " / " + allCommits.size() + " 条");
        updatePlaceholder(visible);
        filterResult.set(new FilterResult(filterState.dateRangeProperty().get(), activeCriteria, visible));
    }

    /** 三种空状态：整个仓库没有提交、当前条件筛不出结果、其余情况（理论上不会出现）。 */
    private void updatePlaceholder(List<CommitRecord> visible) {
        if (emptyRepository) {
            VBox placeholder = new VBox(6, emptyRepositoryTitle, emptyRepositoryHint);
            placeholder.setAlignment(Pos.CENTER);
            table.setPlaceholder(placeholder);
            return;
        }
        if (visible.isEmpty() && !allCommits.isEmpty()) {
            Label title = new Label("没有符合条件的提交");
            title.getStyleClass().add("empty-state-title");
            Hyperlink reset = new Hyperlink("重置筛选");
            reset.setOnAction(event -> filterBar.resetFilters());
            VBox placeholder = new VBox(6, title, reset);
            placeholder.setAlignment(Pos.CENTER);
            table.setPlaceholder(placeholder);
            return;
        }
        table.setPlaceholder(new Label("没有可显示的提交"));
    }

    private void openDetail(CommitRecord commit) {
        if (commit == null) {
            return;
        }
        // T08：快照是"当前筛选结果"的哈希列表，不是全部提交
        List<String> snapshotHashes = table.getItems().stream().map(CommitRecord::hash).toList();
        onOpenDetail.accept(commit, snapshotHashes);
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

    /** 每行两个动作：双击/回车/右键"查看差异"进 P5；右键"只看该作者的提交"改作者条件（§2.2.2 ⑤）。 */
    private TableRow<CommitRecord> createRow() {
        TableRow<CommitRecord> row = new TableRow<>();
        MenuItem viewDiff = new MenuItem("查看差异");
        viewDiff.setOnAction(event -> openDetail(row.getItem()));
        MenuItem onlyAuthor = new MenuItem("只看该作者的提交");
        onlyAuthor.setOnAction(event -> {
            CommitRecord commit = row.getItem();
            if (commit != null) {
                filterState.onlyAuthor(commit.authorEmail());
            }
        });
        ContextMenu menu = new ContextMenu(viewDiff, onlyAuthor);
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

    /** 一次筛选生效后的条件与提交快照，供 P3 与 P4 共享同一份数据。 */
    public record FilterResult(DateRange dateRange, FilterCriteria criteria, List<CommitRecord> commits) {
        public FilterResult {
            Objects.requireNonNull(dateRange, "dateRange");
            Objects.requireNonNull(criteria, "criteria");
            commits = List.copyOf(commits);
        }
    }
}
