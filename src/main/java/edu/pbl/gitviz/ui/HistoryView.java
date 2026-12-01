package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.service.CommitFilter;
import edu.pbl.gitviz.service.DiffService;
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
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.control.skin.VirtualFlow;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * P3 提交历史页（§2.2.2）：筛选栏 + 列表/时间线视图 + 提交摘要，并可双击、回车或右键进入 P5（T08）。
 *
 * <p>列表与时间线使用同一份 {@link FilterState} 筛选结果（{@link CommitFilter}），切换时保持选中项；
 * 单击任一视图在摘要区预览提交，摘要区的正文按需读取并复用 P5 的内存缓存（§3.1 表 6）。
 *
 * <p>窗口变窄时摘要区从右侧改到列表下方，不出现水平滚动条（§2.1）；分隔条默认比例 0.65，
 * 比例持久化由 #18 负责。TableView / ListView 的虚拟化保证上万条提交也能流畅滚动。
 */
public final class HistoryView extends VBox {

    private static final double ROW_HEIGHT = 30;
    /** 低于这个宽度时摘要区改到列表下方（§2.1：窗口变窄时上下排列）。 */
    private static final double SIDE_BY_SIDE_MIN_WIDTH = 720;
    private static final double DEFAULT_DIVIDER = 0.65;

    private final TableView<CommitRecord> table = new TableView<>();
    private final TimelineView timelineView;
    private final CommitSummaryView summaryView;
    private final SplitPane contentSplit;
    private final Label summaryLabel = new Label();
    private final Label emptyRepositoryTitle = new Label();
    private final Label emptyRepositoryHint = new Label();
    private final FilterBar filterBar;
    private final FilterState filterState;
    private final ToggleButton listToggle = new ToggleButton("列表");
    private final ToggleButton timelineToggle = new ToggleButton("时间线");
    private final ObservableValue<TimeDisplay> timeDisplay;
    private final BiConsumer<CommitRecord, List<String>> onOpenDetail;
    private final ObjectBinding<FilterCriteria> criteria;
    private final ReadOnlyIntegerWrapper visibleCount = new ReadOnlyIntegerWrapper();
    /** 每显示一次会话就 +1，让 {@link #criteria} 失效：跨天后按 F5，相对范围要按新的"今天"重算。 */
    private final ReadOnlyIntegerWrapper sessionGeneration = new ReadOnlyIntegerWrapper();

    private List<CommitRecord> allCommits = List.of();
    private List<CommitRecord> visibleCommits = List.of();
    private Path sessionRoot;
    private boolean emptyRepository;
    /** 正在整体切换会话：此时状态变动不需要逐项重新筛选，最后统一筛一次。 */
    private boolean applyingSession;
    private double savedScrollPosition;
    private boolean hasSavedScroll;
    private String selectedHash;
    private boolean stackedLayout;

