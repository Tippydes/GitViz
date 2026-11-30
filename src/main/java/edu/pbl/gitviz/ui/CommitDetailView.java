package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.ChangeType;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.DiffLine;
import edu.pbl.gitviz.model.FileChange;
import edu.pbl.gitviz.model.FileDiff;
import edu.pbl.gitviz.service.CommitNavigation;
import edu.pbl.gitviz.service.DiffService;
import edu.pbl.gitviz.service.FileChangeFormat;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.service.TimeDisplay;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitException;
import javafx.animation.PauseTransition;
import javafx.beans.value.ObservableValue;
import javafx.collections.FXCollections;
import javafx.concurrent.Task;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * P5 提交详情与差异页（§2.2.4）：导航栏、提交信息头、变更文件列表及按需异步读取的统一差异区。
 */
public final class CommitDetailView extends VBox {

    private static final String PARENT_COMMIT_HELP =
            "父提交：当前提交是直接基于哪个历史版本修改而来的。\n"
                    + "一般提交只有 1 个父提交；仓库最初的根提交没有父提交；合并提交有 2 个或更多父提交。";

    private static final String MERGE_COMMIT_HELP =
            "合并提交：把两条或多条分支的历史合在一起时生成的提交，因此会同时记录多个父提交。\n"
                    + "本页下方差异默认展示相对第一父提交的改动。";

    private static final String SHALLOW_PARENT_HELP =
            "该父提交不在当前加载的历史中（可能是浅克隆仓库，本地未包含更早的提交）。";

    private final DiffService diffService;
    private final Executor backgroundExecutor;
    private final ObservableValue<TimeDisplay> timeDisplay;
    private final Runnable onBack;
    private final Consumer<CommitRecord> onCommitShown;

    // 导航栏控件
    private final Button backButton = new Button("‹ 返回列表");
    private final Hyperlink historyBreadcrumb = new Hyperlink("提交历史");
    private final Label breadcrumbHash = new Label();
    private final Label positionLabel = new Label();
    private final Button returnToSnapshotButton = new Button("回到原快照提交");
    private final Button previousButton = new Button("▲ 上一条");
    private final Button nextButton = new Button("▼ 下一条");

    // 提交信息头控件
    private final Label subjectLabel = new Label();
    private final FlowPane metaPane = new FlowPane(6, 4);
    private final VBox bodyContainer = new VBox(6);
    private final Label timeLabel = new Label();
    private final PauseTransition copyFeedbackTimer = new PauseTransition(Duration.seconds(1.5));

    // 变更文件列表控件
    private final Label fileCountLabel = new Label();
    private final TextField fileFilterField = new TextField();
    private final ListView<FileChange> fileListView = new ListView<>();

    // 差异区控件
    private final Label diffPathLabel = new Label();
    private final HBox mergeDiffBanner = new HBox(6);
    private final Label mergeDiffBannerLabel = new Label();
    private final StackPane diffContentStack = new StackPane();
    private final ListView<DiffLine> diffListView = new ListView<>();
    private final VBox diffStatusBox = new VBox(10);

    private RepositorySession session;
    private CommitNavigation navigation;
    private CommitRecord currentCommit;
    private LoadAttempt<String> inFlightBody;
    private LoadAttempt<FileDiff> inFlightDiff;
    private boolean updatingFileList;

    public CommitDetailView(DiffService diffService,
                            Executor backgroundExecutor,
                            ObservableValue<TimeDisplay> timeDisplay,
                            Runnable onBack,
                            Consumer<CommitRecord> onCommitShown) {
        this.diffService = Objects.requireNonNull(diffService, "diffService");
        this.backgroundExecutor = Objects.requireNonNull(backgroundExecutor, "backgroundExecutor");
        this.timeDisplay = Objects.requireNonNull(timeDisplay, "timeDisplay");
        this.onBack = Objects.requireNonNull(onBack, "onBack");
        this.onCommitShown = Objects.requireNonNull(onCommitShown, "onCommitShown");

        getStyleClass().add("commit-detail-view");

        HBox navBar = createNavBar();
        VBox headerCard = createHeaderCard();
        SplitPane contentSplit = createContentSplit();
        VBox.setVgrow(contentSplit, Priority.ALWAYS);

        getChildren().addAll(navBar, headerCard, contentSplit);

        timeDisplay.addListener((obs, prev, curr) -> refreshTimeLabel());
    }

