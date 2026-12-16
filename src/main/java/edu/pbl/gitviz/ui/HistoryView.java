package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.FilterPreset;
import edu.pbl.gitviz.service.CommitFilter;
import edu.pbl.gitviz.service.DateRange;
import edu.pbl.gitviz.service.DiffService;
import edu.pbl.gitviz.service.FilterCriteria;
import edu.pbl.gitviz.service.FilterSnapshot;
import edu.pbl.gitviz.service.FilterState;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.model.WindowState;
import edu.pbl.gitviz.service.TimeDisplay;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.ObjectBinding;
import javafx.beans.property.ReadOnlyIntegerProperty;
import javafx.beans.property.ReadOnlyIntegerWrapper;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.value.ObservableValue;
import javafx.collections.FXCollections;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.skin.VirtualFlow;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.OptionalDouble;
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
 * 实际比例由设置里的 {@code window.historySplit} 恢复，退出时写回（§3.6 ⑧）。
 * TableView / ListView 的虚拟化保证上万条提交也能流畅滚动。
 */
public final class HistoryView extends VBox {

    private static final double ROW_HEIGHT = 30;
    /**
     * 低于这个宽度时摘要区改到列表下方（§2.1：窗口变窄时上下排列）。
     * 主窗口最小 960px（§2.1），减去左侧导航 170px 后内容区约 790px；
     * 阈值取 860，保证缩到最小窗口时确实会切换为上下排列。
     */
    private static final double SIDE_BY_SIDE_MIN_WIDTH = 860;
    private static final double DEFAULT_DIVIDER = 0.65;
    private static final String EMPTY_REPO_TITLE = "该仓库还没有任何提交";
    private static final String EMPTY_REPO_HINT =
            "可以先在命令行中完成第一次提交（git add、git commit），再回到这里按 F5 刷新。";

    private final TableView<CommitRecord> table = new TableView<>();
    private final TimelineView timelineView;
    private final CommitSummaryView summaryView;
    private final ScrollPane summaryScroll;
    private final SplitPane contentSplit;
    private final Label summaryLabel = new Label();
    private final FilterBar filterBar;
    private final FilterState filterState;
    private final ToggleButton listToggle = new ToggleButton("列表");
    private final ToggleButton timelineToggle = new ToggleButton("时间线");
    private final ObservableValue<TimeDisplay> timeDisplay;
    private final BiConsumer<CommitRecord, List<String>> onOpenDetail;
    private final Consumer<CommitRecord> onEditBookmark;
    private final ObjectBinding<FilterCriteria> criteria;
    private final ReadOnlyIntegerWrapper visibleCount = new ReadOnlyIntegerWrapper();
    private final ReadOnlyObjectWrapper<FilterResult> filterResult;

    private List<CommitRecord> allCommits = List.of();
    private List<CommitRecord> visibleCommits = List.of();
    private Path sessionRoot;
    private boolean emptyRepository;
    /** 正在整体切换会话：此时状态变动不需要逐项重新筛选，最后统一筛一次。 */
    private boolean applyingSession;
    private double savedScrollPosition;
    /** 左右布局时的分隔比例；窄窗口切到上下布局时保留这个值，退出时写回 settings.json（#18）。 */
    private double horizontalDivider = DEFAULT_DIVIDER;
    private boolean hasSavedScroll;
    private final ViewSelection selection = new ViewSelection();
    private Set<String> visibleHashes = Set.of();
    private Set<String> bookmarkedHashes = Set.of();
    private AuthorColors authorColors = AuthorColors.EMPTY;
    private boolean stackedLayout;

