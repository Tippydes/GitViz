package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.HeadInfo;
import edu.pbl.gitviz.service.Authors;
import edu.pbl.gitviz.service.FilterState;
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
import javafx.scene.layout.VBox;
import javafx.util.Duration;


/**
 * 工作区外壳（§2.1"工作区布局"）：顶部工具栏、左侧导航、中间内容区、底部状态栏。
 * 本 ticket 只有"提交历史"一个子页；其余子页和工具栏项由后续 ticket 加入。
 */
public final class WorkspaceView extends BorderPane {

    private static final String DETACHED_HEAD_HELP =
            "分离头指针：HEAD 没有指向任何分支，而是直接指向某个提交"
                    + "（例如检出了某个历史提交或标签）。\n"
                    + "在这种状态下做的新提交不属于任何分支，切换走之后可能很难再找到。";

    private final Label headLabel = new Label();
    private final Tooltip headTooltip = new Tooltip();
    private final Label commitCountLabel = new Label();
    private final Label warningLabel = new Label();
    private final Label shortcutsLabel = new Label();
    private final ToggleButton historyNav = new ToggleButton("提交历史");
    private final HistoryView historyView;
    /** P3 与之后的 P4 共用同一份筛选条件（§2.3.3）。 */
    private final FilterState filterState = new FilterState();

    private int totalCommits;
    private int authorCount;

    public WorkspaceView(ObservableValue<TimeDisplay> timeDisplay, Runnable onHome, Runnable onRefresh) {
        getStyleClass().add("workspace-view");
        historyView = new HistoryView(timeDisplay, filterState);
        historyView.visibleCountProperty().addListener((observable, previous, current) -> updateStatusBar());

        setTop(createToolbar(onHome, onRefresh));
        setLeft(createNavigation());
        setCenter(historyView);
        setBottom(createStatusBar());
        showHistory();
    }

    /**
     * 显示一个打开（或刷新后）的仓库。空仓库也进工作区，只是内容区显示空状态（§2.2.2）。
     *
     * @param resetFilters true 表示这是一次新的打开：筛选条件回到"全部"（§3.1 表 6，条件不写盘）；
     *                     false 表示 F5 刷新，条件保留（T22）
     */
    public void setSession(RepositorySession session, boolean resetFilters) {
        session.head().ifPresentOrElse(this::showHead, () -> {
            headLabel.setText("HEAD：还没有提交");
            headLabel.setTooltip(null);
        });
        if (resetFilters) {
            filterState.reset();
        }
        totalCommits = session.commitCount();
        authorCount = Authors.summarize(session.commits()).size();
        // git 的提示（例如重命名检测被跳过）：状态栏显示摘要，悬停显示全文
        warningLabel.setText(String.join("；", session.warnings()));
        warningLabel.setTooltip(session.warnings().isEmpty() ? null
                : new Tooltip(String.join("\n", session.warnings())));
        historyView.setSession(session);
        updateStatusBar();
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

    /** 离开工作区时释放对提交数据的引用。 */
    public void clear() {
        totalCommits = 0;
        authorCount = 0;
        historyView.clear();
        updateStatusBar();
    }

    /** Ctrl+F：把光标移到筛选栏的关键词框。 */
    public void focusKeyword() {
        historyView.focusKeyword();
    }

    /** 状态栏：提交总数、当前显示数、作者数（§2.2.2 ⑦）。 */
    private void updateStatusBar() {
        commitCountLabel.setText("提交 " + totalCommits + " · 显示 " + historyView.visibleCountProperty().get()
                + " · 作者 " + authorCount);
    }

    /** 切换到"提交历史"子页（Ctrl+1）。 */
    public void showHistory() {
        historyNav.setSelected(true);
        setCenter(historyView);
        shortcutsLabel.setText("F5 刷新 · Ctrl+1 提交历史 · Ctrl+F 筛选");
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
        HBox statusBar = new HBox(12, commitCountLabel, warningLabel, spacer, shortcutsLabel);
        statusBar.setAlignment(Pos.CENTER_LEFT);
        statusBar.getStyleClass().add("status-bar");
        return statusBar;
    }
}