    /** 打开指定提交的详情页，同时捕获当时列表的哈希快照。 */
    public void open(RepositorySession session, String commitHash, List<String> snapshotHashes) {
        this.session = Objects.requireNonNull(session, "session");
        this.navigation = CommitNavigation.open(commitHash, snapshotHashes);
        renderCurrentCommit();
    }

    /** 离开 P5 或切换仓库时取消后台读取并释放引用。 */
    public void clear() {
        cancelBodyLoad();
        cancelDiffLoad();
        copyFeedbackTimer.stop();
        session = null;
        navigation = null;
        currentCommit = null;
        subjectLabel.setText("");
        metaPane.getChildren().clear();
        hideBody();
        updatingFileList = true;
        fileFilterField.clear();
        fileListView.getItems().clear();
        updatingFileList = false;
        diffPathLabel.setText("");
        diffPathLabel.setTooltip(null);
        hideMergeBanner();
        diffListView.getItems().clear();
        diffStatusBox.getChildren().clear();
    }

    /** 当前正在查看的提交哈希；未打开时为 null（供 T09 返回列表定位）。 */
    public String currentHash() {
        return currentCommit == null ? null : currentCommit.hash();
    }

    public void goBack() {
        onBack.run();
    }

    public void goPrevious() {
        if (navigation != null && navigation.canPrevious()) {
            navigation = navigation.previous();
            renderCurrentCommit();
        }
    }

    public void goNext() {
        if (navigation != null && navigation.canNext()) {
            navigation = navigation.next();
            renderCurrentCommit();
        }
    }

    private void jumpToCommit(String targetHash) {
        if (navigation == null || session == null || session.findCommit(targetHash).isEmpty()) {
            return;
        }
        navigation = navigation.jumpToCommit(targetHash);
        renderCurrentCommit();
    }

    private void returnToSnapshot() {
        if (navigation != null && navigation.canReturnToSnapshot()) {
            navigation = navigation.returnToSnapshot();
            renderCurrentCommit();
        }
    }

    private HBox createNavBar() {
        backButton.setTooltip(tooltip("返回提交列表（Esc）"));
        backButton.setOnAction(e -> goBack());

        historyBreadcrumb.getStyleClass().add("breadcrumb-link");
        historyBreadcrumb.setTooltip(tooltip("返回提交列表（Esc）"));
        historyBreadcrumb.setOnAction(e -> goBack());

        Label separator = new Label("›");
        separator.getStyleClass().add("muted");

        breadcrumbHash.getStyleClass().addAll("mono", "muted");
        positionLabel.getStyleClass().add("muted");

        returnToSnapshotButton.setTooltip(tooltip("回到进入父提交链接前正在查看的那条提交"));
        returnToSnapshotButton.setOnAction(e -> returnToSnapshot());
        returnToSnapshotButton.setVisible(false);
        returnToSnapshotButton.setManaged(false);

        previousButton.setTooltip(tooltip("上一条提交（Alt+↑）"));
        previousButton.setOnAction(e -> goPrevious());

        nextButton.setTooltip(tooltip("下一条提交（Alt+↓）"));
        nextButton.setOnAction(e -> goNext());

        Pane spacer = new Pane();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox nav = new HBox(8, backButton, historyBreadcrumb, separator, breadcrumbHash,
                positionLabel, returnToSnapshotButton, spacer, previousButton, nextButton);
        nav.setAlignment(Pos.CENTER_LEFT);
        nav.getStyleClass().add("commit-detail-nav");
        return nav;
    }

    private VBox createHeaderCard() {
        subjectLabel.getStyleClass().add("commit-detail-subject");
        subjectLabel.setWrapText(true);

        metaPane.getStyleClass().add("commit-detail-meta");
        metaPane.setAlignment(Pos.CENTER_LEFT);

        bodyContainer.getStyleClass().add("commit-detail-body-box");
        hideBody();

        VBox card = new VBox(8, subjectLabel, metaPane, bodyContainer);
        card.getStyleClass().add("commit-detail-header");
        return card;
    }

    private SplitPane createContentSplit() {
        VBox filesPane = createFilesPane();
        VBox diffPane = createDiffPane();

        SplitPane splitPane = new SplitPane(filesPane, diffPane);
        splitPane.setDividerPositions(0.32);
        SplitPane.setResizableWithParent(filesPane, false);
        splitPane.getStyleClass().add("commit-detail-split");
        return splitPane;
    }