    public HistoryView(ObservableValue<TimeDisplay> timeDisplay, FilterState filterState,
                       DiffService diffService, Executor backgroundExecutor,
                       BiConsumer<CommitRecord, List<String>> onOpenDetail,
                       Consumer<CommitRecord> onEditBookmark,
                       Runnable onSavePreset,
                       Consumer<FilterPreset> onApplyPreset,
                       Consumer<FilterPreset> onDeletePreset,
                       Consumer<String> statusHint) {
        this.timeDisplay = Objects.requireNonNull(timeDisplay, "timeDisplay");
        this.filterState = Objects.requireNonNull(filterState, "filterState");
        this.onOpenDetail = Objects.requireNonNull(onOpenDetail, "onOpenDetail");
        this.onEditBookmark = Objects.requireNonNull(onEditBookmark, "onEditBookmark");
        this.filterResult = new ReadOnlyObjectWrapper<>(
                new FilterResult(DateRange.ALL, FilterCriteria.all(), this.timeDisplay.getValue(), List.of()));
        this.filterBar = new FilterBar(filterState, LocalDate::now,
                onSavePreset, onApplyPreset, onDeletePreset);
        this.criteria = filterState.criteriaBinding(LocalDate::now);
        this.timelineView = new TimelineView(timeDisplay, this::selectCommit, this::openDetail,
                onEditBookmark, filterState::onlyAuthor);
        this.summaryView = new CommitSummaryView(diffService, backgroundExecutor, timeDisplay,
                hash -> selectByHash(hash, true), this::openDetailByHash, onEditBookmark, statusHint);


        getStyleClass().add("gv-history-view");

        Label title = new Label("提交列表");
        title.getStyleClass().add("section-subtitle");
        summaryLabel.getStyleClass().add("gv-count");
        HBox header = new HBox(8, title, summaryLabel);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("gv-list-head");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        header.getChildren().addAll(spacer, createViewSwitch());

        configureTable();

        StackPane listHost = new StackPane(table, timelineView);
        timelineView.setVisible(false);
        timelineView.setManaged(false);
        VBox.setVgrow(listHost, Priority.ALWAYS);

        // 左侧列表/时间线与右侧摘要卡对齐为同等高度的 Level 1 卡片（对齐 Gitviz Ui Design.svg P3）
        VBox listPane = new VBox(header, listHost);
        listPane.getStyleClass().add("gv-list-pane");
        listPane.setMinWidth(0);

        // 摘要内容可能很长：放进 ScrollPane，窄窗口/矮窗口也能滚到"查看差异"按钮
        summaryScroll = new ScrollPane(summaryView);
        summaryScroll.getStyleClass().add("gv-summary-scroll");
        summaryScroll.setFitToWidth(true);
        summaryScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);

        contentSplit = new SplitPane(listPane, summaryScroll);
        contentSplit.setOrientation(Orientation.HORIZONTAL);
        contentSplit.setDividerPositions(DEFAULT_DIVIDER);
        // 只记录左右布局下的比例：窗口变窄自动改为上下布局时，分隔条位置是另一套含义，
        // 存进 settings.json 会在下次以宽窗口启动时得到一个奇怪的比例
        contentSplit.getDividers().get(0).positionProperty().addListener((observable, previous, current) -> {
            if (contentSplit.getOrientation() == Orientation.HORIZONTAL) {
                horizontalDivider = current.doubleValue();
            }
        });
        SplitPane.setResizableWithParent(summaryScroll, false);
        contentSplit.getStyleClass().add("gv-history-split");
        VBox.setVgrow(contentSplit, Priority.ALWAYS);

