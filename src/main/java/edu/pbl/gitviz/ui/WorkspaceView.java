package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.ActiveTab;
import edu.pbl.gitviz.model.AppSettings;
import edu.pbl.gitviz.model.CommitBookmark;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.FilterPreset;
import edu.pbl.gitviz.model.HeadInfo;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.service.BookmarkEntry;
import edu.pbl.gitviz.service.BookmarkService;
import edu.pbl.gitviz.service.CacheStatus;
import edu.pbl.gitviz.service.DiffService;
import edu.pbl.gitviz.service.FilterPresetService;
import edu.pbl.gitviz.service.FilterSnapshot;
import edu.pbl.gitviz.service.FilterState;
import edu.pbl.gitviz.service.PersistenceNoticeBoard;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.service.StatsService;
import edu.pbl.gitviz.service.TimeDisplay;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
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
 * P3 提交历史、P4 贡献统计、P6 书签笔记在内容区中通过左侧导航或 Ctrl+1/2/3 原地切换（T07）；
 * P5 提交详情与差异页作为 P3 的下级页面在内容区中替换 P3 显示（保留滚动位置与选中状态）。
 * P7 书签编辑与 P9 失效书签说明是模态对话框，不占内容区（§2.2.5 ③④⑤、T23、T14）。
 */
public final class WorkspaceView extends BorderPane {

    private static final String DETACHED_HEAD_HELP =
            "分离头指针：HEAD 没有指向任何分支，而是直接指向某个提交"
                    + "（例如检出了某个历史提交或标签）。\n"
                    + "在这种状态下做的新提交不属于任何分支，切换走之后可能很难再找到。";

    private static final String HISTORY_SHORTCUTS =
            "Enter 查看差异 · F5 刷新 · Ctrl+1/2/3 切换 · Ctrl+F 筛选";
    private static final String STATS_SHORTCUTS = "F5 刷新 · Ctrl+1/2/3 切换";
    private static final String BOOKMARKS_SHORTCUTS = "Ctrl+F 搜索 · Enter 编辑 · Ctrl+1/2/3 切换";
    private static final String DETAIL_SHORTCUTS = "Alt+↑ / Alt+↓ 上一条 / 下一条 · Esc 返回列表";
    private static final String BOOKMARKS_STORAGE_HINT = "书签与笔记保存在本地 bookmarks.json，修改后立即保存";

    /** 下拉框最后一项：回到选择目录的流程（T21）。 */
    private static final RepoChoice OPEN_OTHER = new RepoChoice("打开其他…", null);

    /** HEAD 胶囊：圆点 + 文字，正常态绿、分离头指针切 .is-detached 转琥珀（spec 6.2）。 */
    private final Label headDot = new Label();
    private final Label headLabel = new Label();
    private final HBox headPill = new HBox(8, headDot, headLabel);
    private final Tooltip headTooltip = new Tooltip();
    private final Label statusSummaryLabel = new Label();
    /** 缓存状态：语义色圆点 + 服务层给的说明文字，P3 状态栏中部（spec 6.2）。 */
    private final Label cacheDot = new Label();
    private final Label cacheLabel = new Label();
    private final HBox cacheStatusBox = new HBox(8, cacheDot, cacheLabel);
    private final Label warningLabel = new Label();
    private final Label persistenceLabel = new Label();
    private final Hyperlink openDataDirectoryLink = new Hyperlink("打开数据目录");
    private final Button dismissNoticeButton = new Button("×");
    private final HBox persistenceStatusBox = new HBox(8, persistenceLabel, openDataDirectoryLink, dismissNoticeButton);
    private final Label shortcutsLabel = new Label();
    /** 临时提示显示几秒后恢复 §2.2.2 ⑦ 的统计，避免永久覆盖。 */
    private final PauseTransition statusHintTimer = new PauseTransition(Duration.seconds(4));
    /** 导航项只放图形（标题 + 右侧快捷键提示），文字由 {@link #createNavItem} 组装。 */
    private final ToggleButton historyNav = new ToggleButton();
    private final ToggleButton statsNav = new ToggleButton();
    private final ToggleButton bookmarksNav = new ToggleButton();
    private final ComboBox<RepoChoice> repoSelector = new ComboBox<>();
    private final StackPane contentHost = new StackPane();
    private final HistoryView historyView;
    private final StatsView statsView;
    private final BookmarksView bookmarksView;
    private final CommitDetailView commitDetailView;
    private final BookmarkService bookmarkService;
    private final FilterPresetService filterPresetService;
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
    private boolean savePresetOpen;
    /** 打开仓库期间应用默认方案若发现作者邮箱不存在，等子页与状态栏刷新后再放提示。 */
    private boolean applyingSession;
    private String pendingApplyHint;
    /** T12：从 P6 进入 P5 且需要先清空筛选时，等详情页显示后再把这句话放到状态栏。 */
    private String pendingDetailHint;
    /** 当前会话的仓库，用于切换失败后把下拉框复位。 */
    private String currentRepoId;
    /** 程序化修改选项时不触发"切换仓库"。 */
    private boolean updatingSelector;