    private VBox createFilesPane() {
        fileCountLabel.getStyleClass().add("section-subtitle");
        fileFilterField.setPromptText("过滤文件...");
        fileFilterField.setTooltip(tooltip("按文件名或路径关键词筛选（不区分大小写）"));
        fileFilterField.textProperty().addListener((obs, prev, curr) -> applyFileFilter());
        HBox.setHgrow(fileFilterField, Priority.ALWAYS);

        HBox topBar = new HBox(8, fileCountLabel, fileFilterField);
        topBar.setAlignment(Pos.CENTER_LEFT);
        topBar.getStyleClass().add("panel-header-bar");

        fileListView.getSelectionModel().setSelectionMode(SelectionMode.SINGLE);
        fileListView.setCellFactory(list -> new ChangedFileCell());
        fileListView.getStyleClass().add("changed-files-list");
        fileListView.getSelectionModel().selectedItemProperty().addListener((obs, prev, curr) -> {
            if (updatingFileList) {
                return;
            }
            if (curr != null) {
                loadDiffFor(curr);
            } else {
                cancelDiffLoad();
            }
        });
        VBox.setVgrow(fileListView, Priority.ALWAYS);

        Label legend = new Label("A 新增  M 修改  D 删除  R 重命名  C 复制  T 类型变化 · 悬停显示完整路径");
        legend.getStyleClass().add("file-legend");
        legend.setWrapText(true);

        VBox pane = new VBox(8, topBar, fileListView, legend);
        pane.getStyleClass().add("detail-card-pane");
        pane.setMinWidth(260);
        pane.setPrefWidth(340);
        return pane;
    }

    private VBox createDiffPane() {
        diffPathLabel.getStyleClass().addAll("mono", "diff-path-label");
        diffPathLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(diffPathLabel, Priority.ALWAYS);

        HBox pathBar = new HBox(8, diffPathLabel);
        pathBar.setAlignment(Pos.CENTER_LEFT);
        pathBar.getStyleClass().add("panel-header-bar");

        mergeDiffBannerLabel.setWrapText(true);
        mergeDiffBanner.getChildren().add(mergeDiffBannerLabel);
        mergeDiffBanner.getStyleClass().add("merge-diff-notice");
        mergeDiffBanner.setAlignment(Pos.CENTER_LEFT);
        hideMergeBanner();

        diffListView.setCellFactory(list -> new DiffLineCell());
        diffListView.getStyleClass().add("diff-lines-list");

        diffStatusBox.setAlignment(Pos.CENTER);
        diffStatusBox.getStyleClass().add("diff-status-box");

        diffContentStack.getChildren().addAll(diffListView, diffStatusBox);
        VBox.setVgrow(diffContentStack, Priority.ALWAYS);

        VBox pane = new VBox(8, pathBar, mergeDiffBanner, diffContentStack);
        pane.getStyleClass().add("detail-card-pane");
        return pane;
    }

    private void renderCurrentCommit() {
        cancelBodyLoad();
        cancelDiffLoad();
        if (session == null || navigation == null) {
            return;
        }
        Optional<CommitRecord> found = session.findCommit(navigation.currentHash());
        if (found.isEmpty()) {
            return;
        }
        currentCommit = found.get();
        updateNavControls();
        renderHeaderMetadata(currentCommit);
        loadCommitBodyAsync(currentCommit);
        renderChangedFiles(currentCommit);
        onCommitShown.accept(currentCommit);
    }

    private void updateNavControls() {
        breadcrumbHash.setText(currentCommit.shortHash());
        positionLabel.setText("（" + navigation.positionText() + "）");
        previousButton.setDisable(!navigation.canPrevious());
        nextButton.setDisable(!navigation.canNext());

        boolean showReturn = navigation.canReturnToSnapshot();
        returnToSnapshotButton.setVisible(showReturn);
        returnToSnapshotButton.setManaged(showReturn);
    }