        getChildren().addAll(filterBar, contentSplit);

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
        listToggle.getStyleClass().add("gv-view-toggle");
        timelineToggle.getStyleClass().add("gv-view-toggle");
        listToggle.setTooltip(UiSupport.tooltip("按时间倒序列出提交，信息密度更高"));
        timelineToggle.setTooltip(UiSupport.tooltip("按日期分组，用竖线与圆点看什么时候集中提交"));
        UiSupport.keepOneSelected(group);
        listToggle.setOnAction(event -> showListView());
        timelineToggle.setOnAction(event -> showTimelineView());
        HBox box = new HBox(4, listToggle, timelineToggle);
        box.getStyleClass().add("gv-view-switch");
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }

    /** 切换视图时用同一份选中哈希定位，保持选中项（§2.2.2 ④⑤）；这是显式定位，允许滚动。 */
    private void showListView() {
        table.setVisible(true);
        table.setManaged(true);
        timelineView.setVisible(false);
        timelineView.setManaged(false);
        CommitRecord selected = selection.resolve(visibleCommits);
        if (selected != null) {
            selectInTable(selected, true);
        }
    }

    private void showTimelineView() {
        table.setVisible(false);
        table.setManaged(false);
        timelineView.setVisible(true);
        timelineView.setManaged(true);
        CommitRecord selected = selection.resolve(visibleCommits);
        timelineView.selectByHash(selected == null ? null : selected.hash(), true);
    }

    /**
     * 窗口变窄时摘要区改到列表下方（§2.1），始终使用 SplitPane 以便在两种布局间切换。
     *
     * <p>判定本身抽成 {@link #stacksSummary(double)}，让"790 堆叠 / 960 并排"这条算术可以脱离
     * JavaFX 单测；这里只负责在结果变化时真正翻转布局方向。
     */
    private void updateLayout(double width) {
        if (width <= 0) {
            return;
        }
        boolean shouldStack = stacksSummary(width);
        if (shouldStack == stackedLayout) {
            return;
        }
        stackedLayout = shouldStack;
        contentSplit.setOrientation(shouldStack ? Orientation.VERTICAL : Orientation.HORIZONTAL);
        contentSplit.setDividerPositions(horizontalDivider);
    }

    /**
     * 内容区宽度是否需要把摘要区下沉到列表下方（§7.2 的 860 阈值）。
     *
     * <p>宽度未知（0 或负）时按"不堆叠"处理：第一帧布局完成前不应该把上下排列当成初始状态。
     */
    static boolean stacksSummary(double width) {
        return width > 0 && width < SIDE_BY_SIDE_MIN_WIDTH;
    }

    /**
     * 显示一个打开（或刷新后）的仓库：记下全部提交，再按当前条件（或默认方案）筛一次。
     *
     * @param resetFilters         true 表示这是一次新的打开：若存在 {@code initialDefaultPreset} 则自动应用，
     *                             否则条件回到"全部"并丢掉挂起的关键词输入；
     *                             false 表示 F5 刷新，条件与当前方案状态保留（T22），仅按今天重算相对范围
     * @param presets              当前仓库的筛选方案列表
     * @param defaultPresetId      当前仓库的默认方案 ID，无时为 null
     * @param initialDefaultPreset 新打开且非空仓库时要自动应用的默认方案，没有时为 null
     */
    public void setSession(RepositorySession session, boolean resetFilters,
                           List<FilterPreset> presets, String defaultPresetId,
                           FilterPreset initialDefaultPreset) {
        hasSavedScroll = false;
        savedScrollPosition = 0;
        selection.clear();
        summaryView.clear();
        applyingSession = true;
        try {
            sessionRoot = session.repoRoot();
            allCommits = session.commits();
            emptyRepository = !session.hasCommits();
            authorColors = AuthorColors.fromAuthors(session.authors());
            timelineView.setAuthorColors(authorColors);
            summaryView.setAuthorColors(authorColors);
            filterBar.setAuthors(session.authors());
            filterBar.setPresets(presets, defaultPresetId);
            if (resetFilters) {
                // 顺序要紧：先丢掉挂起的输入与旧条件，再换成新仓库的提交，避免在旧数据上反复重筛
                if (initialDefaultPreset != null) {
                    filterBar.discardPendingKeyword();
                    filterBar.applyPreset(initialDefaultPreset);
                } else {
                    filterBar.resetFilters();
                }
            }
            // 会话换了就让条件重新求值：跨过午夜再按 F5 时，"今天"已经变了。放在保护块内，
            // 免得监听器先筛一遍、下面再筛一遍（#35）
            criteria.invalidate();
        } finally {
            applyingSession = false;
        }
        filterBar.refreshDates();
        applyFilter();
        if (!allCommits.isEmpty()) {
            // TableView 换 items 不会复位滚动条：新打开的仓库要从第一条看起
            table.scrollTo(0);
        }
    }

    /**
     * 阶段二后台统计完成后平滑更新提交列表与摘要，不复位滚动位置、选中项与筛选条件。
     */
    public void updateSessionStats(RepositorySession session) {
        if (!Objects.equals(sessionRoot, session.repoRoot())) {
            return;
        }
        OptionalDouble prevScroll = tableScrollPosition();
        allCommits = session.commits();
        applyFilter();
        if (prevScroll.isPresent() && listToggle.isSelected()) {
            double pos = prevScroll.getAsDouble();
            Platform.runLater(() -> {
                if (table.lookup(".virtual-flow") instanceof VirtualFlow<?> flow) {
                    flow.setPosition(pos);
                }
            });
        }
    }

    /** P10 保存前准备条件快照（T16）：先丢弃尚未满 300 ms 防抖的关键词输入，防止弹窗期间写回。 */
    public FilterSnapshot snapshotForPreset() {
        filterBar.discardPendingKeyword();
        return filterState.snapshot();
    }

    /** P10 保存后选中新方案并清除"（已修改）"（T17）。 */
    public void selectSavedPreset(FilterPreset preset, List<FilterPreset> allPresets, String defaultPresetId) {
        filterBar.selectSavedPreset(preset, allPresets, defaultPresetId);
    }

    /** 下拉框删除方案后同步列表；若删的是当前激活方案则重置筛选为"全部"。 */
    public void afterPresetDeleted(String deletedPresetId, List<FilterPreset> latestPresets, String defaultPresetId) {
        if (filterBar.activePreset() != null && filterBar.activePreset().presetId().equals(deletedPresetId)) {
            filterBar.resetFilters();
        }
        filterBar.setPresets(latestPresets, defaultPresetId);
    }

    /** P3 列表与摘要的分隔比例（左右布局）；窄窗口的上下布局不影响这个值。 */
    public double historySplit() {
        return horizontalDivider;
    }

    /**
     * 恢复上次的分隔比例。超出 0.3～0.8 的值忽略：持久化层已经回退过，这里是第二道保护，
     * 避免把手工改坏的值直接塞进 SplitPane。
     */
    public void setHistorySplit(double split) {
        if (!Double.isFinite(split) || split < WindowState.MIN_SPLIT || split > WindowState.MAX_SPLIT) {
            return;
        }
        horizontalDivider = split;
        contentSplit.setDividerPositions(split);
    }

    /** 离开工作区时释放对提交数据的引用。 */
    public void clear() {
        filterBar.discardPendingKeyword();
        allCommits = List.of();
        visibleCommits = List.of();
        sessionRoot = null;
        emptyRepository = false;
        selection.clear();
        summaryView.clear();
        authorColors = AuthorColors.EMPTY;
        summaryView.setAuthorColors(AuthorColors.EMPTY);
        filterBar.clearPresetSelection();
        filterBar.setPresets(List.of(), null);
        filterBar.setAuthors(List.of());
        timelineView.clear();
        applyFilter();
    }

    /** 当前筛选结果的条数，状态栏用它显示"当前显示数"。 */
    public ReadOnlyIntegerProperty visibleCountProperty() {
        return visibleCount.getReadOnlyProperty();
    }

    /** 最近一次筛选生效后的不可变结果快照，供工作区与 P4 统计页共享。 */
    public ReadOnlyObjectProperty<FilterResult> filterResultProperty() {
        return filterResult.getReadOnlyProperty();
    }

    /** 当前筛选结果中的选中提交；没有选择时为 null。 */
    public CommitRecord selectedCommit() {
        return selection.resolve(visibleCommits);
    }

    /** 该提交是否在当前筛选结果中；P6 双击书签时用它决定要不要先清空筛选（T12）。 */
    public boolean containsVisible(String hash) {
        return visibleHashes.contains(hash);
    }

    /** 当前筛选结果的哈希快照，供 P6 双击书签进入 P5 时作为"上一条 / 下一条"的依据（T08、T12）。 */
    public List<String> visibleHashes() {
        return visibleCommits.stream().map(CommitRecord::hash).toList();
    }

    /** 更新当前仓库有书签的提交集合，并立即重绘列表与时间线中的 ★。 */
    public void setBookmarkedHashes(Set<String> hashes) {
        bookmarkedHashes = Set.copyOf(hashes);
        table.refresh();
        timelineView.setBookmarkedHashes(bookmarkedHashes);
    }

    /** 恢复全部筛选条件（供 P4 空状态里的"重置筛选"调用）。 */
    public void resetFilters() {
        filterBar.resetFilters();
    }

    /** Ctrl+F：把光标移到筛选栏的关键词框（§2.2.2 ③）。 */
    public void focusKeyword() {
        filterBar.focusKeyword();
    }

    /** 进入 P5 前记录当前可见视图（列表或时间线）的滚动位置（T09）。 */
    public void saveScrollPosition() {
        OptionalDouble position = timelineToggle.isSelected()
                ? timelineView.scrollPosition() : tableScrollPosition();
        if (position.isPresent()) {
            savedScrollPosition = position.getAsDouble();
            hasSavedScroll = true;
        } else {
            hasSavedScroll = false;
        }
    }

    /**
     * 从 P5 返回列表（T09）：在当前可见视图中恢复滚动位置与焦点；若最后查看的提交仍在筛选结果中则选中它，
     * 否则（如经父提交链接跳出筛选范围）只恢复滚动位置。
     */
    public void restoreAfterDetail(String lastViewedHash) {
        if (lastViewedHash != null) {
            selectByHash(lastViewedHash, true);
        }
        Platform.runLater(() -> {
            if (hasSavedScroll) {
                if (timelineToggle.isSelected()) {
                    timelineView.restoreScrollPosition(savedScrollPosition);
                } else if (table.lookup(".virtual-flow") instanceof VirtualFlow<?> flow) {
                    flow.setPosition(savedScrollPosition);
                }
            }
            if (timelineToggle.isSelected()) {
                timelineView.focusList();
            } else {
                table.requestFocus();
            }
        });
    }

    private OptionalDouble tableScrollPosition() {
        if (table.lookup(".virtual-flow") instanceof VirtualFlow<?> flow) {
            return OptionalDouble.of(flow.getPosition());
        }
        return OptionalDouble.empty();
    }

    private void applyFilter() {
        FilterCriteria activeCriteria = criteria.get();
        TimeDisplay display = timeDisplay.getValue();
        List<CommitRecord> visible = CommitFilter.matching(allCommits, activeCriteria, display);
        visibleCommits = List.copyOf(visible);
        visibleHashes = Set.copyOf(visibleCommits.stream().map(CommitRecord::hash).toList());
        table.setItems(FXCollections.observableArrayList(visible));
        timelineView.setCommits(visible);
        visibleCount.set(visible.size());
        summaryLabel.setText("显示 " + visible.size() + " / " + allCommits.size() + " 条");
        updatePlaceholder(visible);
        filterResult.set(new FilterResult(filterState.dateRangeProperty().get(), activeCriteria, display, visible));
        // 筛选或时区变化后同步摘要区：父提交是否可点、带时区时间都可能变了（§2.2.2 ⑥⑦）
        CommitRecord selected = selection.resolve(visible);
        if (selected == null) {
            summaryView.clear();
            timelineView.selectByHash(null, false);
        } else {
            summaryView.show(sessionRoot, visibleHashes, selected);
            if (listToggle.isSelected()) {
                table.getSelectionModel().select(selected);
            } else {
                timelineView.selectByHash(selected.hash(), false);
            }
        }
    }

    /** 三种空状态：整个仓库没有提交、当前条件筛不出结果、其余情况（理论上不会出现）。 */
    private void updatePlaceholder(List<CommitRecord> visible) {
        // 一个 Node 不能同时放到两个控件里，分别给列表和时间线各建一份
        table.setPlaceholder(createPlaceholder(visible));
        timelineView.setPlaceholder(createPlaceholder(visible));
    }

    private Node createPlaceholder(List<CommitRecord> visible) {
        if (emptyRepository) {
            Label title = new Label(EMPTY_REPO_TITLE);
            title.getStyleClass().add("empty-state-title");
            Label hint = new Label(EMPTY_REPO_HINT);
            hint.getStyleClass().add("muted");
            hint.setWrapText(true);
            hint.setMaxWidth(420);
            VBox placeholder = new VBox(8, title, hint);
            placeholder.setAlignment(Pos.CENTER);
            return placeholder;
        }
        if (visible.isEmpty() && !allCommits.isEmpty()) {
            Label title = new Label("没有符合条件的提交");
            title.getStyleClass().add("empty-state-title");
            Hyperlink reset = new Hyperlink("重置筛选");
            reset.setOnAction(event -> filterBar.resetFilters());
            VBox placeholder = new VBox(8, title, reset);
            placeholder.setAlignment(Pos.CENTER);
            return placeholder;
        }
        Label placeholder = new Label("没有可显示的提交");
        placeholder.getStyleClass().add("muted");
        return placeholder;
    }

    /** 单击列表或时间线的一行：更新摘要并保持选中，但不滚动，避免打断双击进入 P5。 */
    private void selectCommit(CommitRecord commit) {
        selectCommit(commit, false);
    }

    private void selectCommit(CommitRecord commit, boolean reveal) {
        selection.select(commit.hash());
        summaryView.show(sessionRoot, visibleHashes, commit);
        if (listToggle.isSelected()) {
            selectInTable(commit, reveal);
        } else {
            timelineView.selectByHash(commit.hash(), reveal);
        }
    }

    /** 显式定位（父提交、切换视图、从 P5 返回）：允许把目标行滚到可见区域。 */
    private void selectByHash(String hash, boolean reveal) {
        CommitRecord commit = findVisible(hash);
        if (commit != null) {
            selectCommit(commit, reveal);
        }
    }

    private void selectInTable(CommitRecord commit, boolean reveal) {
        table.getSelectionModel().select(commit);
        if (reveal) {
            table.scrollTo(commit);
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

    private void configureTable() {
        TableColumn<CommitRecord, String> hashColumn = new TableColumn<>("哈希");
        hashColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().shortHash()));
        hashColumn.getStyleClass().add("gv-hash-column");
        UiSupport.sizedColumn(hashColumn, 64, 80, 110);

        TableColumn<CommitRecord, String> subjectColumn = new TableColumn<>("提交说明");
        subjectColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().subject()));
        subjectColumn.setCellFactory(column -> new SubjectCell());
        UiSupport.sizedColumn(subjectColumn, 120, 320, Double.MAX_VALUE);

        TableColumn<CommitRecord, CommitRecord> authorColumn = new TableColumn<>("作者");
        authorColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue()));
        authorColumn.setCellFactory(column -> new AuthorCell());
        UiSupport.sizedColumn(authorColumn, 80, 130, 220);

        TableColumn<CommitRecord, CommitRecord> timeColumn = new TableColumn<>("提交时间");
        timeColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue()));
        timeColumn.setCellFactory(column -> new TimeCell());
        UiSupport.sizedColumn(timeColumn, 100, 140, 200);

        TableColumn<CommitRecord, CommitRecord> changesColumn = new TableColumn<>("变更");
        changesColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue()));
        changesColumn.setCellFactory(column -> new ChangesCell());
        UiSupport.sizedColumn(changesColumn, 70, 100, 170);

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
        table.getStyleClass().add("gv-commit-list");
        table.getSelectionModel().selectedItemProperty().addListener((obs, prev, curr) -> {
            if (curr != null && listToggle.isSelected() && !curr.hash().equals(selection.hash())) {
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

    /** 每行四个动作：双击/回车/右键"查看差异"进 P5；"复制完整哈希"；"加入书签"；"只看该作者的提交"（§2.2.2 ⑤）。 */
    private TableRow<CommitRecord> createRow() {
        TableRow<CommitRecord> row = new TableRow<>();
        ContextMenu menu = UiSupport.commitContextMenu(
                row::getItem, this::openDetail, onEditBookmark, filterState::onlyAuthor);
        row.contextMenuProperty().bind(
                Bindings.when(row.emptyProperty()).then((ContextMenu) null).otherwise(menu));
        row.setOnMouseClicked(event -> {
            if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2 && !row.isEmpty()) {
                openDetail(row.getItem());
            }
        });
        return row;
    }

    /** 提交说明可能为空串，显示为灰色的占位文字；已加书签时在文本前加 ★。 */
    private final class SubjectCell extends TableCell<CommitRecord, String> {
        @Override
        protected void updateItem(String subject, boolean empty) {
            super.updateItem(subject, empty);
            getStyleClass().remove("muted");
            if (empty || subject == null) {
                setText(null);
            } else if (subject.isEmpty()) {
                setText(UiSupport.commitSubjectText("", isBookmarked()));
                getStyleClass().add("muted");
            } else {
                setText(UiSupport.commitSubjectText(subject, isBookmarked()));
            }
        }

        private boolean isBookmarked() {
            CommitRecord row = getTableRow() == null ? null : getTableRow().getItem();
            return row != null && bookmarkedHashes.contains(row.hash());
        }
    }

    /** 作者列：按仓库内提交人分配定性颜色胶囊，虚拟化单元格复用零新建节点。 */
    private final class AuthorCell extends TableCell<CommitRecord, CommitRecord> {

        private final Region dot = new Region();
        private final Label name = new Label();
        private final HBox pill = new HBox(4, dot, name);

        AuthorCell() {
            dot.getStyleClass().add("gv-author-pill-dot");
            dot.setMinSize(6, 6);
            dot.setPrefSize(6, 6);
            dot.setMaxSize(6, 6);
            name.getStyleClass().add("gv-author-pill-text");
            name.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);
            pill.getStyleClass().add("gv-author-pill");
            pill.setAlignment(Pos.CENTER_LEFT);
            pill.setMaxWidth(Region.USE_PREF_SIZE);
        }

        @Override
        protected void updateItem(CommitRecord commit, boolean empty) {
            super.updateItem(commit, empty);
            if (empty || commit == null) {
                setGraphic(null);
                setTooltip(null);
                return;
            }
            String display = commit.authorName().isBlank() ? UiSupport.authorText(commit) : commit.authorName();
            name.setText(display);
            UiSupport.applyAuthorColor(pill, authorColors.styleClassFor(commit));
            setTooltip(UiSupport.tooltip(UiSupport.authorText(commit)));
            setGraphic(pill);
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
        private final HBox box = new HBox(8, additions, deletions);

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
                if (!commit.statsReady()) {
                    additions.setText("统计中");
                    deletions.setText("");
                } else {
                    additions.setText("+" + commit.additions());
                    deletions.setText("−" + commit.deletions());
                }
                setGraphic(box);
            }
        }
    }

    /** 一次筛选生效后的条件、时间规则与提交快照，供 P3 与 P4 共享同一份数据。 */
    public record FilterResult(DateRange dateRange, FilterCriteria criteria, TimeDisplay timeDisplay,
                               List<CommitRecord> commits) {
        public FilterResult {
            Objects.requireNonNull(dateRange, "dateRange");
            Objects.requireNonNull(criteria, "criteria");
            Objects.requireNonNull(timeDisplay, "timeDisplay");
            commits = List.copyOf(commits);
        }
    }
}
