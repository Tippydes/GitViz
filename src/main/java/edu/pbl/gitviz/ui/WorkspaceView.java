package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.ActiveTab;
import edu.pbl.gitviz.model.CommitBookmark;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.HeadInfo;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.service.DiffService;
import edu.pbl.gitviz.service.FilterState;
import edu.pbl.gitviz.service.BookmarkService;
import edu.pbl.gitviz.service.PersistenceNoticeBoard;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.service.StatsService;
import edu.pbl.gitviz.service.TimeDisplay;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.ToolBar;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import javafx.util.StringConverter;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * 工作区外壳（§2.1"工作区布局"）：顶部工具栏、左侧导航、中间内容区、底部状态栏。
 * P3 提交历史、P4 贡献统计在内容区中通过左侧导航或 Ctrl+1/2 原地切换（T07）；
 * P5 提交详情与差异页作为 P3 的下级页面在内容区中替换 P3 显示（保留滚动位置与选中状态）。
 */
public final class WorkspaceView extends BorderPane {

    private static final String DETACHED_HEAD_HELP =
            "分离头指针：HEAD 没有指向任何分支，而是直接指向某个提交"
                    + "（例如检出了某个历史提交或标签）。\n"
                    + "在这种状态下做的新提交不属于任何分支，切换走之后可能很难再找到。";

    private static final String HISTORY_SHORTCUTS =
            "Enter 查看差异 · F5 刷新 · Ctrl+1 提交历史 · Ctrl+2 贡献统计 · Ctrl+F 筛选";
    private static final String STATS_SHORTCUTS = "F5 刷新 · Ctrl+1 提交历史 · Ctrl+2 贡献统计";
    private static final String DETAIL_SHORTCUTS = "Alt+↑ / Alt+↓ 上一条 / 下一条 · Esc 返回列表";

    /** 下拉框最后一项：回到选择目录的流程（T21）。 */
    private static final RepoChoice OPEN_OTHER = new RepoChoice("打开其他…", null);

    private final Label headLabel = new Label();
    private final Tooltip headTooltip = new Tooltip();
    private final Label statusSummaryLabel = new Label();
    private final Label warningLabel = new Label();
    private final Label persistenceLabel = new Label();
    private final Hyperlink openDataDirectoryLink = new Hyperlink("打开数据目录");
    private final Button dismissNoticeButton = new Button("×");
    private final HBox persistenceStatusBox = new HBox(6, persistenceLabel, openDataDirectoryLink, dismissNoticeButton);
    private final Label shortcutsLabel = new Label();
    /** 临时提示显示几秒后恢复 §2.2.2 ⑦ 的统计，避免永久覆盖。 */
    private final PauseTransition statusHintTimer = new PauseTransition(Duration.seconds(4));
    private final ToggleButton historyNav = new ToggleButton("提交历史");
    private final ToggleButton statsNav = new ToggleButton("贡献统计");
    private final ComboBox<RepoChoice> repoSelector = new ComboBox<>();
    private final StackPane contentHost = new StackPane();
    private final HistoryView historyView;
    private final StatsView statsView;
    private final CommitDetailView commitDetailView;
    private final BookmarkService bookmarkService;
    /** P3 与 P4 共用同一份筛选条件（§2.3.3）。 */
    private final FilterState filterState = new FilterState();

    private final Consumer<Path> onSwitchRepo;
    private final Runnable onOpenOther;

    private RepositorySession currentSession;
    private ActiveTab activeTab = ActiveTab.HISTORY;
    private boolean showingDetail;
    private StatsService.Report currentStatsReport;
    private boolean statsDirty;
    /** P7 是模态对话框，但主窗口场景级 Ctrl+D 仍会收到按键；用它阻止嵌套打开多个 P7。 */
    private boolean bookmarkEditorOpen;
    /** 当前会话的仓库，用于切换失败后把下拉框复位。 */
    private String currentRepoId;
    /** 程序化修改选项时不触发"切换仓库"。 */
    private boolean updatingSelector;