    public HistoryView(ObservableValue<TimeDisplay> timeDisplay, FilterState filterState,
                       DiffService diffService, Executor backgroundExecutor,
                       BiConsumer<CommitRecord, List<String>> onOpenDetail,
                       Consumer<String> statusHint) {
        this.timeDisplay = Objects.requireNonNull(timeDisplay, "timeDisplay");
        this.filterState = Objects.requireNonNull(filterState, "filterState");
        this.onOpenDetail = Objects.requireNonNull(onOpenDetail, "onOpenDetail");
        this.filterBar = new FilterBar(filterState, LocalDate::now);
        // 换会话也会让绑定失效：跨过午夜后按 F5，相对范围要按新的"今天"重算
        this.criteria = filterState.criteriaBinding(LocalDate::now, sessionGeneration);
        this.timelineView = new TimelineView(timeDisplay, this::selectCommit, this::openDetail);
        this.summaryView = new CommitSummaryView(diffService, backgroundExecutor, timeDisplay,
                this::selectByHash, this::openDetailByHash, statusHint);

        getStyleClass().add("history-view");

        Label title = new Label("提交列表");
        title.getStyleClass().add("section-title");
        summaryLabel.getStyleClass().add("muted");
        HBox header = new HBox(12, title, summaryLabel);
        header.setAlignment(Pos.BASELINE_LEFT);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        header.getChildren().addAll(spacer, createViewSwitch());

        configureTable();
        emptyRepositoryTitle.setText("该仓库还没有任何提交");
        emptyRepositoryTitle.getStyleClass().add("empty-state-title");
        emptyRepositoryHint.setText("可以先在命令行中完成第一次提交（git add、git commit），再回到这里按 F5 刷新。");
        emptyRepositoryHint.getStyleClass().add("muted");
        emptyRepositoryHint.setWrapText(true);
        emptyRepositoryHint.setMaxWidth(420);

        StackPane listHost = new StackPane(table, timelineView);
        timelineView.setVisible(false);
        timelineView.setManaged(false);

        contentSplit = new SplitPane(listHost, summaryView);
        contentSplit.setOrientation(Orientation.HORIZONTAL);
        contentSplit.setDividerPositions(DEFAULT_DIVIDER);
        SplitPane.setResizableWithParent(summaryView, false);
        contentSplit.getStyleClass().add("history-split");
        VBox.setVgrow(contentSplit, Priority.ALWAYS);

        getChildren().addAll(filterBar, header, contentSplit);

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
        // 窗口变窄时把摘要区移到列表下方（§2.1），避免水平滚动条
        widthProperty().addListener((observable, previous, current) -> updateLayout(current.doubleValue()));
    }

    private HBox createViewSwitch() {
        ToggleGroup group = new ToggleGroup();
        listToggle.setToggleGroup(group);
        timelineToggle.setToggleGroup(group);
        listToggle.setSelected(true);
        listToggle.getStyleClass().add("view-toggle");
        timelineToggle.getStyleClass().add("view-toggle");
        listToggle.setTooltip(new Tooltip("按时间倒序列出提交，信息密度更高"));
        timelineToggle.setTooltip(new Tooltip("按日期分组，用竖线与圆点看什么时候集中提交"));
        group.selectedToggleProperty().addListener((obs, prev, curr) -> {
            if (curr == null && prev != null) {
                ((ToggleButton) prev).setSelected(true);
            }
        });
        listToggle.setOnAction(event -> showListView());
        timelineToggle.setOnAction(event -> showTimelineView());
        HBox box = new HBox(4, listToggle, timelineToggle);
        box.getStyleClass().add("view-switch");
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }

    private void showListView() {
        table.setVisible(true);
        table.setManaged(true);
        timelineView.setVisible(false);
        timelineView.setManaged(false);
        if (selectedHash != null) {
            selectInTableByHash(selectedHash);
        }
    }

    private void showTimelineView() {
        table.setVisible(false);
        table.setManaged(false);
        timelineView.setVisible(true);
        timelineView.setManaged(true);
        timelineView.selectByHash(selectedHash);
    }

    /** 窗口变窄时摘要区改到列表下方（§2.1），始终使用 SplitPane 以便在两种布局间切换。 */
    private void updateLayout(double width) {
        if (width <= 0) {
            return;
        }
        boolean shouldStack = width < SIDE_BY_SIDE_MIN_WIDTH;
        if (shouldStack == stackedLayout) {
            return;
        }
        stackedLayout = shouldStack;
        double divider = contentSplit.getDividerPositions().length > 0
                ? contentSplit.getDividerPositions()[0] : DEFAULT_DIVIDER;
        contentSplit.setOrientation(shouldStack ? Orientation.VERTICAL : Orientation.HORIZONTAL);
        contentSplit.setDividerPositions(divider);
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
        selectedHash = null;
        summaryView.clear();
        applyingSession = true;
        try {
            sessionRoot = session.repoRoot();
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
        visibleCommits = List.of();
        sessionRoot = null;
        emptyRepository = false;
        selectedHash = null;
        summaryView.clear();
        filterBar.setAuthors(List.of());
        timelineView.clear();
        applyFilter();
    }

    /** 当前筛选结果的条数，状态栏用它显示"当前显示数"。 */
    public ReadOnlyIntegerProperty visibleCountProperty() {
        return visibleCount.getReadOnlyProperty();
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
            selectByHash(lastViewedHash);
        }
        Platform.runLater(() -> {
            if (hasSavedScroll && table.lookup(".virtual-flow") instanceof VirtualFlow<?> flow) {
                flow.setPosition(savedScrollPosition);
            }
            table.requestFocus();
        });
    }

