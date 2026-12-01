package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.DiffLine;
import edu.pbl.gitviz.model.DiffOptions;
import edu.pbl.gitviz.model.FileChange;
import edu.pbl.gitviz.model.FileDiff;
import edu.pbl.gitviz.service.CommitNavigation;
import edu.pbl.gitviz.service.DiffFold;
import edu.pbl.gitviz.service.DiffService;
import edu.pbl.gitviz.service.FileChangeFormat;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.service.TimeDisplay;
import edu.pbl.gitviz.service.git.GitException;
import javafx.animation.PauseTransition;
import javafx.beans.value.ObservableValue;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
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

    private static final String DIFF_READ_FALLBACK_MESSAGE =
            "读取文件差异时发生了意外错误。请点击其他文件或按 F5 刷新仓库；若仍无法解决，可展开下方技术详情协助排查。";

    private static final String BODY_READ_FALLBACK_MESSAGE =
            "读取提交说明时发生了意外错误。请切换其他提交或按 F5 刷新仓库；若仍无法解决，可展开下方技术详情协助排查。";

    private final DiffService diffService;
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
    private final CheckBox ignoreWhitespaceCheck = new CheckBox("忽略空白");
    private final Label contextLinesLabel = new Label("上下文");
    private final ComboBox<Integer> contextLinesBox = new ComboBox<>();
    private final HBox mergeDiffBanner = new HBox(6);
    private final Label mergeDiffBannerLabel = new Label();
    private final HBox encodingBanner = new HBox(6);
    private final Label encodingBannerLabel = new Label();
    private final StackPane diffContentStack = new StackPane();
    private final ListView<DiffLine> diffListView = new ListView<>();
    private final VBox diffStatusBox = new VBox(10);

    private final LoadSlot<String> bodyLoadSlot;
    private final LoadSlot<FileDiff> diffLoadSlot;

    /** 本次浏览的差异选项。离开 P5 时复位成默认值，不改写设置（§2.2.4 ⑤）。 */
    private DiffOptions diffOptions = DiffOptions.DEFAULTS;
    /** 大差异折叠阈值；#19 之后来自设置（§3.4.2）。 */
    private int largeDiffThreshold = DiffFold.DEFAULT_THRESHOLD_LINES;
    /** 正在把控件同步回默认值时，忽略控件监听器，避免误触发重新读取。 */
    private boolean syncingDiffOptions;
    private FileDiff currentDiff;

    private RepositorySession session;
    private CommitNavigation navigation;
    private CommitRecord currentCommit;
    private boolean updatingFileList;

    public CommitDetailView(DiffService diffService,
                            Executor backgroundExecutor,
                            ObservableValue<TimeDisplay> timeDisplay,
                            Runnable onBack,
                            Consumer<CommitRecord> onCommitShown) {
        this.diffService = Objects.requireNonNull(diffService, "diffService");
        Objects.requireNonNull(backgroundExecutor, "backgroundExecutor");
        this.timeDisplay = Objects.requireNonNull(timeDisplay, "timeDisplay");
        this.onBack = Objects.requireNonNull(onBack, "onBack");
        this.onCommitShown = Objects.requireNonNull(onCommitShown, "onCommitShown");
        this.bodyLoadSlot = new LoadSlot<>(backgroundExecutor);
        this.diffLoadSlot = new LoadSlot<>(backgroundExecutor);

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
        bodyLoadSlot.cancel();
        diffLoadSlot.cancel();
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
        hideEncodingBanner();
        resetDiffOptions();
        currentDiff = null;
        diffListView.getItems().clear();
        diffStatusBox.getChildren().clear();
    }

    /** 当前正在查看的提交哈希；未打开时为 null（供 T09 返回列表定位）。 */
    public String currentHash() {
        return currentCommit == null ? null : currentCommit.hash();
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
        backButton.setOnAction(e -> onBack.run());

        historyBreadcrumb.getStyleClass().add("breadcrumb-link");
        historyBreadcrumb.setTooltip(tooltip("返回提交列表（Esc）"));
        historyBreadcrumb.setOnAction(e -> onBack.run());

        Label separator = new Label("›");
        separator.getStyleClass().add("muted");

        breadcrumbHash.getStyleClass().addAll("mono", "muted");
        positionLabel.getStyleClass().add("muted");

        returnToSnapshotButton.setTooltip(tooltip("回到进入父提交链接前正在查看的那条提交"));
        returnToSnapshotButton.setOnAction(e -> returnToSnapshot());
        setShown(returnToSnapshotButton, false);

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
        fileListView.setCellFactory(list -> new ChangedFileCell(CommitDetailView::tooltip));
        fileListView.getStyleClass().add("changed-files-list");
        fileListView.getSelectionModel().selectedItemProperty().addListener((obs, prev, curr) -> {
            if (updatingFileList) {
                return;
            }
            if (curr != null) {
                loadDiffFor(curr);
            } else {
                diffLoadSlot.cancel();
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
        // 选项栏占位时让路径先收缩、末端显示省略号，而不是把选项挤出可视区域
        diffPathLabel.setMinWidth(0);
        HBox.setHgrow(diffPathLabel, Priority.ALWAYS);

        HBox pathBar = new HBox(8, diffPathLabel, createDiffOptionsBar());
        pathBar.setAlignment(Pos.CENTER_LEFT);
        pathBar.getStyleClass().add("panel-header-bar");

        mergeDiffBannerLabel.setWrapText(true);
        mergeDiffBanner.getChildren().add(mergeDiffBannerLabel);
        mergeDiffBanner.getStyleClass().add("merge-diff-notice");
        mergeDiffBanner.setAlignment(Pos.CENTER_LEFT);
        hideMergeBanner();

        encodingBannerLabel.setWrapText(true);
        encodingBanner.getChildren().add(encodingBannerLabel);
        encodingBanner.getStyleClass().add("diff-encoding-notice");
        encodingBanner.setAlignment(Pos.CENTER_LEFT);
        hideEncodingBanner();

        diffListView.setCellFactory(list -> new DiffLineCell(CommitDetailView::tooltip));
        diffListView.getStyleClass().add("diff-lines-list");

        diffStatusBox.setAlignment(Pos.CENTER);
        diffStatusBox.getStyleClass().add("diff-status-box");

        diffContentStack.getChildren().addAll(diffListView, diffStatusBox);
        VBox.setVgrow(diffContentStack, Priority.ALWAYS);

        VBox pane = new VBox(8, pathBar, mergeDiffBanner, encodingBanner, diffContentStack);
        pane.getStyleClass().add("detail-card-pane");
        return pane;
    }

    /** 差异区右上角的差异选项（§2.2.4 ⑤、图 5）。 */
    private HBox createDiffOptionsBar() {
        ignoreWhitespaceCheck.setSelected(DiffOptions.DEFAULTS.ignoreWhitespace());
        ignoreWhitespaceCheck.getStyleClass().add("diff-option");
        ignoreWhitespaceCheck.setTooltip(tooltip("对应 git 的 -w：忽略空格和缩进的变化，只看实际内容改动"));
        ignoreWhitespaceCheck.selectedProperty().addListener((obs, prev, curr) -> onDiffOptionsChanged());

        contextLinesLabel.getStyleClass().add("diff-option-label");
        contextLinesLabel.setTooltip(tooltip("差异块上下各显示几行未改动的内容"));
        for (int lines = DiffOptions.MIN_CONTEXT_LINES; lines <= DiffOptions.MAX_CONTEXT_LINES; lines++) {
            contextLinesBox.getItems().add(lines);
        }
        contextLinesBox.setValue(DiffOptions.DEFAULTS.contextLines());
        contextLinesBox.setVisibleRowCount(11);
        contextLinesBox.getStyleClass().add("diff-context-combo");
        contextLinesBox.setTooltip(tooltip("上下文行数（0～10），只影响本次浏览"));
        contextLinesBox.valueProperty().addListener((obs, prev, curr) -> onDiffOptionsChanged());

        HBox bar = new HBox(6, ignoreWhitespaceCheck, contextLinesLabel, contextLinesBox);
        bar.setAlignment(Pos.CENTER_RIGHT);
        return bar;
    }

    private void renderCurrentCommit() {
        bodyLoadSlot.cancel();
        diffLoadSlot.cancel();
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
        loadCommitBodyAsync(session.repoRoot(), currentCommit);
        renderChangedFiles(currentCommit);
        onCommitShown.accept(currentCommit);
    }

    private void updateNavControls() {
        breadcrumbHash.setText(currentCommit.shortHash());
        positionLabel.setText("（" + navigation.positionText() + "）");
        previousButton.setDisable(!navigation.canPrevious());
        nextButton.setDisable(!navigation.canNext());
        setShown(returnToSnapshotButton, navigation.canReturnToSnapshot());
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

        addParentItems(items, commit);
        items.add(dot());
        addHashItems(items, commit);
        items.add(dot());
        addStatsItems(items, commit);

        metaPane.getChildren().setAll(items);
    }

    private void addParentItems(List<Node> items, CommitRecord commit) {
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
            return;
        }

        List<String> parents = commit.parentHashes();
        for (int i = 0; i < parents.size(); i++) {
            if (i > 0) {
                Label comma = new Label(",");
                comma.getStyleClass().add("muted");
                items.add(comma);
            }
            String parentHash = parents.get(i);
            String shortParent = shortHash(parentHash);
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

    private void addHashItems(List<Node> items, CommitRecord commit) {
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
    }

    private static void addStatsItems(List<Node> items, CommitRecord commit) {
        items.add(new Label(commit.filesChanged() + " 个文件"));
        Label addLabel = new Label("+" + commit.additions());
        addLabel.getStyleClass().add("additions");
        Label delLabel = new Label("−" + commit.deletions());
        delLabel.getStyleClass().add("deletions");
        items.add(addLabel);
        items.add(delLabel);
    }

    private void renderChangedFiles(CommitRecord commit) {
        fileCountLabel.setText("变更文件 (" + commit.filesChanged() + ")");
        if (commit.isMerge()) {
            String firstParentShort = shortHash(commit.parentHashes().get(0));
            mergeDiffBannerLabel.setText("合并提交：以下显示相对第一父提交（" + firstParentShort + "）的差异");
            setShown(mergeDiffBanner, true);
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
            resetDiffArea("该提交没有修改任何文件");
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
            clearDiffSelection("没有匹配的文件，请调整过滤条件");
            return;
        }
        if (previous != null && filtered.contains(previous)) {
            fileListView.getSelectionModel().select(previous);
            updatingFileList = false;
        } else {
            // 筛选掉原选中文件时不自动选中过滤后的第一项
            clearDiffSelection("请在左侧选择要查看差异的文件");
        }
    }

    private void clearDiffSelection(String message) {
        fileListView.getSelectionModel().clearSelection();
        updatingFileList = false;
        diffLoadSlot.cancel();
        diffPathLabel.setText("");
        diffPathLabel.setTooltip(null);
        resetDiffArea(message);
    }

    private void loadDiffFor(FileChange change) {
        diffLoadSlot.cancel();
        currentDiff = null;
        if (session == null || currentCommit == null) {
            return;
        }
        String fullPath = FileChangeFormat.fullDisplay(change);
        diffPathLabel.setText(fullPath);
        diffPathLabel.setTooltip(tooltip(fullPath));

        if (change.binary()) {
            hideEncodingBanner();
            showDiffMessage("二进制文件，不显示文本差异");
            return;
        }

        ProgressIndicator spinner = new ProgressIndicator();
        spinner.setMaxSize(36, 36);
        Label loadingLabel = new Label("正在读取文件差异…");
        loadingLabel.getStyleClass().add("muted");
        showDiffStatusNodes(spinner, loadingLabel);
        // 新的一次读取开始后，上一条文件的编码提示不再适用
        hideEncodingBanner();

        // 在 JavaFX 应用线程先取出不可变的值，避免后台线程访问可变字段
        Path repoRoot = session.repoRoot();
        String targetHash = currentCommit.hash();
        DiffOptions options = diffOptions;
        diffLoadSlot.start(
                token -> diffService.readFileDiff(repoRoot, targetHash, change, options, token),
                this::renderFileDiff,
                error -> showDiffStatusNodes(createInlineErrorNodes("未能读取文件差异：", DIFF_READ_FALLBACK_MESSAGE, error)));
    }

    private void renderFileDiff(FileDiff diff) {
        currentDiff = diff;
        if (diff.binary()) {
            hideEncodingBanner();
            showDiffMessage("二进制文件，不显示文本差异");
            return;
        }
        setEncodingBanner(diff.nonUtf8());
        if (diff.lines().isEmpty()) {
            String notice = diff.emptyNotice() == null ? "没有文本内容差异" : diff.emptyNotice();
            showDiffMessage(notice);
            return;
        }
        if (DiffFold.shouldCollapse(diff.lines().size(), largeDiffThreshold)) {
            showCollapsedDiff(diff.lines().size());
            return;
        }
        showDiffLines();
    }

    /** 差异超过阈值时先只显示一行提示，点击后才把上万行交给列表渲染（§2.2.4 ④）。 */
    private void showCollapsedDiff(int lineCount) {
        Hyperlink expand = new Hyperlink(DiffFold.collapsedNotice(lineCount));
        expand.getStyleClass().add("diff-fold-link");
        expand.setTooltip(tooltip("展开后按逐行列表显示；大文件展开后滚动仍然流畅"));
        expand.setOnAction(e -> showDiffLines());
        showDiffStatusNodes(expand);
    }

    private void showDiffLines() {
        if (currentDiff == null) {
            return;
        }
        diffListView.getItems().setAll(currentDiff.lines());
        diffListView.scrollTo(0);
        setShown(diffListView, true);
        setShown(diffStatusBox, false);
    }

    /** 选项改变后只对本次浏览生效：重新读取当前文件的差异，不改写设置。 */
    private void onDiffOptionsChanged() {
        if (syncingDiffOptions) {
            return;
        }
        diffOptions = readOptionsFromControls();
        FileChange selected = fileListView.getSelectionModel().getSelectedItem();
        if (session == null || currentCommit == null || selected == null) {
            return;
        }
        loadDiffFor(selected);
    }

    private DiffOptions readOptionsFromControls() {
        Integer lines = contextLinesBox.getValue();
        return new DiffOptions(ignoreWhitespaceCheck.isSelected(),
                lines == null ? DiffOptions.DEFAULTS.contextLines() : lines);
    }

    /** 离开 P5 时把选项恢复成设置里的初始值（目前是默认值）。 */
    private void resetDiffOptions() {
        syncingDiffOptions = true;
        try {
            ignoreWhitespaceCheck.setSelected(DiffOptions.DEFAULTS.ignoreWhitespace());
            contextLinesBox.setValue(DiffOptions.DEFAULTS.contextLines());
        } finally {
            syncingDiffOptions = false;
        }
        diffOptions = DiffOptions.DEFAULTS;
    }

    private void setEncodingBanner(boolean shown) {
        encodingBannerLabel.setText("文件可能不是 UTF-8 编码，部分字符可能显示异常");
        setShown(encodingBanner, shown);
    }

    private void hideEncodingBanner() {
        encodingBannerLabel.setText("");
        setShown(encodingBanner, false);
    }

    /**
     * 清空差异区并给出占位说明。编码提示与 {@link #currentDiff} 必须一起失效：
     * 否则上一条文件的"可能不是 UTF-8"会残留到下一条（尤其切到没有变更文件的提交、
     * 或过滤条件把已选文件筛掉时，不会经过 {@link #loadDiffFor} 的重置）。
     */
    private void resetDiffArea(String text) {
        hideEncodingBanner();
        currentDiff = null;
        showDiffMessage(text);
    }

    private void showDiffMessage(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("muted");
        label.setWrapText(true);
        showDiffStatusNodes(label);
    }

    private void showDiffStatusNodes(Node... nodes) {
        diffListView.getItems().clear();
        setShown(diffListView, false);
        diffStatusBox.getChildren().setAll(nodes);
        setShown(diffStatusBox, true);
    }

    private void refreshTimeLabel() {
        if (currentCommit != null) {
            timeLabel.setText(timeDisplay.getValue().formatWithOffset(currentCommit));
        }
    }

    private void loadCommitBodyAsync(Path repoRoot, CommitRecord commit) {
        Label loading = new Label("正在读取提交说明…");
        loading.getStyleClass().add("muted");
        showBodyNode(loading);

        String targetHash = commit.hash();
        bodyLoadSlot.start(
                token -> diffService.readCommitBody(repoRoot, targetHash, token),
                body -> {
                    if (body == null || body.isBlank()) {
                        hideBody();
                    } else {
                        Label bodyLabel = new Label(body);
                        bodyLabel.getStyleClass().add("commit-detail-body");
                        bodyLabel.setWrapText(true);
                        showBodyNode(bodyLabel);
                    }
                },
                error -> {
                    bodyContainer.getChildren().setAll(
                            createInlineErrorNodes("未能读取完整提交说明：", BODY_READ_FALLBACK_MESSAGE, error));
                    setShown(bodyContainer, true);
                });
    }

    private Node[] createInlineErrorNodes(String prefix, String fallbackMessage, Throwable error) {
        String message = error instanceof GitException gitError
                ? gitError.userMessage()
                : fallbackMessage;
        Label errorLabel = new Label(prefix + message);
        errorLabel.getStyleClass().add("inline-error");
        errorLabel.setWrapText(true);

        return new Node[]{errorLabel, MessageDialog.technicalDetailsPane(MessageDialog.technicalDetailsText(error), 5, true)};
    }

    private void showBodyNode(Node node) {
        bodyContainer.getChildren().setAll(node);
        setShown(bodyContainer, true);
    }

    private void hideBody() {
        bodyContainer.getChildren().clear();
        setShown(bodyContainer, false);
    }

    private void hideMergeBanner() {
        mergeDiffBannerLabel.setText("");
        setShown(mergeDiffBanner, false);
    }

    private static void setShown(Node node, boolean shown) {
        node.setVisible(shown);
        node.setManaged(shown);
    }

    private static Label dot() {
        Label label = new Label("·");
        label.getStyleClass().add("muted");
        return label;
    }

    private static String shortHash(String hash) {
        return hash.length() > 7 ? hash.substring(0, 7) : hash;
    }

    private static Tooltip tooltip(String text) {
        Tooltip tip = new Tooltip(text);
        tip.setShowDelay(Duration.millis(300));
        tip.setWrapText(true);
        tip.setMaxWidth(360);
        return tip;
    }
}