    private void renderHeaderMetadata(CommitRecord commit) {
        copyFeedbackTimer.stop();
        subjectLabel.getStyleClass().remove("muted");
        if (commit.subject().isEmpty()) {
            subjectLabel.setText("（无提交说明）");
            subjectLabel.getStyleClass().add("muted");
        } else {
            subjectLabel.setText(commit.subject());
        }

        List<Node> items = new ArrayList<>();
        String authorText = commit.authorEmail().isEmpty()
                ? commit.authorName()
                : commit.authorName() + " <" + commit.authorEmail() + ">";
        items.add(new Label(authorText));
        items.add(dot());

        refreshTimeLabel();
        items.add(timeLabel);
        items.add(dot());

        Label parentTitle = new Label("父提交");
        parentTitle.setTooltip(tooltip(PARENT_COMMIT_HELP));
        items.add(parentTitle);

        if (commit.isMerge()) {
            Label mergeBadge = new Label("合并提交");
            mergeBadge.getStyleClass().add("merge-badge");
            mergeBadge.setTooltip(tooltip(MERGE_COMMIT_HELP));
            items.add(mergeBadge);
        }

        if (commit.isRoot()) {
            Label rootLabel = new Label("无（根提交）");
            rootLabel.getStyleClass().add("muted");
            items.add(rootLabel);
        } else {
            List<String> parents = commit.parentHashes();
            for (int i = 0; i < parents.size(); i++) {
                if (i > 0) {
                    Label comma = new Label(",");
                    comma.getStyleClass().add("muted");
                    items.add(comma);
                }
                String parentHash = parents.get(i);
                String shortParent = parentHash.substring(0, 7);
                if (session.findCommit(parentHash).isPresent()) {
                    Hyperlink link = new Hyperlink(shortParent);
                    link.getStyleClass().addAll("mono", "parent-link");
                    link.setTooltip(tooltip("点击查看父提交 " + shortParent));
                    link.setOnAction(e -> jumpToCommit(parentHash));
                    items.add(link);
                } else {
                    Label missing = new Label(shortParent);
                    missing.getStyleClass().addAll("mono", "muted");
                    missing.setTooltip(tooltip(SHALLOW_PARENT_HELP));
                    items.add(missing);
                }
            }
        }

        items.add(dot());
        items.add(new Label("哈希"));
        Label hashLabel = new Label(commit.hash());
        hashLabel.getStyleClass().addAll("mono", "muted");
        hashLabel.setTooltip(tooltip("完整提交哈希"));
        items.add(hashLabel);

        Button copyHashButton = new Button("复制");
        copyHashButton.getStyleClass().add("copy-hash-button");
        copyHashButton.setTooltip(tooltip("复制完整哈希到剪贴板"));
        copyHashButton.setOnAction(e -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(commit.hash());
            Clipboard.getSystemClipboard().setContent(content);
            copyHashButton.setText("已复制");
            copyFeedbackTimer.setOnFinished(ev -> copyHashButton.setText("复制"));
            copyFeedbackTimer.playFromStart();
        });
        items.add(copyHashButton);

        items.add(dot());
        items.add(new Label(commit.filesChanged() + " 个文件"));
        Label addLabel = new Label("+" + commit.additions());
        addLabel.getStyleClass().add("additions");
        Label delLabel = new Label("−" + commit.deletions());
        delLabel.getStyleClass().add("deletions");
        items.add(addLabel);
        items.add(delLabel);