    public WorkspaceView(ObservableValue<TimeDisplay> timeDisplay,
                         DiffService diffService,
                         BookmarkService bookmarkService,
                         FilterPresetService filterPresetService,
                         Executor backgroundExecutor,
                         Runnable onHome,
                         Runnable onRefresh,
                         Consumer<Path> onSwitchRepo,
                         Runnable onOpenOther,
                         Runnable onOpenSettings) {
        Objects.requireNonNull(timeDisplay, "timeDisplay");
        this.bookmarkService = Objects.requireNonNull(bookmarkService, "bookmarkService");
        this.filterPresetService = Objects.requireNonNull(filterPresetService, "filterPresetService");
        this.onSwitchRepo = Objects.requireNonNull(onSwitchRepo, "onSwitchRepo");
        this.onOpenOther = Objects.requireNonNull(onOpenOther, "onOpenOther");
        getStyleClass().add("workspace-view");
        historyView = new HistoryView(timeDisplay, filterState, diffService, backgroundExecutor,
                this::openCommitDetail, this::openBookmarkEditor,
                this::openSavePresetDialog, this::applyPreset, this::deletePreset,
                this::showStatusHint);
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
        statusHintTimer.setOnFinished(event -> refreshStatusBar());
        commitDetailView = new CommitDetailView(
                diffService, backgroundExecutor, timeDisplay, this::returnToHistory, this::updateDetailStatus,
                this::openBookmarkEditor);
        bookmarksView = new BookmarksView(timeDisplay, this::openCommitFromBookmark, this::editBookmarkEntry,
                this::handleDanglingBookmark);

        contentHost.getChildren().addAll(historyView, statsView, commitDetailView, bookmarksView);
        setTop(createToolbar(onHome, onRefresh, Objects.requireNonNull(onOpenSettings, "onOpenSettings")));
        setLeft(createNavigation());
        setCenter(contentHost);
        setBottom(createStatusBar());
        showHistoryPanel();
    }

