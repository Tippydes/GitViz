package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.HeadInfo;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.service.PersistenceNoticeBoard;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.service.TimeDisplay;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Pos;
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
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import javafx.util.StringConverter;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * 工作区外壳（§2.1"工作区布局"）：顶部工具栏、左侧导航、中间内容区、底部状态栏。
 * 本 ticket 在工具栏加入仓库下拉框；其余子页和工具栏项由后续 ticket 加入。
 */
public final class WorkspaceView extends BorderPane {

    private static final String DETACHED_HEAD_HELP =
            "分离头指针：HEAD 没有指向任何分支，而是直接指向某个提交"
                    + "（例如检出了某个历史提交或标签）。\n"
                    + "在这种状态下做的新提交不属于任何分支，切换走之后可能很难再找到。";

    /** 下拉框最后一项：回到选择目录的流程（T21）。 */
    private static final RepoChoice OPEN_OTHER = new RepoChoice("打开其他…", null);

    private final Label headLabel = new Label();
    private final Tooltip headTooltip = new Tooltip();
    private final Label commitCountLabel = new Label();
    private final Label warningLabel = new Label();
    private final Label persistenceLabel = new Label();
    private final Hyperlink openDataDirectoryLink = new Hyperlink("打开数据目录");
    private final Button dismissNoticeButton = new Button("×");
    private final HBox persistenceStatusBox = new HBox(6, persistenceLabel, openDataDirectoryLink, dismissNoticeButton);
    private final Label shortcutsLabel = new Label();
    private final ToggleButton historyNav = new ToggleButton("提交历史");
    private final ComboBox<RepoChoice> repoSelector = new ComboBox<>();
    private final HistoryView historyView;

    private final Consumer<Path> onSwitchRepo;
    private final Runnable onOpenOther;

    /** 当前会话的仓库，用于切换失败后把下拉框复位。 */
    private String currentRepoId;
    /** 程序化修改选项时不触发"切换仓库"。 */
    private boolean updatingSelector;

    public WorkspaceView(ObservableValue<TimeDisplay> timeDisplay, Runnable onHome, Runnable onRefresh,
                         Consumer<Path> onSwitchRepo, Runnable onOpenOther) {
        this.onSwitchRepo = Objects.requireNonNull(onSwitchRepo, "onSwitchRepo");
        this.onOpenOther = Objects.requireNonNull(onOpenOther, "onOpenOther");
        getStyleClass().add("workspace-view");
        historyView = new HistoryView(timeDisplay);

        setTop(createToolbar(onHome, onRefresh));
        setLeft(createNavigation());
        setCenter(historyView);
        setBottom(createStatusBar());
        showHistory();
    }

    /** 显示一个新打开（或刷新后）的仓库。空仓库也进工作区，只是内容区显示空状态（§2.2.2）。 */
    public void setSession(RepositorySession session, List<RepositoryRecord> recent) {
        session.head().ifPresentOrElse(this::showHead, () -> {
            headLabel.setText("HEAD：还没有提交");
            headLabel.setTooltip(null);
        });
        commitCountLabel.setText("共 " + session.commitCount() + " 条提交");
        // git 的提示（例如重命名检测被跳过）：状态栏显示摘要，悬停显示全文
        warningLabel.setText(String.join("；", session.warnings()));
        warningLabel.setTooltip(session.warnings().isEmpty() ? null
                : new Tooltip(String.join("\n", session.warnings())));
        historyView.setCommits(session.commits());
        historyView.setEmptyRepository(!session.hasCommits());
        setRecent(recent, session.record().repoId());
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

    /** 离开工作区时释放对提交数据的引用。 */
    public void clear() {
        historyView.setCommits(List.of());
    }

    /** 切换到"提交历史"子页（Ctrl+1）。 */
    public void showHistory() {
        historyNav.setSelected(true);
        setCenter(historyView);
        shortcutsLabel.setText("F5 刷新 · Ctrl+1 提交历史");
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

    private ToolBar createToolbar(Runnable onHome, Runnable onRefresh) {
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

        ToolBar toolbar = new ToolBar(homeButton, repoSelector, headLabel, spacer, refreshButton);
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
        openDataDirectoryLink.getStyleClass().add("status-link");
        dismissNoticeButton.getStyleClass().add("status-dismiss");
        dismissNoticeButton.setTooltip(new Tooltip("关闭可忽略的提示"));
        persistenceStatusBox.setAlignment(Pos.CENTER_LEFT);
        persistenceStatusBox.setVisible(false);
        persistenceStatusBox.setManaged(false);
        HBox statusBar = new HBox(12, commitCountLabel, warningLabel, persistenceStatusBox, spacer, shortcutsLabel);
        statusBar.setAlignment(Pos.CENTER_LEFT);
        statusBar.getStyleClass().add("status-bar");
        return statusBar;
    }

    /** 下拉框的一项：仓库记录，或结尾的"打开其他…"（{@code record} 为 null）。 */
    private record RepoChoice(String label, RepositoryRecord record) {
    }
}