    private void applyFilter() {
        List<CommitRecord> visible = CommitFilter.matching(allCommits, criteria.get(), timeDisplay.getValue());
        visibleCommits = List.copyOf(visible);
        table.setItems(FXCollections.observableArrayList(visible));
        timelineView.setCommits(visible);
        visibleCount.set(visible.size());
        summaryLabel.setText("显示 " + visible.size() + " / " + allCommits.size() + " 条");
        updatePlaceholder(visible);
        if (selectedHash != null && visible.stream().noneMatch(c -> c.hash().equals(selectedHash))) {
            selectedHash = null;
            summaryView.clear();
        }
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

    /** 单击列表或时间线的一行：更新摘要区并保持选中。 */
    private void selectCommit(CommitRecord commit) {
        selectedHash = commit.hash();
        summaryView.show(sessionRoot, visibleHashes(), commit);
        if (listToggle.isSelected()) {
            selectInTable(commit);
        } else {
            timelineView.selectByHash(commit.hash());
        }
    }

    private void selectByHash(String hash) {
        CommitRecord commit = findVisible(hash);
        if (commit == null) {
            return;
        }
        selectedHash = hash;
        summaryView.show(sessionRoot, visibleHashes(), commit);
        if (listToggle.isSelected()) {
            selectInTable(commit);
        } else {
            timelineView.selectByHash(hash);
        }
    }

    private void selectInTable(CommitRecord commit) {
        table.getSelectionModel().select(commit);
        table.scrollTo(commit);
    }

    private void selectInTableByHash(String hash) {
        CommitRecord commit = findVisible(hash);
        if (commit != null) {
            selectInTable(commit);
        }
    }

    private CommitRecord findVisible(String hash) {
        return visibleCommits.stream().filter(c -> c.hash().equals(hash)).findFirst().orElse(null);
    }

    private void openDetailByHash(String hash) {
        CommitRecord commit = findVisible(hash);
        if (commit != null) {
            openDetail(commit);
        }
    }

    private void openDetail(CommitRecord commit) {
        if (commit == null) {
            return;
        }
        // T08：快照是"当前筛选结果"的哈希列表，不是全部提交
        List<String> snapshotHashes = visibleCommits.stream().map(CommitRecord::hash).toList();
        onOpenDetail.accept(commit, snapshotHashes);
    }

    private Set<String> visibleHashes() {
        return new HashSet<>(visibleCommits.stream().map(CommitRecord::hash).toList());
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
        table.getSelectionModel().selectedItemProperty().addListener((obs, prev, curr) -> {
            if (curr != null && listToggle.isSelected() && !curr.hash().equals(selectedHash)) {
                selectCommit(curr);
            }
        });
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

    /** 每行三个动作：双击/回车/右键"查看差异"进 P5；右键"复制完整哈希"；"只看该作者的提交"改作者条件（§2.2.2 ⑤）。 */
    private TableRow<CommitRecord> createRow() {
        TableRow<CommitRecord> row = new TableRow<>();
        MenuItem viewDiff = new MenuItem("查看差异");
        viewDiff.setOnAction(event -> openDetail(row.getItem()));
        MenuItem copyHash = new MenuItem("复制完整哈希");
        copyHash.setOnAction(event -> {
            CommitRecord commit = row.getItem();
            if (commit != null) {
                ClipboardContent content = new ClipboardContent();
                content.putString(commit.hash());
                Clipboard.getSystemClipboard().setContent(content);
            }
        });
        MenuItem onlyAuthor = new MenuItem("只看该作者的提交");
        onlyAuthor.setOnAction(event -> {
            CommitRecord commit = row.getItem();
            if (commit != null) {
                filterState.onlyAuthor(commit.authorEmail());
            }
        });
        ContextMenu menu = new ContextMenu(viewDiff, copyHash, onlyAuthor);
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
