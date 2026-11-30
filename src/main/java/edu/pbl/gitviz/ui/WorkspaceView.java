package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.HeadInfo;
import edu.pbl.gitviz.service.DiffService;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.service.TimeDisplay;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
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

import java.util.List;
import java.util.concurrent.Executor;

/**
 * 工作区外壳（§2.1"工作区布局"）：顶部工具栏、左侧导航、中间内容区、底部状态栏。
 * P5 提交详情与差异页作为 P3 的下级页面在内容区中替换 P3 显示（保留滚动位置与选中状态）。
 */
public final class WorkspaceView extends BorderPane {

    private static final String DETACHED_HEAD_HELP =
            "分离头指针：HEAD 没有指向任何分支，而是直接指向某个提交"
                    + "（例如检出了某个历史提交或标签）。\n"
                    + "在这种状态下做的新提交不属于任何分支，切换走之后可能很难再找到。";

    private static final String HISTORY_SHORTCUTS = "Enter 查看差异 · F5 刷新 · Ctrl+1 提交历史";
    private static final String DETAIL_SHORTCUTS = "Alt+↑ / Alt+↓ 上一条 / 下一条 · Esc 返回列表";

    private final Label headLabel = new Label();
    private final Tooltip headTooltip = new Tooltip();
    private final Label statusSummaryLabel = new Label();
    private final Label warningLabel = new Label();
    private final Label shortcutsLabel = new Label();
    private final ToggleButton historyNav = new ToggleButton("提交历史");
    private final StackPane contentHost = new StackPane();
    private final HistoryView historyView;
    private final CommitDetailView commitDetailView;

    private RepositorySession currentSession;
    private boolean showingDetail;

    public WorkspaceView(ObservableValue<TimeDisplay> timeDisplay,
                         DiffService diffService,
                         Executor backgroundExecutor,
                         Runnable onHome,
                         Runnable onRefresh) {
        getStyleClass().add("workspace-view");
        historyView = new HistoryView(timeDisplay, this::openCommitDetail);
        commitDetailView = new CommitDetailView(
                diffService, backgroundExecutor, timeDisplay, this::returnToHistory, this::updateDetailStatus);

        contentHost.getChildren().addAll(historyView, commitDetailView);
        setTop(createToolbar(onHome, onRefresh));
        setLeft(createNavigation());
        setCenter(contentHost);
        setBottom(createStatusBar());
        showHistoryPanel();
    }

    /** 显示一个新打开（或刷新后）的仓库。 */
    public void setSession(RepositorySession session) {
        currentSession = session;
        commitDetailView.clear();

        HeadInfo head = session.head();
        if (head.detached()) {
            headLabel.setText("HEAD：分离头指针 · " + head.shortHash());
            headTooltip.setText(DETACHED_HEAD_HELP);
            headLabel.setTooltip(headTooltip);
        } else {
            headLabel.setText("HEAD：" + head.branchName() + " · " + head.shortHash());
            headLabel.setTooltip(null);
        }
        // git 的提示（例如重命名检测被跳过）：状态栏显示摘要，悬停显示全文
        warningLabel.setText(String.join("；", session.warnings()));
        warningLabel.setTooltip(session.warnings().isEmpty() ? null
                : new Tooltip(String.join("\n", session.warnings())));
        historyView.setCommits(session.commits());
        showHistoryPanel();
    }

    /** 离开工作区时释放对提交数据的引用并取消后台任务。 */
    public void clear() {
        commitDetailView.clear();
        historyView.setCommits(List.of());
        currentSession = null;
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

    public boolean isCommitDetailVisible() {
        return showingDetail;
    }

    public void detailBack() {
        if (showingDetail) {
            commitDetailView.goBack();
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
        showingDetail = false;
        historyNav.setSelected(true);
        historyView.setVisible(true);
        historyView.setManaged(true);
        commitDetailView.setVisible(false);
        commitDetailView.setManaged(false);
        updateHistoryStatus();
    }

    private void showDetailPanel() {
        showingDetail = true;
        historyNav.setSelected(true);
        historyView.setVisible(false);
        historyView.setManaged(false);
        commitDetailView.setVisible(true);
        commitDetailView.setManaged(true);
        shortcutsLabel.setText(DETAIL_SHORTCUTS);
    }

    private void updateHistoryStatus() {
        int count = currentSession == null ? 0 : currentSession.commitCount();
        statusSummaryLabel.setText("共 " + count + " 条提交");
        shortcutsLabel.setText(HISTORY_SHORTCUTS);
    }

    private void updateDetailStatus(CommitRecord commit) {
        if (showingDetail && commit != null) {
            statusSummaryLabel.setText("提交 " + commit.shortHash()
                    + " · " + commit.filesChanged() + " 个文件 · 文本差异按需读取");
            shortcutsLabel.setText(DETAIL_SHORTCUTS);
        }
    }

    private ToolBar createToolbar(Runnable onHome, Runnable onRefresh) {
        Button homeButton = new Button("⌂ 首页");
        homeButton.setTooltip(new Tooltip("回到欢迎页"));
        homeButton.setOnAction(event -> onHome.run());

        headLabel.getStyleClass().add("head-label");
        headTooltip.setShowDelay(Duration.millis(300));
        headTooltip.setWrapText(true);
        headTooltip.setMaxWidth(360);

        Pane spacer = new Pane();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button refreshButton = new Button("⟳ 刷新");
        refreshButton.setTooltip(new Tooltip("重新读取提交历史（F5）"));
        refreshButton.setOnAction(event -> onRefresh.run());

        ToolBar toolbar = new ToolBar(homeButton, headLabel, spacer, refreshButton);
        toolbar.getStyleClass().add("workspace-toolbar");
        return toolbar;
    }

    private VBox createNavigation() {
        ToggleGroup group = new ToggleGroup();
        historyNav.setToggleGroup(group);
        historyNav.setTooltip(new Tooltip("提交历史（Ctrl+1）"));
        historyNav.setMaxWidth(Double.MAX_VALUE);
        historyNav.setOnAction(event -> showHistory());
        // 导航项始终有一个处于选中状态：再次点击当前项不会取消选中
        group.selectedToggleProperty().addListener((observable, previous, current) -> {
            if (current == null && previous != null) {
                previous.setSelected(true);
            }
        });

        VBox navigation = new VBox(4, historyNav);
        navigation.getStyleClass().add("workspace-nav");
        return navigation;
    }

    private HBox createStatusBar() {
        Pane spacer = new Pane();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        warningLabel.getStyleClass().add("status-warning");
        HBox statusBar = new HBox(12, statusSummaryLabel, warningLabel, spacer, shortcutsLabel);
        statusBar.setAlignment(Pos.CENTER_LEFT);
        statusBar.getStyleClass().add("status-bar");
        return statusBar;
    }
}
