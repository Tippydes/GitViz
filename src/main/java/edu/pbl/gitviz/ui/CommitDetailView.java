package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.service.CommitNavigation;
import edu.pbl.gitviz.service.DiffService;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.service.TimeDisplay;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitException;
import javafx.animation.PauseTransition;
import javafx.beans.value.ObservableValue;
import javafx.concurrent.Task;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TitledPane;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executor;

/**
 * P5 提交详情与差异页（§2.2.4）。
 *
 * <p>本步先搭建导航栏（返回列表、面包屑、快照位置、回到原快照提交、上一条 / 下一条）与提交信息头
 * （标题、作者、带时区时间、父提交链接/浅克隆提示、完整哈希复制、文件与增删行统计、异步读取的提交正文）。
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

    // 主内容占位区（小任务 3 将替换为变更文件列表 + 统一差异区）
    private final VBox detailPlaceholder = new VBox();

    private RepositorySession session;
    private CommitNavigation navigation;
    private CommitRecord currentCommit;
    private BodyLoadAttempt inFlightBody;

    public CommitDetailView(DiffService diffService,
                            Executor backgroundExecutor,
                            ObservableValue<TimeDisplay> timeDisplay,
                            Runnable onBack) {
        this.diffService = Objects.requireNonNull(diffService, "diffService");
        this.backgroundExecutor = Objects.requireNonNull(backgroundExecutor, "backgroundExecutor");
        this.timeDisplay = Objects.requireNonNull(timeDisplay, "timeDisplay");
        this.onBack = Objects.requireNonNull(onBack, "onBack");

        getStyleClass().add("commit-detail-view");

        HBox navBar = createNavBar();
        VBox headerCard = createHeaderCard();
        detailPlaceholder.setAlignment(Pos.CENTER);
        detailPlaceholder.getStyleClass().add("commit-detail-placeholder");
        Label placeholderText = new Label("变更文件列表与文本差异区正在构建中");
        placeholderText.getStyleClass().add("muted");
        detailPlaceholder.getChildren().add(placeholderText);
        VBox.setVgrow(detailPlaceholder, Priority.ALWAYS);

        getChildren().addAll(navBar, headerCard, detailPlaceholder);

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
        copyFeedbackTimer.stop();
        session = null;
        navigation = null;
        currentCommit = null;
        subjectLabel.setText("");
        metaPane.getChildren().clear();
        hideBody();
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

    private void renderCurrentCommit() {
        cancelBodyLoad();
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
            showBodyError(error);
        });
        inFlightBody = new BodyLoadAttempt(token, task);
        backgroundExecutor.execute(task);
    }

    private void showBodyError(Throwable error) {
        String message = error instanceof GitException gitError
                ? gitError.userMessage()
                : "读取完整提交说明时发生错误。";
        Label errorLabel = new Label("未能读取完整提交说明：" + message);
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
            bodyContainer.getChildren().setAll(errorLabel, pane);
        } else {
            bodyContainer.getChildren().setAll(errorLabel);
        }
        bodyContainer.setVisible(true);
        bodyContainer.setManaged(true);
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

    private void cancelBodyLoad() {
        BodyLoadAttempt attempt = inFlightBody;
        if (attempt != null) {
            inFlightBody = null;
            attempt.token.cancel();
            attempt.task.cancel();
        }
    }

    private boolean isCurrentBodyTask(Task<?> task) {
        return inFlightBody != null && inFlightBody.task == task;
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

    private record BodyLoadAttempt(CancellationToken token, Task<String> task) {
    }
}