    public WorkspaceView(ObservableValue<TimeDisplay> timeDisplay,
                         DiffService diffService,
                         BookmarkService bookmarkService,
                         Executor backgroundExecutor,
                         Runnable onHome,
                         Runnable onRefresh,
                         Consumer<Path> onSwitchRepo,
                         Runnable onOpenOther,
                         Runnable onOpenSettings) {
        Objects.requireNonNull(timeDisplay, "timeDisplay");
        this.bookmarkService = Objects.requireNonNull(bookmarkService, "bookmarkService");
        this.onSwitchRepo = Objects.requireNonNull(onSwitchRepo, "onSwitchRepo");
        this.onOpenOther = Objects.requireNonNull(onOpenOther, "onOpenOther");
        getStyleClass().add("workspace-view");
        historyView = new HistoryView(timeDisplay, filterState, diffService, backgroundExecutor,
                this::openCommitDetail, this::openBookmarkEditor, this::showStatusHint);
        statsView = new StatsView(historyView::resetFilters, this::editFiltersFromStats, this::drillDownToAuthor);
        historyView.visibleCountProperty().addListener((observable, previous, current) -> {
            if (activeTab == ActiveTab.HISTORY && !showingDetail) {
                updateHistoryStatus();
            }
        });
        historyView.filterResultProperty().addListener((observable, previous, current) -> markStatsDirtyAndRefresh());
        filterState.dateRangeProperty().addListener((observable, previous, current) -> statsView.clearManualGranularity());
        filterState.startDateProperty().addListener((observable, previous, current) -> statsView.clearManualGranularity());
        filterState.endDateProperty().addListener((observable, previous, current) -> statsView.clearManualGranularity());
        statusHintTimer.setOnFinished(event -> updateHistoryStatus());
        commitDetailView = new CommitDetailView(
                diffService, backgroundExecutor, timeDisplay, this::returnToHistory, this::updateDetailStatus,
                this::openBookmarkEditor);

        contentHost.getChildren().addAll(historyView, statsView, commitDetailView);
        setTop(createToolbar(onHome, onRefresh, Objects.requireNonNull(onOpenSettings, "onOpenSettings")));
        setLeft(createNavigation());
        setCenter(contentHost);
        setBottom(createStatusBar());
        showHistoryPanel();
    }

    /**
     * 显示一个新打开（或刷新后）的仓库。空仓库也进工作区，只是内容区显示空状态（§2.2.2）。
     *
     * @param resetFilters true 表示这是一次新的打开：筛选条件回到"全部"（§3.1 表 6，条件不写盘）并按
     *                     记录中的 {@code lastActiveTab} 进入对应子页（T03）；
     *                     false 表示 F5 刷新，条件与当前子页（P3 或 P4）保留（T22）
     */
    public void setSession(RepositorySession session, List<RepositoryRecord> recent, boolean resetFilters) {
        currentSession = session;
        commitDetailView.clear();
        if (resetFilters) {
            statsView.clear();
            currentStatsReport = null;
            activeTab = resolveSupportedTab(session.record().lastActiveTab());
        }
        statsDirty = true;

        session.head().ifPresentOrElse(this::showHead, () -> {
            headLabel.setText("HEAD：还没有提交");
            headLabel.setTooltip(null);
        });
        // git 的提示（例如重命名检测被跳过）：状态栏显示摘要，悬停显示全文
        warningLabel.setText(String.join("；", session.warnings()));
        warningLabel.setTooltip(session.warnings().isEmpty() ? null
                : new Tooltip(String.join("\n", session.warnings())));
        // 重置条件放在换数据之后由列表层完成：否则会拿旧仓库的提交反复重筛一遍
        historyView.setSession(session, resetFilters);
        historyView.setBookmarkedHashes(bookmarkService.bookmarkedHashes(session.record().repoId()));
        setRecent(recent, session.record().repoId());
        if (activeTab == ActiveTab.STATS) {
            showStatsPanel();
        } else {
            showHistoryPanel();
        }
    }

    /** 内存中记录的当前停留子页（T07、§3.6 ⑦⑧）；P5 详情页归属于 HISTORY。 */
    public ActiveTab activeTab() {
        return activeTab;
    }