    /**
     * 把设置里的差异默认值传给 P5（#19）：字号立即生效，默认选项在下次进入 P5 时生效
     * （正在浏览时不会改动用户刚调过的选项，§2.2.4 ⑤）。
     */
    public void applyDiffSettings(AppSettings settings) {
        commitDetailView.applyDiffSettings(settings);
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
            headPill.getStyleClass().remove("is-detached");
            setHeadTooltip(null);
        });
        // git 的提示（例如重命名检测被跳过）：状态栏显示摘要，悬停显示全文
        warningLabel.setText(String.join("；", session.warnings()));
        warningLabel.setTooltip(session.warnings().isEmpty() ? null
                : new Tooltip(String.join("\n", session.warnings())));
        // 重置条件放在换数据之后由列表层完成：否则会拿旧仓库的提交反复重筛一遍
        String repoId = session.record().repoId();
        List<FilterPreset> repoPresets = filterPresetService.forRepository(repoId);
        String defaultPresetId = filterPresetService.defaultPresetFor(repoId)
                .map(FilterPreset::presetId).orElse(null);
        // 空仓库跳过自动应用默认方案；正常非空仓库打开时自动应用默认方案（T03）
        FilterPreset initialDefaultPreset = (resetFilters && session.hasCommits())
                ? filterPresetService.defaultPresetFor(repoId).orElse(null)
                : null;
        pendingApplyHint = null;
        applyingSession = true;
        try {
            historyView.setSession(session, resetFilters, repoPresets, defaultPresetId, initialDefaultPreset);
        } finally {
            applyingSession = false;
        }
        historyView.setBookmarkedHashes(bookmarkService.bookmarkedHashes(repoId));
        AuthorColors authorColors = AuthorColors.fromAuthors(session.authors());
        statsView.setAuthorColors(authorColors);
        bookmarksView.setAuthorColors(authorColors);
        // 书签的有效 / 失效要用本次打开的提交表匹配，所以按会话重建，而不是复用上一次的结果
        bookmarksView.setEntries(bookmarkService.entries(repoId, session));
        setRecent(recent, repoId);
        if (activeTab == ActiveTab.STATS) {
            showStatsPanel();
        } else if (activeTab == ActiveTab.BOOKMARKS) {
            showBookmarksPanel();
        } else {
            showHistoryPanel();
        }
        if (pendingApplyHint != null) {
            showStatusHint(pendingApplyHint);
            pendingApplyHint = null;
        }
    }

    /**
     * 阶段二后台文件变更统计完成后平滑更新当前会话，不退出 P5 详情页、不清空选中与筛选状态。
     */
    public void updateSessionStats(RepositorySession fullSession) {
        if (currentSession == null || !currentSession.repoRoot().equals(fullSession.repoRoot())) {
            return;
        }
        currentSession = fullSession;
        warningLabel.setText(String.join("；", fullSession.warnings()));
        warningLabel.setTooltip(fullSession.warnings().isEmpty() ? null
                : new Tooltip(String.join("\n", fullSession.warnings())));
        historyView.updateSessionStats(fullSession);
        commitDetailView.updateSessionStats(fullSession);
        markStatsDirtyAndRefresh();
        refreshStatusBar();
    }

    /** 阶段二后台缓存写盘完成后更新状态栏的缓存结论（如已写入 / 未能写入缓存）。 */
    public void updateCacheStatus(CacheStatus cacheStatus) {
        if (currentSession == null) {
            return;
        }
        currentSession = currentSession.withCacheStatus(cacheStatus);
        refreshStatusBar();
    }

    /** 内存中记录的当前停留子页（T07、§3.6 ⑦⑧）；P5 详情页归属于 HISTORY。 */
    public ActiveTab activeTab() {
        return activeTab;
    }

    /**
     * 把记录中的 {@code lastActiveTab} 映射到当前版本已落地的子页。P3、P4、P6 都已接入，
     * 只有空值（旧文件里没有该字段）回到 HISTORY。
     */
    static ActiveTab resolveSupportedTab(ActiveTab tab) {
        return tab == null ? ActiveTab.HISTORY : tab;
    }

    /**
     * HEAD 胶囊的文案与状态。分离头指针不仅要改文字，还要切 {@code .is-detached}
     * 把底色从新增绿换成警告琥珀，并保留面向初学者的悬浮解释（spec 6.2）。
     *
     * <p>两种状态都挂 tooltip：胶囊限宽 320 且截断，长分支名（约 30 字以上）在 960 宽下会被省略，
     * 没有 tooltip 就再也看不到全名，与 AC 第 3 条"无文字截断"冲突。分离头指针优先给解释，
     * 解释里已经带上了分支名与短哈希。
     */
    private void showHead(HeadInfo head) {
        headLabel.setText(headPillText(head));
        headPill.getStyleClass().remove("is-detached");
        if (head.detached()) {
            headPill.getStyleClass().add("is-detached");
            setHeadTooltip(DETACHED_HEAD_HELP);
        } else {
            setHeadTooltip(headPillText(head));
        }
    }

    /** 胶囊是 HBox，没有 {@code setTooltip}：用 {@link Tooltip#install} 挂到容器上。 */
    private void setHeadTooltip(String text) {
        if (text == null) {
            Tooltip.uninstall(headPill, headTooltip);
            return;
        }
        headTooltip.setText(text);
        Tooltip.install(headPill, headTooltip);
    }

    static String headPillText(HeadInfo head) {
        return head.detached()
                ? "HEAD：分离头指针 · " + head.shortHash()
                : "HEAD：" + head.branchName() + " · " + head.shortHash();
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
        pendingDetailHint = null;
        pendingApplyHint = null;
        commitDetailView.clear();
        historyView.clear();
        historyView.setBookmarkedHashes(Set.of());
        bookmarksView.setAuthorColors(AuthorColors.EMPTY);
        bookmarksView.setEntries(List.of());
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

    /** 切换到"书签笔记"子页（Ctrl+3），不重新读取仓库（T07）。 */
    public void showBookmarks() {
        if (currentSession == null) {
            return;
        }
        if (showingDetail) {
            commitDetailView.clear();
        }
        showBookmarksPanel();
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
        CommitBookmark draft;
        try {
            draft = bookmarkService.draftFor(currentSession.record().repoId(), commit);
        } catch (IllegalArgumentException e) {
            MessageDialog.inform(getScene().getWindow(), "无法打开书签", e.getMessage());
            return;
        }
        openBookmarkEditor(draft);
    }

    /** P6 的 Enter / 右键"编辑…"（T14）：书签已在手，直接编辑副本；失效书签也允许编辑笔记。 */
    private void editBookmarkEntry(BookmarkEntry entry) {
        if (entry == null) {
            return;
        }
        openBookmarkEditor(entry.bookmark());
    }

    /** 打开 P7；保存或删除成功后同时刷新 P3 的 ★ 与 P6 的卡片（T15）。 */
    private void openBookmarkEditor(CommitBookmark draft) {
        if (currentSession == null || draft == null || bookmarkEditorOpen) {
            return;
        }
        bookmarkEditorOpen = true;
        try {
            BookmarkDialog.show(getScene().getWindow(), bookmarkService, draft)
                    .ifPresent(result -> {
                        refreshBookmarks();
                        showStatusHint(result.action() == BookmarkDialog.Action.SAVED
                                ? "书签已保存" : "书签已删除");
                    });
        } finally {
            bookmarkEditorOpen = false;
        }
    }

    /** 书签变动后重读本仓库的书签：P3 的 ★ 与 P6 的卡片都基于同一份服务层数据。 */
    private void refreshBookmarks() {
        if (currentSession == null) {
            return;
        }
        String repoId = currentSession.record().repoId();
        historyView.setBookmarkedHashes(bookmarkService.bookmarkedHashes(repoId));
        bookmarksView.setEntries(bookmarkService.entries(repoId, currentSession));
    }

    /** T16 / T17：打开 P10 保存筛选方案；保存成功后刷新列表并选中新方案。 */
    private void openSavePresetDialog() {
        if (currentSession == null || savePresetOpen) {
            return;
        }
        savePresetOpen = true;
        try {
            String repoId = currentSession.record().repoId();
            FilterSnapshot snapshot = historyView.snapshotForPreset();
            SavePresetDialog.show(getScene().getWindow(), filterPresetService, repoId,
                            snapshot, currentSession.authors())
                    .ifPresent(result -> {
                        String defaultId = filterPresetService.defaultPresetFor(repoId)
                                .map(FilterPreset::presetId).orElse(null);
                        historyView.selectSavedPreset(result.preset(),
                                filterPresetService.forRepository(repoId), defaultId);
                        showStatusHint((result.overwritten() ? "已覆盖保存筛选方案“" : "已保存筛选方案“")
                                + result.preset().name() + "”");
                    });
        } finally {
            savePresetOpen = false;
        }
    }

    /** 应用筛选方案（T03 / 下拉框选择）：忽略当前仓库不存在的作者并在状态栏提示。 */
    private void applyPreset(FilterPreset preset) {
        if (currentSession == null || preset == null) {
            return;
        }
        FilterPresetService.ApplyResult result =
                filterPresetService.apply(preset, currentSession.authors(), filterState);
        String hint = PresetDropdownState.missingAuthorsHint(result.missingAuthorEmails());
        if (hint != null) {
            if (applyingSession) {
                pendingApplyHint = hint;
            } else {
                showStatusHint(hint);
            }
        }
    }

    /** 下拉框右侧删除按钮：只读拦截或经 P9 确认后删除；若删的是当前激活方案则同步重置筛选为“全部”。 */
    private void deletePreset(FilterPreset preset) {
        if (currentSession == null || preset == null) {
            return;
        }
        String repoId = currentSession.record().repoId();
        Window owner = getScene().getWindow();
        boolean isDefault = filterPresetService.defaultPresetFor(repoId)
                .map(p -> p.presetId().equals(preset.presetId()))
                .orElse(false);

        if (!filterPresetService.canPersist() || (isDefault && !filterPresetService.canPersistDefault())) {
            MessageDialog.inform(owner, "无法删除筛选方案",
                    "当前无法写入筛选方案或仓库记录文件，无法删除筛选方案。请检查数据目录权限或磁盘空间。");
            return;
        }

        String message = isDefault
                ? "确定要删除筛选方案“" + preset.name()
                        + "”吗？它是当前仓库的默认方案，删除后将取消默认设置，下次打开仓库不再自动应用。此操作无法撤销。"
                : "确定要删除筛选方案“" + preset.name() + "”吗？此操作无法撤销。";
        if (!MessageDialog.confirm(owner, "删除筛选方案", message, "删除方案")) {
            return;
        }

        FilterPresetService.DeleteResult deleted = filterPresetService.delete(repoId, preset.presetId());
        if (!deleted.removed()) {
            MessageDialog.inform(owner, "无法删除筛选方案",
                    "未找到该筛选方案（可能已被移除），请按 F5 刷新后重试。");
            return;
        }
        String defaultId = filterPresetService.defaultPresetFor(repoId)
                .map(FilterPreset::presetId).orElse(null);
        historyView.afterPresetDeleted(preset.presetId(), filterPresetService.forRepository(repoId), defaultId);
        showStatusHint("已删除筛选方案“" + preset.name() + "”");
    }

    /**
     * T12：双击有效书签进入该提交的 P5。该提交不在当前筛选结果中时先清空筛选再定位，
     * 并在状态栏提示（提示由 {@link #updateDetailStatus} 在详情页显示后放上去）。
     */
    private void openCommitFromBookmark(CommitRecord commit) {
        if (currentSession == null || commit == null) {
            return;
        }
        if (!historyView.containsVisible(commit.hash())) {
            // 走 HistoryView 而不是直接 filterState.reset()：筛选栏里可能有一个还没到期的关键词输入，
            // 只重置状态不会停掉那个 300 ms 计时器，它到期后会把刚清空的筛选重新筛上（T12）
            historyView.resetFilters();
            pendingDetailHint = "该提交原先不在筛选结果中，已清空筛选并定位到它";
        }
        openCommitDetail(commit, historyView.visibleHashes());
    }

    /** T23：双击失效书签，说明原因并让用户选择保留或删除。 */
    private void handleDanglingBookmark(BookmarkEntry entry) {
        if (currentSession == null || entry == null) {
            return;
        }
        Window owner = getScene().getWindow();
        MessageDialog.DanglingChoice choice = MessageDialog.chooseForDanglingBookmark(
                owner, entry.bookmark(), bookmarkService.canPersist());
        if (choice != MessageDialog.DanglingChoice.DELETE) {
            return;
        }
        BookmarkService.DeleteResult deleted = bookmarkService.delete(
                currentSession.record().repoId(), entry.bookmark().bookmarkId());
        if (!deleted.removed()) {
            MessageDialog.inform(owner, "无法删除书签",
                    "没有找到这条书签（可能已被移除），请按 F5 刷新仓库后重试。");
        } else if (!deleted.persisted()) {
            MessageDialog.inform(owner, "无法删除书签",
                    "当前无法写入 bookmarks.json，删除只在本次运行中生效。请检查数据目录权限或磁盘空间。");
        }
        refreshBookmarks();
        if (deleted.removed()) {
            showStatusHint("已删除失效书签");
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

    private void showBookmarksPanel() {
        statusHintTimer.stop();
        activeTab = ActiveTab.BOOKMARKS;
        showingDetail = false;
        showPanel(bookmarksNav, bookmarksView);
        updateBookmarksStatus();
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
        statsView.update(report, scopeSummary, !currentSession.hasCommits(), currentSession.statsReady(),
                new StatsView.DateScope(result.dateRange(), result.criteria().from(), result.criteria().to()),
                result.timeDisplay());
        statsDirty = false;
    }

    /** Ctrl+F：把光标移到当前子页的搜索框——P3 是筛选关键词，P6 是书签搜索（§2.3.5 表 5）。 */
    public void focusKeyword() {
        if (activeTab == ActiveTab.HISTORY && !showingDetail) {
            historyView.focusKeyword();
        } else if (activeTab == ActiveTab.BOOKMARKS) {
            bookmarksView.focusSearch();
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
     * 状态栏（P3）：左侧提交总数、当前显示数与作者数，中部缓存状态（语义色圆点 + 说明文字），
     * 右侧快捷键提示（spec 6.2、§2.2.2 ⑦）。
     *
     * <p>缓存结论由服务层给成一句话（"已从本地缓存加载（构建于 …）"），这里只负责选圆点的颜色：
     * 界面不需要知道"命中""重建""写失败"分别是哪种情况，只按 {@link CacheStatus.Kind} 分类。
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
        if (currentSession != null && !currentSession.statsReady()) {
            summary.append(" · 提交列表已就绪，正在后台统计文件变更…");
        }
        statusSummaryLabel.setText(summary.toString());
        showCacheStatus(currentSession == null ? null : currentSession.cacheStatus());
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
        String text = "共 " + total + " 条提交 · 统计范围内 " + visible + " 条 · " + authors + " 位作者";
        if (currentSession != null && !currentSession.statsReady()) {
            text += " · 正在后台统计文件变更…";
        }
        statusSummaryLabel.setText(text);
        showCacheStatus(null);
        shortcutsLabel.setText(STATS_SHORTCUTS);
    }

    /** 状态栏（P6）：说明书签与笔记的保存方式，数量汇总在列表底部（§2.2.5 ②）。 */
    private void updateBookmarksStatus() {
        statusHintTimer.stop();
        if (activeTab != ActiveTab.BOOKMARKS || showingDetail) {
            return;
        }
        statusSummaryLabel.setText(BOOKMARKS_STORAGE_HINT);
        showCacheStatus(null);
        shortcutsLabel.setText(BOOKMARKS_SHORTCUTS);
    }

    /**
     * 缓存状态圆点的语义色（spec 6.2）：绿=命中；蓝=全量构建或增量更新（都读了 Git）；
     * 琥珀=缓存损坏重建或写盘失败。没有缓存（空仓库、缓存关闭、只读跳过）不画圆点，只留文字。
     *
     * @return 圆点的样式类；不需要圆点时返回 {@code null}
     */
    static String cacheDotStyleClass(CacheStatus.Kind kind) {
        return switch (kind) {
            case HIT -> "is-hit";
            case FULL_BUILD, INCREMENTAL -> "is-build";
            case REBUILT_CORRUPT, WRITE_FAILED -> "is-rebuild";
            case NONE, DISABLED, SKIPPED -> null;
        };
    }

    /** 显示或收起缓存状态；文字始终留着（颜色不是唯一的信息来源），圆点只在有语义时出现。 */
    private void showCacheStatus(CacheStatus status) {
        String text = status == null ? "" : status.describe();
        cacheDot.getStyleClass().removeAll("is-hit", "is-build", "is-rebuild");
        cacheLabel.setText(text);
        String dotClass = status == null ? null : cacheDotStyleClass(status.kind());
        boolean showDot = !text.isEmpty() && dotClass != null;
        if (showDot) {
            cacheDot.getStyleClass().add(dotClass);
        }
        cacheDot.setVisible(showDot);
        cacheDot.setManaged(showDot);
        boolean show = !text.isEmpty();
        cacheStatusBox.setVisible(show);
        cacheStatusBox.setManaged(show);
    }

    /** 临时提示到期后，按当前所在的子页恢复状态栏，而不是一律回到 P3 的统计。 */
    private void refreshStatusBar() {
        if (currentSession == null) {
            return;
        }
        if (showingDetail) {
            updateDetailStatus(commitDetailView.currentCommit().orElse(null));
            return;
        }
        switch (activeTab) {
            case STATS -> updateStatsStatus();
            case BOOKMARKS -> updateBookmarksStatus();
            default -> updateHistoryStatus();
        }
    }

    /** 摘要区等位置的临时提示（如父提交不在筛选结果中、已清空筛选定位到书签），显示在状态栏。 */
    private void showStatusHint(String hint) {
        if (currentSession == null || hint == null || hint.isBlank()) {
            return;
        }
        statusSummaryLabel.setText(hint);
        statusHintTimer.stop();
        statusHintTimer.playFromStart();
    }

    private void updateDetailStatus(CommitRecord commit) {
        if (showingDetail && commit != null) {
            // 缓存状态只属于 P3 状态栏；进入 P5 就先收起，别等临时提示那 4 秒过去才消失
            showCacheStatus(null);
            String hint = pendingDetailHint;
            pendingDetailHint = null;
            if (hint != null) {
                statusSummaryLabel.setText(hint);
                shortcutsLabel.setText(DETAIL_SHORTCUTS);
                statusHintTimer.stop();
                statusHintTimer.playFromStart();
                return;
            }
            String filePart = commit.statsReady()
                    ? commit.filesChanged() + " 个文件"
                    : "文件变更按需读取中";
            statusSummaryLabel.setText("提交 " + commit.shortHash()
                    + " · " + filePart + " · 文本差异按需读取");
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

    private HBox createToolbar(Runnable onHome, Runnable onRefresh, Runnable onOpenSettings) {
        Button homeButton = new Button("⌂ 首页");
        homeButton.getStyleClass().add("gv-toolbar-home");
        homeButton.setTooltip(new Tooltip("回到欢迎页"));
        homeButton.setOnAction(event -> onHome.run());

        repoSelector.getStyleClass().add("repo-selector");
        repoSelector.setTooltip(new Tooltip("切换最近打开的仓库"));
        // 首选 220，窄窗口可压到 120：仓库名太长时优先压缩下拉框，不去挤右侧按钮
        repoSelector.setPrefWidth(220);
        repoSelector.setMinWidth(120);
        repoSelector.setMaxWidth(260);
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

        headPill.getStyleClass().add("gv-head-pill");
        headDot.getStyleClass().add("gv-head-pill-dot");
        headLabel.getStyleClass().add("gv-head-pill-text");
        // 分支名可能很长：胶囊整体限宽、文字截断，不能把右侧的刷新与设置挤出去
        headLabel.setTextOverrun(OverrunStyle.ELLIPSIS);
        headLabel.setMinWidth(0);
        headPill.setMinWidth(0);
        headPill.setMaxWidth(320);
        headTooltip.setShowDelay(Duration.millis(300));
        headTooltip.setWrapText(true);
        headTooltip.setMaxWidth(360);

        Label readOnlyBadge = new Label("只读");
        readOnlyBadge.getStyleClass().add("gv-readonly-badge");
        readOnlyBadge.setTooltip(new Tooltip("GitViz 只读取提交历史，不会执行任何写操作"));

        Pane spacer = new Pane();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button refreshButton = new Button("↻ 刷新");
        refreshButton.setTooltip(new Tooltip("重新读取提交历史（F5）"));
        refreshButton.setOnAction(event -> onRefresh.run());

        Button settingsButton = new Button("⚙ 设置");
        settingsButton.setTooltip(new Tooltip("打开设置（Ctrl+,）"));
        settingsButton.setOnAction(event -> onOpenSettings.run());

        // 用 HBox 而不是 ToolBar：ToolBar 的皮肤按首选宽度左对齐摆放、溢出时收进折叠按钮，
        // 既不会让下拉框吃掉剩余宽度，也不会把刷新与设置推向右端。工具栏横跨整窗、最小窗口 960，
        // 因此不设断点，改由"下拉框可压缩 + 胶囊截断 + 空白吸收"保证不溢出（spec 6.2、7.3）。
        HBox toolbar = new HBox(8, homeButton, repoSelector, headPill, readOnlyBadge,
                spacer, refreshButton, settingsButton);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        toolbar.getStyleClass().add("gv-toolbar");
        return toolbar;
    }

    private VBox createNavigation() {
        Label sectionCaption = new Label("工作区视图");
        sectionCaption.getStyleClass().add("gv-nav-section-title");

        ToggleGroup group = new ToggleGroup();
        historyNav.setToggleGroup(group);
        createNavItem(historyNav, "◷  提交历史", "Ctrl+1", "提交历史（Ctrl+1）", this::showHistory);

        statsNav.setToggleGroup(group);
        createNavItem(statsNav, "◔  贡献统计", "Ctrl+2", "贡献统计（Ctrl+2）", this::showStats);

        bookmarksNav.setToggleGroup(group);
        createNavItem(bookmarksNav, "★  书签笔记", "Ctrl+3", "书签笔记（Ctrl+3）", this::showBookmarks);

        // 导航项始终有一个处于选中状态：再次点击当前项不会取消选中
        UiSupport.keepOneSelected(group);

        VBox navigation = new VBox(4, sectionCaption, historyNav, statsNav, bookmarksNav);
        navigation.getStyleClass().add("gv-nav-rail");
        return navigation;
    }

    /**
     * 组装一个导航项：左侧 4px 主色指示条、标题、右对齐的快捷键提示（spec 6.2）。
     *
     * <p>标题与提示要贴住两端，图形区就必须和按钮内容区一样宽——Labeled 只按首选宽度摆放图形，
     * 不会自动撑满，因此这里把图形宽度绑到按钮宽度减去左右内边距与指示条。
     */
    private static void createNavItem(ToggleButton item, String title, String shortcut,
                                      String tooltip, Runnable action) {
        item.getStyleClass().add("gv-nav-item");
        item.setMaxWidth(Double.MAX_VALUE);
        item.setTooltip(new Tooltip(tooltip));
        item.setOnAction(event -> action.run());

        Label indicator = new Label();
        indicator.getStyleClass().add("gv-nav-indicator");
        Label label = new Label(title);
        label.getStyleClass().add("gv-nav-label");
        Label hint = new Label(shortcut);
        hint.getStyleClass().add("gv-nav-shortcut");
        hint.setMinWidth(Region.USE_PREF_SIZE);

        Pane gap = new Pane();
        HBox.setHgrow(gap, Priority.ALWAYS);

        HBox content = new HBox(8, indicator, label, gap, hint);
        content.setAlignment(Pos.CENTER_LEFT);
        // 图形区宽度 = 按钮宽度 − 左右内边距与描边：Region.getInsets() 已含 .gv-nav-item 的
        // padding 12×2 与 border-width 2×2。从布局结果推导而不是手抄 28，改 CSS 时不会静默错位。
        // 首次布局前按钮宽度还是 0，取 max(0, …) 免得算出负的首选宽度
        content.prefWidthProperty().bind(Bindings.createDoubleBinding(
                () -> Math.max(0, item.getWidth()
                        - item.getInsets().getLeft() - item.getInsets().getRight()),
                item.widthProperty()));
        item.setGraphic(content);
    }

    private HBox createStatusBar() {
        warningLabel.getStyleClass().add("status-warning");
        openDataDirectoryLink.getStyleClass().add("status-link");
        dismissNoticeButton.getStyleClass().add("status-dismiss");
        dismissNoticeButton.setTooltip(new Tooltip("关闭可忽略的提示"));
        persistenceStatusBox.setAlignment(Pos.CENTER_LEFT);
        persistenceStatusBox.setVisible(false);
        persistenceStatusBox.setManaged(false);

        cacheDot.getStyleClass().add("gv-cache-dot");
        cacheStatusBox.setAlignment(Pos.CENTER_LEFT);
        cacheStatusBox.setVisible(false);
        cacheStatusBox.setManaged(false);

        // 左侧计数是必须完整读到的信息，不参与压缩；右侧快捷键提示与中间缓存说明可截断
        statusSummaryLabel.setMinWidth(Region.USE_PREF_SIZE);
        cacheLabel.setMinWidth(0);
        cacheLabel.setTextOverrun(OverrunStyle.ELLIPSIS);
        shortcutsLabel.setMinWidth(0);
        shortcutsLabel.setTextOverrun(OverrunStyle.ELLIPSIS);

        // 左中右三段（spec 6.2）：两端各一个弹性空隙，缓存圆点才会落在中部而不是紧贴计数。
        // 两个空隙权重相同，空间不足时先各自压到 0，因此 960 宽下的截断顺序与原来一致
        Pane leftGap = new Pane();
        HBox.setHgrow(leftGap, Priority.ALWAYS);
        Pane rightGap = new Pane();
        HBox.setHgrow(rightGap, Priority.ALWAYS);

        HBox statusBar = new HBox(12, statusSummaryLabel, leftGap, cacheStatusBox, warningLabel,
                persistenceStatusBox, rightGap, shortcutsLabel);
        statusBar.setAlignment(Pos.CENTER_LEFT);
        statusBar.getStyleClass().add("gv-status-bar");
        return statusBar;
    }

    /** 下拉框的一项：仓库记录，或结尾的"打开其他…"（{@code record} 为 null）。 */
    private record RepoChoice(String label, RepositoryRecord record) {
    }
}