        metaPane.getChildren().setAll(items);
    }

    private void renderChangedFiles(CommitRecord commit) {
        fileCountLabel.setText("变更文件 (" + commit.filesChanged() + ")");
        if (commit.isMerge()) {
            String firstParentShort = commit.parentHashes().get(0).substring(0, 7);
            mergeDiffBannerLabel.setText("合并提交：以下显示相对第一父提交（" + firstParentShort + "）的差异");
            mergeDiffBanner.setVisible(true);
            mergeDiffBanner.setManaged(true);
        } else {
            hideMergeBanner();
        }

        updatingFileList = true;
        fileFilterField.clear();
        List<FileChange> changes = commit.fileChanges();
        fileListView.setItems(FXCollections.observableArrayList(changes));
        updatingFileList = false;

        if (changes.isEmpty()) {
            fileListView.setPlaceholder(new Label("该提交没有变更文件"));
            diffPathLabel.setText("（无变更文件）");
            diffPathLabel.setTooltip(null);
            showDiffMessage("该提交没有修改任何文件");
        } else {
            fileListView.setPlaceholder(new Label("没有匹配的文件"));
            fileListView.getSelectionModel().select(0);
            fileListView.scrollTo(0);
        }
    }

    private void applyFileFilter() {
        if (updatingFileList || currentCommit == null) {
            return;
        }
        List<FileChange> allChanges = currentCommit.fileChanges();
        if (allChanges.isEmpty()) {
            return;
        }
        FileChange previous = fileListView.getSelectionModel().getSelectedItem();
        List<FileChange> filtered = FileChangeFormat.filter(allChanges, fileFilterField.getText());

        updatingFileList = true;
        fileListView.getItems().setAll(filtered);
        if (filtered.isEmpty()) {
            fileListView.setPlaceholder(new Label("没有匹配的文件"));
            fileListView.getSelectionModel().clearSelection();
            updatingFileList = false;
            cancelDiffLoad();
            diffPathLabel.setText("");
            diffPathLabel.setTooltip(null);
            showDiffMessage("没有匹配的文件，请调整过滤条件");
            return;
        }
        if (previous != null && filtered.contains(previous)) {
            fileListView.getSelectionModel().select(previous);
            updatingFileList = false;
        } else {
            // 按确认规则：筛选掉原选中文件时不自动选中过滤后的第一项
            fileListView.getSelectionModel().clearSelection();
            updatingFileList = false;
            cancelDiffLoad();
            diffPathLabel.setText("");
            diffPathLabel.setTooltip(null);
            showDiffMessage("请在左侧选择要查看差异的文件");
        }
    }

    private void loadDiffFor(FileChange change) {
        cancelDiffLoad();
        if (session == null || currentCommit == null) {
            return;
        }
        String fullPath = FileChangeFormat.fullTooltip(change);
        diffPathLabel.setText(fullPath);
        diffPathLabel.setTooltip(tooltip(fullPath));

        if (change.binary()) {
            showDiffMessage("二进制文件，不显示文本差异");
            return;
        }

        ProgressIndicator spinner = new ProgressIndicator();
        spinner.setMaxSize(36, 36);
        Label loadingLabel = new Label("正在读取文件差异…");
        loadingLabel.getStyleClass().add("muted");
        showDiffStatusNodes(spinner, loadingLabel);

        String targetHash = currentCommit.hash();
        CancellationToken token = new CancellationToken();
        Task<FileDiff> task = new Task<>() {
            @Override
            protected FileDiff call() throws Exception {
                return diffService.readFileDiff(session.repoRoot(), targetHash, change, token);
            }
        };
        task.setOnSucceeded(e -> {
            if (!isCurrentDiffTask(task)) {
                return;
            }
            inFlightDiff = null;
            renderFileDiff(task.getValue());
        });
        task.setOnFailed(e -> {
            if (!isCurrentDiffTask(task)) {
                return;
            }
            inFlightDiff = null;
            Throwable error = task.getException();
            if (error instanceof GitException gitError && gitError.kind() == GitException.Kind.CANCELLED) {
                return;
            }
            showDiffStatusNodes(createInlineErrorNodes("未能读取文件差异：", error));
        });
        inFlightDiff = new LoadAttempt<>(token, task);
        backgroundExecutor.execute(task);
    }

    private void renderFileDiff(FileDiff diff) {
        if (diff.binary()) {
            showDiffMessage("二进制文件，不显示文本差异");
            return;
        }
        if (diff.lines().isEmpty()) {
            String notice = diff.emptyNotice() == null ? "没有文本内容差异" : diff.emptyNotice();
            showDiffMessage(notice);
            return;
        }
        diffListView.getItems().setAll(diff.lines());
        diffListView.scrollTo(0);
        diffListView.setVisible(true);
        diffListView.setManaged(true);
        diffStatusBox.setVisible(false);
        diffStatusBox.setManaged(false);
    }

    private void showDiffMessage(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("muted");
        label.setWrapText(true);
        showDiffStatusNodes(label);
    }

    private void showDiffStatusNodes(Node... nodes) {
        diffListView.getItems().clear();
        diffListView.setVisible(false);
        diffListView.setManaged(false);
        diffStatusBox.getChildren().setAll(nodes);
        diffStatusBox.setVisible(true);
        diffStatusBox.setManaged(true);
    }

    private void refreshTimeLabel() {
        if (currentCommit != null) {
            timeLabel.setText(timeDisplay.getValue().formatWithOffset(currentCommit));
        }
    }

    private void loadCommitBodyAsync(CommitRecord commit) {
        Label loading = new Label("正在读取提交说明…");
        loading.getStyleClass().add("muted");
        showBodyNode(loading);

        CancellationToken token = new CancellationToken();
        Task<String> task = new Task<>() {
            @Override
            protected String call() throws Exception {
                return diffService.readCommitBody(session.repoRoot(), commit.hash(), token);
            }
        };
        task.setOnSucceeded(e -> {
            if (!isCurrentBodyTask(task)) {
                return;
            }
            inFlightBody = null;
            String body = task.getValue();
            if (body == null || body.isBlank()) {
                hideBody();
            } else {
                Label bodyLabel = new Label(body);
                bodyLabel.getStyleClass().add("commit-detail-body");
                bodyLabel.setWrapText(true);
                showBodyNode(bodyLabel);
            }
        });
        task.setOnFailed(e -> {
            if (!isCurrentBodyTask(task)) {
                return;
            }
            inFlightBody = null;
            Throwable error = task.getException();
            if (error instanceof GitException gitError && gitError.kind() == GitException.Kind.CANCELLED) {
                return;
            }
            bodyContainer.getChildren().setAll(createInlineErrorNodes("未能读取完整提交说明：", error));
            bodyContainer.setVisible(true);
            bodyContainer.setManaged(true);
        });
        inFlightBody = new LoadAttempt<>(token, task);
        backgroundExecutor.execute(task);
    }

    private Node[] createInlineErrorNodes(String prefix, Throwable error) {
        String message = error instanceof GitException gitError
                ? gitError.userMessage()
                : "发生了意外错误。";
        Label errorLabel = new Label(prefix + message);
        errorLabel.getStyleClass().add("inline-error");
        errorLabel.setWrapText(true);

        if (error instanceof GitException gitError) {
            TextArea details = new TextArea(gitError.technicalDetails());
            details.setEditable(false);
            details.setWrapText(true);
            details.setPrefRowCount(5);
            details.getStyleClass().add("technical-details");
            TitledPane pane = new TitledPane("技术详情（可复制）", details);
            pane.setExpanded(false);
            return new Node[]{errorLabel, pane};
        }
        return new Node[]{errorLabel};
    }

    private void showBodyNode(Node node) {
        bodyContainer.getChildren().setAll(node);
        bodyContainer.setVisible(true);
        bodyContainer.setManaged(true);
    }

    private void hideBody() {
        bodyContainer.getChildren().clear();
        bodyContainer.setVisible(false);
        bodyContainer.setManaged(false);
    }

    private void hideMergeBanner() {
        mergeDiffBannerLabel.setText("");
        mergeDiffBanner.setVisible(false);
        mergeDiffBanner.setManaged(false);
    }

    private void cancelBodyLoad() {
        cancelAttempt(inFlightBody);
        inFlightBody = null;
    }

    private void cancelDiffLoad() {
        cancelAttempt(inFlightDiff);
        inFlightDiff = null;
    }

    private static void cancelAttempt(LoadAttempt<?> attempt) {
        if (attempt != null) {
            attempt.token.cancel();
            attempt.task.cancel();
        }
    }

    private boolean isCurrentBodyTask(Task<?> task) {
        return inFlightBody != null && inFlightBody.task == task;
    }

    private boolean isCurrentDiffTask(Task<?> task) {
        return inFlightDiff != null && inFlightDiff.task == task;
    }

    private static Label dot() {
        Label label = new Label("·");
        label.getStyleClass().add("muted");
        return label;
    }

    private static Tooltip tooltip(String text) {
        Tooltip tip = new Tooltip(text);
        tip.setShowDelay(Duration.millis(300));
        tip.setWrapText(true);
        tip.setMaxWidth(360);
        return tip;
    }

    private record LoadAttempt<T>(CancellationToken token, Task<T> task) {
    }

    /** 左侧变更文件列表单元格：类型字母徽标 + 简短路径（悬停完整路径） + 增删行或"二进制"。 */
    private static final class ChangedFileCell extends ListCell<FileChange> {

        private final Label badge = new Label();
        private final Label pathLabel = new Label();
        private final Label binaryBadge = new Label("二进制");
        private final Label additions = new Label();
        private final Label deletions = new Label();
        private final HBox statsBox = new HBox(6, additions, deletions);
        private final HBox row = new HBox(8, badge, pathLabel, statsBox);

        ChangedFileCell() {
            badge.getStyleClass().addAll("mono", "change-badge");
            badge.setMinWidth(22);
            badge.setPrefWidth(22);
            badge.setMaxWidth(22);
            badge.setAlignment(Pos.CENTER);

            pathLabel.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(pathLabel, Priority.ALWAYS);

            binaryBadge.getStyleClass().add("binary-badge");
            additions.getStyleClass().add("additions");
            deletions.getStyleClass().add("deletions");
            statsBox.setAlignment(Pos.CENTER_RIGHT);

            row.setAlignment(Pos.CENTER_LEFT);
        }

        @Override
        protected void updateItem(FileChange change, boolean empty) {
            super.updateItem(change, empty);
            if (empty || change == null) {
                setGraphic(null);
                setTooltip(null);
                return;
            }
            for (ChangeType type : ChangeType.values()) {
                badge.getStyleClass().remove("change-type-" + type.name().toLowerCase(Locale.ROOT));
            }
            badge.setText(change.changeType().name());
            badge.getStyleClass().add("change-type-" + change.changeType().name().toLowerCase(Locale.ROOT));
            badge.setTooltip(tooltip(change.changeType().label()));

            pathLabel.setText(FileChangeFormat.shortDisplay(change));
            setTooltip(tooltip(FileChangeFormat.fullTooltip(change)));

            if (change.binary()) {
                statsBox.getChildren().setAll(binaryBadge);
            } else {
                additions.setText("+" + change.additions());
                deletions.setText("−" + change.deletions());
                statsBox.getChildren().setAll(additions, deletions);
            }
            setGraphic(row);
        }
    }

    /** 右侧统一差异行单元格：左侧两列旧/新行号 + 标记符 + 等宽代码文本。 */
    private static final class DiffLineCell extends ListCell<DiffLine> {

        private static final List<String> ROW_STYLE_CLASSES = List.of(
                "diff-line-hunk", "diff-line-add", "diff-line-del", "diff-line-context", "diff-line-note");

        private final Label oldLineLabel = new Label();
        private final Label newLineLabel = new Label();
        private final Label markerLabel = new Label();
        private final Label textLabel = new Label();
        private final HBox row = new HBox(0, oldLineLabel, newLineLabel, markerLabel, textLabel);

        DiffLineCell() {
            configureGutter(oldLineLabel, 48);
            configureGutter(newLineLabel, 48);
            configureGutter(markerLabel, 20);
            markerLabel.setAlignment(Pos.CENTER);

            textLabel.getStyleClass().addAll("mono", "diff-code-text");
            textLabel.setMinWidth(Region.USE_PREF_SIZE);

            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add("diff-line-row");
        }

        private static void configureGutter(Label label, double width) {
            label.setMinWidth(width);
            label.setPrefWidth(width);
            label.setMaxWidth(width);
            label.setAlignment(Pos.CENTER_RIGHT);
            label.getStyleClass().addAll("mono", "diff-gutter");
        }

        @Override
        protected void updateItem(DiffLine line, boolean empty) {
            super.updateItem(line, empty);
            getStyleClass().removeAll(ROW_STYLE_CLASSES);
            if (empty || line == null) {
                setGraphic(null);
                setTooltip(null);
                return;
            }
            oldLineLabel.setText(line.oldLine() == null ? "" : Integer.toString(line.oldLine()));
            newLineLabel.setText(line.newLine() == null ? "" : Integer.toString(line.newLine()));

            switch (line.kind()) {
                case HUNK_HEADER -> {
                    getStyleClass().add("diff-line-hunk");
                    markerLabel.setText("");
                    textLabel.setText(line.text());
                    setTooltip(null);
                }
                case ADDITION -> {
                    getStyleClass().add("diff-line-add");
                    markerLabel.setText("+");
                    textLabel.setText(line.text());
                    setTooltip(null);
                }
                case DELETION -> {
                    getStyleClass().add("diff-line-del");
                    markerLabel.setText("-");
                    textLabel.setText(line.text());
                    setTooltip(null);
                }
                case CONTEXT -> {
                    getStyleClass().add("diff-line-context");
                    markerLabel.setText(" ");
                    textLabel.setText(line.text());
                    setTooltip(null);
                }
                case NOTE -> {
                    getStyleClass().add("diff-line-note");
                    markerLabel.setText("");
                    textLabel.setText("文件末尾没有换行符（" + line.text() + "）");
                    setTooltip(tooltip(line.text()));
                }
            }
            setGraphic(row);
        }
    }
}