    /**
     * 把记录中的 {@code lastActiveTab} 映射到当前版本已落地的子页：#16 接入书签页（P6）前，
     * BOOKMARKS 先安全回退到 HISTORY（#12）；接入 P6 后直接保留 BOOKMARKS。
     */
    static ActiveTab resolveSupportedTab(ActiveTab tab) {
        return tab == ActiveTab.STATS ? ActiveTab.STATS : ActiveTab.HISTORY;
    }

    private void showHead(HeadInfo head) {
        if (head.detached()) {
            headLabel.setText("HEAD：分离头指针 · " + head.shortHash());
            headTooltip.setText(DETACHED_HEAD_HELP);
            headLabel.setTooltip(headTooltip);
        } else {
            headLabel.setText("HEAD：" + head.branchName() + " · " + head.shortHash());
            headLabel.setTooltip(null);
        }
    }

    /**
     * 刷新工具栏下拉框。传入的列表已由服务层按"最近打开的仓库"规则排好序，
     * 界面不再重复过滤与排序（§2.2.1 ③）。
     */
    public void setRecent(List<RepositoryRecord> recent, String currentRepoId) {
        this.currentRepoId = currentRepoId;
        List<RepoChoice> items = new ArrayList<>(recent.size() + 1);
        for (RepositoryRecord record : recent) {
            items.add(new RepoChoice(record.displayName(), record));
        }
        items.add(OPEN_OTHER);

        updatingSelector = true;
        repoSelector.getItems().setAll(items);
        selectCurrent();
        updatingSelector = false;
    }

    /** 切换仓库失败后把下拉框复位到当前会话（§2.3.1 规则(3)：原会话保持不变）。 */
    public void restoreSelection() {
        updatingSelector = true;
        selectCurrent();
        updatingSelector = false;
    }

    /** P3 列表与摘要的分隔比例；退出时写入 settings.json（§3.6 ⑧）。 */
    public double historySplit() {
        return historyView.historySplit();
    }

    /** 启动时恢复上次的分隔比例（0.3～0.8，超出范围的值已被持久化层回退）。 */
    public void setHistorySplit(double split) {
        historyView.setHistorySplit(split);
    }

    /** 离开工作区时释放对提交数据的引用并取消后台任务。 */
    public void clear() {
        statusHintTimer.stop();
        currentSession = null;
        currentStatsReport = null;
        activeTab = ActiveTab.HISTORY;
        commitDetailView.clear();
        historyView.clear();
        historyView.setBookmarkedHashes(Set.of());
        statsView.clear();
        statsDirty = false;
        showHistoryPanel();
    }

    /** 切换到"提交历史"子页（Ctrl+1）；若当前正在 P5 详情页，则返回列表（T09）。 */
    public void showHistory() {
        if (showingDetail) {
            returnToHistory();
        } else {
            showHistoryPanel();
        }
    }

    /** 切换到"贡献统计"子页（Ctrl+2），不重新读取仓库（T07）。 */
    public void showStats() {
        if (currentSession == null) {
            return;
        }
        if (showingDetail) {
            commitDetailView.clear();
        }
        showStatsPanel();
    }

    public void detailBack() {
        if (showingDetail) {
            returnToHistory();
        }
    }

    public void detailPrevious() {
        if (showingDetail) {
            commitDetailView.goPrevious();
        }
    }

    public void detailNext() {
        if (showingDetail) {
            commitDetailView.goNext();
        }
    }

    /** Ctrl+D：P3 编辑当前选中提交，P5 编辑当前查看提交；其他页面忽略。 */
    public void openBookmarkForCurrent() {
        if (currentSession == null || activeTab != ActiveTab.HISTORY || bookmarkEditorOpen) {
            return;
        }
        CommitRecord commit = showingDetail
                ? commitDetailView.currentCommit().orElse(null)
                : historyView.selectedCommit();
        if (commit == null) {
            showStatusHint("请先选择一条提交，再按 Ctrl+D");
            return;
        }
        openBookmarkEditor(commit);
    }

