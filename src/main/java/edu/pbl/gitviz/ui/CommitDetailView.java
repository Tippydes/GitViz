package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.AppSettings;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.FileChange;
import edu.pbl.gitviz.service.CommitNavigation;
import edu.pbl.gitviz.service.DiffService;
import edu.pbl.gitviz.service.FileChangeFormat;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.service.TimeDisplay;
import javafx.animation.PauseTransition;
import javafx.beans.value.ObservableValue;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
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
 * P5 提交详情与差异页（§2.2.4）：导航栏、提交信息头、变更文件列表，差异区交给 {@link DiffPane}。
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

    private static final String BODY_READ_FALLBACK_MESSAGE =
            "读取提交说明时发生了意外错误。请切换其他提交或按 F5 刷新仓库；若仍无法解决，可展开下方技术详情协助排查。";

    private final DiffService diffService;
    private final ObservableValue<TimeDisplay> timeDisplay;
    private final Runnable onBack;
    private final Consumer<CommitRecord> onCommitShown;
    private final Consumer<CommitRecord> onEditBookmark;

    // 导航栏控件
    private final Button backButton = new Button("‹ 返回列表");
    private final Hyperlink historyBreadcrumb = new Hyperlink("提交历史");
    private final Label breadcrumbHash = new Label();
    private final Label positionLabel = new Label();
    private final Button returnToSnapshotButton = new Button("回到原快照提交");
    private final Button previousButton = new Button("▲ 上一条");
    private final Button nextButton = new Button("▼ 下一条");
    private final Button editNoteButton = new Button("★ 编辑笔记");

    // 提交信息头控件
    private final Label subjectLabel = new Label();
    private final FlowPane metaPane = new FlowPane(8, 4);
    private final VBox bodyContainer = new VBox(8);
    private final Label timeLabel = new Label();
    private final PauseTransition copyFeedbackTimer = new PauseTransition(Duration.seconds(1.5));

    // 变更文件列表控件
    private final Label fileCountLabel = new Label();
    private final TextField fileFilterField = new TextField();
    private final ListView<FileChange> fileListView = new ListView<>();

    private final LoadSlot<String> bodyLoadSlot;
    private final LoadSlot<List<FileChange>> fileChangesLoadSlot;
    private final DiffPane diffPane;

    private RepositorySession session;
    private AuthorColors authorColors = AuthorColors.EMPTY;
    private CommitNavigation navigation;
    private CommitRecord currentCommit;
    private List<FileChange> displayedChanges = List.of();
    private boolean updatingFileList;

    public CommitDetailView(DiffService diffService,
                            Executor backgroundExecutor,
                            ObservableValue<TimeDisplay> timeDisplay,
                            Runnable onBack,
                            Consumer<CommitRecord> onCommitShown,
                            Consumer<CommitRecord> onEditBookmark) {
        this.diffService = Objects.requireNonNull(diffService, "diffService");
        Objects.requireNonNull(backgroundExecutor, "backgroundExecutor");
        this.timeDisplay = Objects.requireNonNull(timeDisplay, "timeDisplay");
        this.onBack = Objects.requireNonNull(onBack, "onBack");
        this.onCommitShown = Objects.requireNonNull(onCommitShown, "onCommitShown");
        this.onEditBookmark = Objects.requireNonNull(onEditBookmark, "onEditBookmark");
        this.bodyLoadSlot = new LoadSlot<>(backgroundExecutor);
        this.fileChangesLoadSlot = new LoadSlot<>(backgroundExecutor);
        this.diffPane = new DiffPane(diffService, backgroundExecutor, this::reloadSelectedDiff);

        getStyleClass().add("gv-commit-detail");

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
        this.authorColors = AuthorColors.fromAuthors(session.authors());
        this.navigation = CommitNavigation.open(commitHash, snapshotHashes);
        renderCurrentCommit();
    }

    /** 离开 P5 或切换仓库时取消后台读取并释放引用。 */
    public void clear() {
        bodyLoadSlot.cancel();
        fileChangesLoadSlot.cancel();
        diffPane.clear();
        copyFeedbackTimer.stop();
        session = null;
        authorColors = AuthorColors.EMPTY;
        navigation = null;
        currentCommit = null;
        displayedChanges = List.of();
        subjectLabel.setText("");
        metaPane.getChildren().clear();
        hideBody();
        updatingFileList = true;
        fileFilterField.clear();
        fileListView.getItems().clear();
        updatingFileList = false;
    }

    /** 阶段二后台统计完成后平滑同步会话引用，不中断当前提交浏览。 */
    public void updateSessionStats(RepositorySession fullSession) {
        if (this.session == null || !this.session.repoRoot().equals(fullSession.repoRoot())) {
            return;
        }
        this.session = fullSession;
        if (currentCommit == null || currentCommit.statsReady()) {
            return;
        }
        fullSession.findCommit(currentCommit.hash()).ifPresent(updated -> {
            if (!updated.statsReady()) {
                return;
            }
            fileChangesLoadSlot.cancel();
            currentCommit = updated;
            renderHeaderMetadata(updated);
            applyLoadedChanges(updated.fileChanges());
            onCommitShown.accept(updated);
        });
    }

    /**
     * 设置透传入口（#19）：把默认差异选项、折叠阈值、差异字号与界面字号注入差异子面板。
     *
     * <p>字号立即生效（{@code DiffPane} 会刷新已渲染的行）；默认选项在正浏览某次提交时不改动当前控件，
     * 下次进入 P5 才成为初始值——与"P5 中的临时修改只对本次浏览生效"是同一套语义（§2.2.4 ⑤）。
     */
    public void applyDiffSettings(AppSettings settings) {
        diffPane.setDefaultOptions(settings.diffOptions());
        diffPane.setLargeDiffThreshold(settings.largeDiffThreshold());
        diffPane.setDiffFontSize(settings.diffFontSize());
        diffPane.setUiFontSize(settings.uiFontSize());
    }

    /** 当前正在查看的提交哈希；未打开时为 null（供 T09 返回列表定位）。 */
    public String currentHash() {
        return currentCommit == null ? null : currentCommit.hash();
    }

    /** 当前正在查看的提交；未打开时为空。 */
    public Optional<CommitRecord> currentCommit() {
        return Optional.ofNullable(currentCommit);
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
        backButton.setTooltip(UiSupport.tooltip("返回提交列表（Esc）"));
        backButton.setOnAction(e -> onBack.run());

        historyBreadcrumb.getStyleClass().add("gv-breadcrumb-link");
        historyBreadcrumb.setTooltip(UiSupport.tooltip("返回提交列表（Esc）"));
        historyBreadcrumb.setOnAction(e -> onBack.run());

        Label separator = new Label("›");
        separator.getStyleClass().add("muted");

        breadcrumbHash.getStyleClass().addAll("mono", "muted");
        positionLabel.getStyleClass().add("muted");

        returnToSnapshotButton.setTooltip(UiSupport.tooltip("回到进入父提交链接前正在查看的那条提交"));
        returnToSnapshotButton.setOnAction(e -> returnToSnapshot());
        UiSupport.setShown(returnToSnapshotButton, false);

        previousButton.setTooltip(UiSupport.tooltip("上一条提交（Alt+↑）"));
        previousButton.setOnAction(e -> goPrevious());

        nextButton.setTooltip(UiSupport.tooltip("下一条提交（Alt+↓）"));
        nextButton.setOnAction(e -> goNext());

        editNoteButton.setTooltip(UiSupport.tooltip("添加或编辑这次提交的书签与笔记（Ctrl+D）"));
        editNoteButton.setOnAction(event -> {
            if (currentCommit != null) {
                onEditBookmark.accept(currentCommit);
            }
        });

        Pane spacer = new Pane();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox nav = new HBox(8, backButton, historyBreadcrumb, separator, breadcrumbHash,
                positionLabel, returnToSnapshotButton, spacer, editNoteButton, previousButton, nextButton);
        nav.setAlignment(Pos.CENTER_LEFT);
        nav.getStyleClass().add("gv-commit-nav");
        return nav;
    }

    private VBox createHeaderCard() {
        subjectLabel.getStyleClass().add("gv-commit-title");
        subjectLabel.setWrapText(true);

        metaPane.getStyleClass().add("gv-commit-meta");
        metaPane.setAlignment(Pos.CENTER_LEFT);

        bodyContainer.getStyleClass().add("gv-commit-body-box");
        hideBody();

        VBox card = new VBox(8, subjectLabel, metaPane, bodyContainer);
        card.getStyleClass().add("gv-commit-header");
        return card;
    }

    private SplitPane createContentSplit() {
        VBox filesPane = createFilesPane();

        SplitPane splitPane = new SplitPane(filesPane, diffPane);
        splitPane.setDividerPositions(0.32);
        SplitPane.setResizableWithParent(filesPane, false);
        splitPane.getStyleClass().add("gv-commit-split");
        return splitPane;
    }

    private VBox createFilesPane() {
        fileCountLabel.getStyleClass().add("section-subtitle");
        // 窄面板下标题不能被过滤框挤成「变更文…」：标题保留首选宽度，让输入框让步（§7.3 不裁切关键信息）
        fileCountLabel.setMinWidth(Region.USE_PREF_SIZE);
        fileFilterField.setPromptText("过滤文件...");
        fileFilterField.setTooltip(UiSupport.tooltip("按文件名或路径关键词筛选（不区分大小写）"));
        fileFilterField.setMinWidth(80);
        fileFilterField.textProperty().addListener((obs, prev, curr) -> applyFileFilter());
        HBox.setHgrow(fileFilterField, Priority.ALWAYS);

        HBox topBar = new HBox(8, fileCountLabel, fileFilterField);
        topBar.setAlignment(Pos.CENTER_LEFT);
        topBar.getStyleClass().add("gv-panel-header");

        fileListView.getSelectionModel().setSelectionMode(SelectionMode.SINGLE);
        fileListView.setCellFactory(list -> new ChangedFileCell(UiSupport::tooltip));
        fileListView.getStyleClass().add("gv-file-list");
        fileListView.getSelectionModel().selectedItemProperty().addListener((obs, prev, curr) -> {
            if (updatingFileList) {
                return;
            }
            if (curr != null) {
                loadDiffFor(curr);
            } else {
                diffPane.cancelLoad();
            }
        });
        VBox.setVgrow(fileListView, Priority.ALWAYS);

        Label legend = new Label("A 新增  M 修改  D 删除  R 重命名  C 复制  T 类型变化 · 悬停显示完整路径");
        legend.getStyleClass().add("gv-file-legend");
        legend.setWrapText(true);
        // 高度不够时 VBox 会把图例压回一行再省略成「C 复制…」；图例必须占满两行，
        // 空间不足时让可滚动的文件列表收缩。
        legend.setMinHeight(Region.USE_PREF_SIZE);

        VBox pane = new VBox(8, topBar, fileListView, legend);
        pane.getStyleClass().add("gv-detail-pane");
        pane.setMinWidth(260);
        pane.setPrefWidth(340);
        return pane;
    }

    private void renderCurrentCommit() {
        bodyLoadSlot.cancel();
        fileChangesLoadSlot.cancel();
        diffPane.cancelLoad();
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
        UiSupport.setShown(returnToSnapshotButton, navigation.canReturnToSnapshot());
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
        items.add(UiSupport.authorPill(UiSupport.authorText(commit), authorColors.styleClassFor(commit)));
        items.add(UiSupport.dot());

        refreshTimeLabel();
        items.add(timeLabel);
        items.add(UiSupport.dot());

        addParentItems(items, commit);
        items.add(UiSupport.dot());
        addHashItems(items, commit);
        items.add(UiSupport.dot());
        addStatsItems(items, commit);

        metaPane.getChildren().setAll(items);
    }

    private void addParentItems(List<Node> items, CommitRecord commit) {
        Label parentTitle = new Label("父提交");
        parentTitle.setTooltip(UiSupport.tooltip(PARENT_COMMIT_HELP));
        items.add(parentTitle);

        if (commit.isMerge()) {
            Label mergeBadge = new Label("合并提交");
            mergeBadge.getStyleClass().add("gv-merge-badge");
            mergeBadge.setTooltip(UiSupport.tooltip(MERGE_COMMIT_HELP));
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
            String shortParent = UiSupport.shortHash(parentHash);
            if (session.findCommit(parentHash).isPresent()) {
                Hyperlink link = new Hyperlink(shortParent);
                link.getStyleClass().addAll("mono", "gv-parent-link");
                link.setTooltip(UiSupport.tooltip("点击查看父提交 " + shortParent));
                link.setOnAction(e -> jumpToCommit(parentHash));
                items.add(link);
            } else {
                Label missing = new Label(shortParent);
                missing.getStyleClass().addAll("mono", "muted");
                missing.setTooltip(UiSupport.tooltip(SHALLOW_PARENT_HELP));
                items.add(missing);
            }
        }
    }

    private void addHashItems(List<Node> items, CommitRecord commit) {
        items.add(new Label("哈希"));
        Label hashLabel = new Label(commit.hash());
        hashLabel.getStyleClass().addAll("mono", "gv-hash-pill");
        hashLabel.setTooltip(UiSupport.tooltip("完整提交哈希"));
        items.add(hashLabel);

        Button copyHashButton = new Button("复制");
        copyHashButton.getStyleClass().add("gv-copy-hash");
        copyHashButton.setTooltip(UiSupport.tooltip("复制完整哈希到剪贴板"));
        copyHashButton.setOnAction(e ->
                UiSupport.copyWithFeedback(commit.hash(), copyHashButton, copyFeedbackTimer));
        items.add(copyHashButton);
    }

    private static void addStatsItems(List<Node> items, CommitRecord commit) {
        if (!commit.statsReady()) {
            Label pending = new Label("文件变更读取中…");
            pending.getStyleClass().add("muted");
            items.add(pending);
            return;
        }
        items.add(new Label(commit.filesChanged() + " 个文件"));
        Label addLabel = new Label("+" + commit.additions());
        addLabel.getStyleClass().addAll("mono", "additions", "gv-stat-chip", "is-add");
        Label delLabel = new Label("−" + commit.deletions());
        delLabel.getStyleClass().addAll("mono", "deletions", "gv-stat-chip", "is-del");
        items.add(addLabel);
        items.add(delLabel);
    }

    private void renderChangedFiles(CommitRecord commit) {
        if (commit.isMerge()) {
            String firstParentShort = UiSupport.shortHash(commit.parentHashes().get(0));
            diffPane.showMergeBanner(firstParentShort);
        } else {
            diffPane.hideMergeBanner();
        }
        if (commit.statsReady()) {
            applyLoadedChanges(commit.fileChanges());
            return;
        }
        displayedChanges = List.of();
        fileCountLabel.setText("变更文件 (读取中…)");
        updatingFileList = true;
        fileFilterField.clear();
        fileListView.getItems().clear();
        updatingFileList = false;
        fileListView.setPlaceholder(new Label("正在读取变更文件…"));
        diffPane.resetDiffArea("读取中…", "正在按需读取该提交的变更文件…");

        Path root = session.repoRoot();
        String targetHash = commit.hash();
        fileChangesLoadSlot.start(
                token -> diffService.readCommitFileChanges(root, targetHash, token),
                changes -> {
                    if (currentCommit == null || !currentCommit.hash().equals(targetHash)) {
                        return;
                    }
                    CommitRecord enriched = new CommitRecord(
                            currentCommit.hash(), currentCommit.parentHashes(),
                            currentCommit.authorName(), currentCommit.authorEmail(),
                            currentCommit.authorTime(), currentCommit.subject(), changes, true);
                    currentCommit = enriched;
                    renderHeaderMetadata(enriched);
                    applyLoadedChanges(changes);
                    onCommitShown.accept(enriched);
                },
                error -> {
                    if (currentCommit == null || !currentCommit.hash().equals(targetHash)) {
                        return;
                    }
                    fileCountLabel.setText("变更文件 (读取失败)");
                    fileListView.setPlaceholder(new Label("未能读取变更文件列表"));
                    diffPane.resetDiffArea("读取失败", "按需读取变更文件失败，请稍后重试或等待后台统计完成。");
                });
    }

    private void applyLoadedChanges(List<FileChange> changes) {
        displayedChanges = List.copyOf(changes);
        fileCountLabel.setText("变更文件 (" + displayedChanges.size() + ")");
        updatingFileList = true;
        fileFilterField.clear();
        fileListView.setItems(FXCollections.observableArrayList(displayedChanges));
        updatingFileList = false;

        if (displayedChanges.isEmpty()) {
            fileListView.setPlaceholder(new Label("该提交没有变更文件"));
            diffPane.resetDiffArea("（无变更文件）", "该提交没有修改任何文件");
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
        List<FileChange> allChanges = displayedChanges;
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
        diffPane.cancelLoad();
        diffPane.resetDiffArea("", message);
    }

    private void loadDiffFor(FileChange change) {
        if (session == null || currentCommit == null) {
            return;
        }
        diffPane.loadDiffFor(session, currentCommit.hash(), change);
    }

    /** 差异选项改动后由子面板回调：用列表当前选中项重读差异（§2.2.4 ⑤）。 */
    private void reloadSelectedDiff() {
        FileChange selected = fileListView.getSelectionModel().getSelectedItem();
        if (selected != null) {
            loadDiffFor(selected);
        }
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
                        bodyLabel.getStyleClass().add("gv-commit-body");
                        bodyLabel.setWrapText(true);
                        showBodyNode(bodyLabel);
                    }
                },
                error -> {
                    bodyContainer.getChildren().setAll(
                            UiSupport.inlineErrorNodes("未能读取完整提交说明：", BODY_READ_FALLBACK_MESSAGE, error));
                    UiSupport.setShown(bodyContainer, true);
                });
    }

    private void showBodyNode(Node node) {
        bodyContainer.getChildren().setAll(node);
        UiSupport.setShown(bodyContainer, true);
    }

    private void hideBody() {
        bodyContainer.getChildren().clear();
        UiSupport.setShown(bodyContainer, false);
    }

}