    private void openBookmarkEditor(CommitRecord commit) {
        if (currentSession == null || commit == null || bookmarkEditorOpen) {
            return;
        }
        bookmarkEditorOpen = true;
        try {
            CommitBookmark draft = bookmarkService.draftFor(currentSession.record().repoId(), commit);
            BookmarkDialog.show(getScene().getWindow(), bookmarkService, commit, draft)
                    .ifPresent(result -> {
                        Set<String> hashes = bookmarkService.bookmarkedHashes(currentSession.record().repoId());
                        historyView.setBookmarkedHashes(hashes);
                        showStatusHint(result.action() == BookmarkDialog.Action.SAVED
                                ? "书签已保存" : "书签已删除");
                    });
        } catch (IllegalArgumentException e) {
            MessageDialog.inform(getScene().getWindow(), "无法打开书签", e.getMessage());
        } finally {
            bookmarkEditorOpen = false;
        }
    }

    private void openCommitDetail(CommitRecord commit, List<String> snapshotHashes) {
        if (currentSession == null) {
            return;
        }
        historyView.saveScrollPosition();
        showDetailPanel();
        commitDetailView.open(currentSession, commit.hash(), snapshotHashes);
    }

    private void returnToHistory() {
        String lastViewedHash = commitDetailView.currentHash();
        commitDetailView.clear();
        showHistoryPanel();
        historyView.restoreAfterDetail(lastViewedHash);
    }

    private void showHistoryPanel() {
        activeTab = ActiveTab.HISTORY;
        showingDetail = false;
        showPanel(historyNav, historyView);
        updateHistoryStatus();
    }

    private void showStatsPanel() {
        statusHintTimer.stop();
        activeTab = ActiveTab.STATS;
        showingDetail = false;
        if (statsDirty) {
            refreshStatsView();
        }
        showPanel(statsNav, statsView);
        updateStatsStatus();
    }

    private void showDetailPanel() {
        activeTab = ActiveTab.HISTORY;
        showingDetail = true;
        showPanel(historyNav, commitDetailView);
        shortcutsLabel.setText(DETAIL_SHORTCUTS);
    }

    private void showPanel(ToggleButton nav, Node activeContent) {
        nav.setSelected(true);
        for (Node child : contentHost.getChildren()) {
            boolean active = child == activeContent;
            child.setVisible(active);
            child.setManaged(active);
        }
    }

    private void markStatsDirtyAndRefresh() {
        statsDirty = true;
        if (currentSession != null && activeTab == ActiveTab.STATS && !showingDetail) {
            refreshStatsView();
            updateStatsStatus();
        }
    }

    private void refreshStatsView() {
        if (currentSession == null) {
            return;
        }
        HistoryView.FilterResult result = historyView.filterResultProperty().get();
        StatsService.Report report = StatsService.summarize(
                result.commits(), result.criteria(), result.timeDisplay());
        String scopeSummary = StatsService.describeScope(
                result.dateRange(), result.criteria(), currentSession.authors());
        currentStatsReport = report;
        statsView.update(report, scopeSummary, !currentSession.hasCommits(),
                new StatsView.DateScope(result.dateRange(), result.criteria().from(), result.criteria().to()),
                result.timeDisplay());
        statsDirty = false;
    }

    /** Ctrl+F：仅在 P3 时把光标移到筛选栏的关键词框（§2.3.5 表 5）。 */
    public void focusKeyword() {
        if (activeTab == ActiveTab.HISTORY && !showingDetail) {
            historyView.focusKeyword();
        }
    }

    /** ① "修改筛选"：回到 P3 并把焦点放到筛选栏的关键词输入框（§2.2.3 ①、#12）。 */
    private void editFiltersFromStats() {
        showHistoryPanel();
        Platform.runLater(historyView::focusKeyword);
    }

    /** T11：在 P4 单击作者柱子 / 堆叠条 / 明细表行，回到 P3 并仅替换作者条件，其余条件不变。 */
    private void drillDownToAuthor(String email) {
        showHistoryPanel();
        filterState.onlyAuthor(email);
    }

    /**
     * 状态栏（P3）：提交总数、当前显示数、作者数与缓存状态（§2.2.2 ⑦）。
     *
     * <p>缓存状态由服务层给成一句话（"已从本地缓存加载（构建于 …）"），这里只管拼接：
     * 界面不需要知道"命中""重建""写失败"分别是哪种情况。
     */
    private void updateHistoryStatus() {
        statusHintTimer.stop();
        if (activeTab != ActiveTab.HISTORY || showingDetail) {
            return;
        }
        int total = currentSession == null ? 0 : currentSession.commitCount();
        int authors = currentSession == null ? 0 : currentSession.authorCount();
        StringBuilder summary = new StringBuilder()
                .append("提交 ").append(total)
                .append(" · 显示 ").append(historyView.visibleCountProperty().get())
                .append(" · 作者 ").append(authors);
        String cacheText = currentSession == null ? "" : currentSession.cacheStatus().describe();
        if (!cacheText.isEmpty()) {
            summary.append(" · ").append(cacheText);
        }
        statusSummaryLabel.setText(summary.toString());
        shortcutsLabel.setText(HISTORY_SHORTCUTS);
    }

    /** 状态栏（P4）：总提交数、统计范围内条数、统计参与作者数。 */
    private void updateStatsStatus() {
        statusHintTimer.stop();
        if (activeTab != ActiveTab.STATS || showingDetail) {
            return;
        }
        int total = currentSession == null ? 0 : currentSession.commitCount();
        int visible = currentStatsReport == null ? 0 : currentStatsReport.totalCommits();
        int authors = currentStatsReport == null ? 0 : currentStatsReport.authorCount();
        statusSummaryLabel.setText("共 " + total + " 条提交 · 统计范围内 " + visible + " 条 · " + authors + " 位作者");
        shortcutsLabel.setText(STATS_SHORTCUTS);
    }

    /** 摘要区等位置的临时提示（如父提交不在筛选结果中），显示在状态栏。 */
    private void showStatusHint(String hint) {
        if (activeTab == ActiveTab.HISTORY && !showingDetail && hint != null && !hint.isBlank()) {
            statusSummaryLabel.setText(hint);
            statusHintTimer.stop();
            statusHintTimer.playFromStart();
        }
    }

    private void updateDetailStatus(CommitRecord commit) {
        if (showingDetail && commit != null) {
            statusSummaryLabel.setText("提交 " + commit.shortHash()
                    + " · " + commit.filesChanged() + " 个文件 · 文本差异按需读取");
            shortcutsLabel.setText(DETAIL_SHORTCUTS);
        }
    }

    /** 同步状态栏中的持久化警告/恢复提醒（与具体仓库会话无关，切换或刷新仓库不会清掉它）。 */
    public void setPersistenceNotice(Optional<PersistenceNoticeBoard.StatusBarSummary> summaryOpt,
                                     Runnable onOpenDataDirectory, Runnable onDismissDismissible) {
        Objects.requireNonNull(summaryOpt, "summaryOpt");
        Objects.requireNonNull(onOpenDataDirectory, "onOpenDataDirectory");
        Objects.requireNonNull(onDismissDismissible, "onDismissDismissible");
        if (summaryOpt.isEmpty()) {
            persistenceStatusBox.setVisible(false);
            persistenceStatusBox.setManaged(false);
            return;
        }
        PersistenceNoticeBoard.StatusBarSummary summary = summaryOpt.get();
        persistenceLabel.setText(summary.text());
        persistenceLabel.getStyleClass().removeAll("status-warning", "status-info");
        persistenceLabel.getStyleClass().add(summary.severe() ? "status-warning" : "status-info");
        persistenceLabel.setTooltip(summary.tooltip().isBlank() ? null : new Tooltip(summary.tooltip()));

        openDataDirectoryLink.setVisible(summary.hasOpenDataDirectory());
        openDataDirectoryLink.setManaged(summary.hasOpenDataDirectory());
        openDataDirectoryLink.setOnAction(event -> onOpenDataDirectory.run());

        dismissNoticeButton.setVisible(summary.hasDismissible());
        dismissNoticeButton.setManaged(summary.hasDismissible());
        dismissNoticeButton.setOnAction(event -> onDismissDismissible.run());

        persistenceStatusBox.setVisible(true);
        persistenceStatusBox.setManaged(true);
    }

    private void selectCurrent() {
        int index = -1;
        List<RepoChoice> items = repoSelector.getItems();
        for (int i = 0; i < items.size(); i++) {
            RepositoryRecord record = items.get(i).record();
            if (record != null && record.repoId().equals(currentRepoId)) {
                index = i;
                break;
            }
        }
        repoSelector.getSelectionModel().select(index);
    }

    private ToolBar createToolbar(Runnable onHome, Runnable onRefresh, Runnable onOpenSettings) {
        Button homeButton = new Button("⌂ 首页");
        homeButton.setTooltip(new Tooltip("回到欢迎页"));
        homeButton.setOnAction(event -> onHome.run());

        repoSelector.getStyleClass().add("repo-selector");
        repoSelector.setTooltip(new Tooltip("切换最近打开的仓库"));
        repoSelector.setPrefWidth(220);
        repoSelector.setConverter(new StringConverter<>() {
            @Override
            public String toString(RepoChoice choice) {
                return choice == null ? "" : choice.label();
            }

            @Override
            public RepoChoice fromString(String text) {
                return null;
            }
        });
        repoSelector.setOnAction(event -> {
            if (updatingSelector) {
                return;
            }
            RepoChoice choice = repoSelector.getSelectionModel().getSelectedItem();
            if (choice == null) {
                return;
            }
            if (choice.record() == null) {
                onOpenOther.run();
            } else {
                onSwitchRepo.accept(choice.record().repoPath());
            }
        });

        headLabel.getStyleClass().add("head-label");
        headTooltip.setShowDelay(Duration.millis(300));
        headTooltip.setWrapText(true);
        headTooltip.setMaxWidth(360);

        Pane spacer = new Pane();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button refreshButton = new Button("⟳ 刷新");
        refreshButton.setTooltip(new Tooltip("重新读取提交历史（F5）"));
        refreshButton.setOnAction(event -> onRefresh.run());

        Button settingsButton = new Button("设置");
        settingsButton.setTooltip(new Tooltip("打开设置（Ctrl+,）"));
        settingsButton.setOnAction(event -> onOpenSettings.run());

        ToolBar toolbar = new ToolBar(homeButton, repoSelector, headLabel, spacer, refreshButton, settingsButton);
        toolbar.getStyleClass().add("workspace-toolbar");
        return toolbar;
    }

    private VBox createNavigation() {
        ToggleGroup group = new ToggleGroup();
        historyNav.setToggleGroup(group);
        historyNav.setTooltip(new Tooltip("提交历史（Ctrl+1）"));
        historyNav.setMaxWidth(Double.MAX_VALUE);
        historyNav.setOnAction(event -> showHistory());

        statsNav.setToggleGroup(group);
        statsNav.setTooltip(new Tooltip("贡献统计（Ctrl+2）"));
        statsNav.setMaxWidth(Double.MAX_VALUE);
        statsNav.setOnAction(event -> showStats());

        // 导航项始终有一个处于选中状态：再次点击当前项不会取消选中
        group.selectedToggleProperty().addListener((observable, previous, current) -> {
            if (current == null && previous != null) {
                previous.setSelected(true);
            }
        });

        VBox navigation = new VBox(4, historyNav, statsNav);
        navigation.getStyleClass().add("workspace-nav");
        return navigation;
    }

    private HBox createStatusBar() {
        Pane spacer = new Pane();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        warningLabel.getStyleClass().add("status-warning");
        openDataDirectoryLink.getStyleClass().add("status-link");
        dismissNoticeButton.getStyleClass().add("status-dismiss");
        dismissNoticeButton.setTooltip(new Tooltip("关闭可忽略的提示"));
        persistenceStatusBox.setAlignment(Pos.CENTER_LEFT);
        persistenceStatusBox.setVisible(false);
        persistenceStatusBox.setManaged(false);
        HBox statusBar = new HBox(12, statusSummaryLabel, warningLabel, persistenceStatusBox, spacer, shortcutsLabel);
        statusBar.setAlignment(Pos.CENTER_LEFT);
        statusBar.getStyleClass().add("status-bar");
        return statusBar;
    }

    /** 下拉框的一项：仓库记录，或结尾的"打开其他…"（{@code record} 为 null）。 */
    private record RepoChoice(String label, RepositoryRecord record) {
    }
}
