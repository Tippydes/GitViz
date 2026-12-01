package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.service.DiffService;
import edu.pbl.gitviz.service.TimeDisplay;
import edu.pbl.gitviz.service.git.GitException;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * P3 提交摘要区（§2.2.2 ⑥）：单击提交后在右侧预览作者、时间、父提交、改动规模与提交说明正文前几行。
 *
 * <p>正文不在缓存中，选中时由 {@link DiffService#readCommitBody} 在后台按需读取并放入内存小缓存，
 * 与 P5 共用同一份缓存，不写盘（§3.1 表 6）。切换或离开时取消前序读取并丢弃过期回调。
 */
public final class CommitSummaryView extends VBox {

    /** 摘要区最多显示的正文行数；完整正文在 P5（§2.2.2 ⑥"前几行"）。 */
    static final int BODY_MAX_LINES = 8;

    private static final String BODY_READ_FALLBACK =
            "读取提交说明时发生了意外错误。请切换其他提交或按 F5 刷新仓库；若仍无法解决，可展开下方技术详情协助排查。";
    private static final String PARENT_HELP =
            "父提交：当前提交是直接基于哪个历史版本修改而来的。\n"
                    + "一般提交只有 1 个父提交；仓库最初的根提交没有父提交；合并提交有 2 个或更多父提交。";
    private static final String SHALLOW_PARENT_HELP =
            "该父提交不在当前筛选结果中，无法在列表中定位。可清除筛选后再查看。";

    private final DiffService diffService;
    private final ObservableValue<TimeDisplay> timeDisplay;
    private final Consumer<String> onParentSelected;
    private final Consumer<String> onOpenDetail;
    private final Consumer<String> statusHint;
    private final LoadSlot<String> bodyLoadSlot;
    private final javafx.animation.PauseTransition copyFeedbackTimer = new javafx.animation.PauseTransition(Duration.seconds(1.5));

    private final Label placeholder = new Label("选择一条提交以查看摘要");
    private final Label subjectLabel = new Label();
    private final FlowPane metaPane = new FlowPane(6, 4);
    private final StackPane bodyStack = new StackPane();
    private final VBox bodyBox = new VBox(4);
    private final HBox actionBar = new HBox(8);

    private Path repoRoot;
    private CommitRecord current;

    public CommitSummaryView(DiffService diffService,
                             Executor backgroundExecutor,
                             ObservableValue<TimeDisplay> timeDisplay,
                             Consumer<String> onParentSelected,
                             Consumer<String> onOpenDetail,
                             Consumer<String> statusHint) {
        this.diffService = Objects.requireNonNull(diffService, "diffService");
        Objects.requireNonNull(backgroundExecutor, "backgroundExecutor");
        this.timeDisplay = Objects.requireNonNull(timeDisplay, "timeDisplay");
        this.onParentSelected = Objects.requireNonNull(onParentSelected, "onParentSelected");
        this.onOpenDetail = Objects.requireNonNull(onOpenDetail, "onOpenDetail");
        this.statusHint = Objects.requireNonNull(statusHint, "statusHint");
        this.bodyLoadSlot = new LoadSlot<>(backgroundExecutor);

        getStyleClass().add("commit-summary-view");
        setAlignment(Pos.TOP_LEFT);
        configure();
        clear();
    }

    private void configure() {
        placeholder.getStyleClass().addAll("muted", "summary-placeholder");
        subjectLabel.getStyleClass().add("summary-subject");
        subjectLabel.setWrapText(true);
        metaPane.getStyleClass().add("summary-meta");
        metaPane.setAlignment(Pos.TOP_LEFT);
        bodyBox.getStyleClass().add("summary-body-box");
        bodyStack.getChildren().add(bodyBox);
        VBox.setVgrow(bodyStack, Priority.ALWAYS);

        Button viewDiff = new Button("查看差异");
        viewDiff.getStyleClass().add("summary-view-diff");
        viewDiff.setTooltip(tooltip("进入提交详情与差异页（双击提交或按 Enter 也可进入）"));
        viewDiff.setOnAction(event -> {
            if (current != null) {
                onOpenDetail.accept(current.hash());
            }
        });

        Button editNote = new Button("编辑笔记");
        editNote.setDisable(true);
        editNote.setTooltip(tooltip("为提交添加书签与笔记的功能将在后续版本提供"));
        actionBar.getChildren().addAll(viewDiff, editNote);
        actionBar.setAlignment(Pos.CENTER_LEFT);

        getChildren().addAll(placeholder, subjectLabel, metaPane, bodyStack, actionBar);
    }

    /**
     * 显示一条提交摘要；空值等价于清空（§2.2.2 ⑥ 未选中时显示占位）。
     *
     * @param repoRoot      仓库根目录，供后台按需读取正文
     * @param visibleHashes 当前筛选结果的哈希集合，决定父提交是否可点击定位
     */
    public void show(Path repoRoot, Set<String> visibleHashes, CommitRecord commit) {
        if (commit == null) {
            clear();
            return;
        }
        bodyLoadSlot.cancel();
        copyFeedbackTimer.stop();
        this.repoRoot = Objects.requireNonNull(repoRoot, "repoRoot");
        this.current = commit;

        subjectLabel.getStyleClass().remove("muted");
        if (commit.subject().isEmpty()) {
            subjectLabel.setText("（无提交说明）");
            subjectLabel.getStyleClass().add("muted");
        } else {
            subjectLabel.setText(commit.subject());
        }
        subjectLabel.setTooltip(tooltip(commit.subject()));

        List<Node> items = new ArrayList<>();
        items.add(label("作者", authorText(commit)));
        items.add(dot());
        items.add(label("时间", timeDisplay.getValue().formatWithOffset(commit)));
        items.add(dot());
        addParentItem(items, commit, visibleHashes);
        items.add(dot());
        addHashItem(items, commit);
        items.add(dot());
        Label stats = new Label("变更 " + commit.filesChanged() + " 个文件 · +" + commit.additions()
                + " −" + commit.deletions());
        stats.getStyleClass().add("summary-stats");
        items.add(stats);
        metaPane.getChildren().setAll(items);

        loadBodyAsync(repoRoot, commit);
        showContent(true);
    }

    /** 离开 P3 或换仓库时取消后台读取并释放引用。 */
    public void clear() {
        bodyLoadSlot.cancel();
        copyFeedbackTimer.stop();
        repoRoot = null;
        current = null;
        subjectLabel.setText("");
        metaPane.getChildren().clear();
        bodyBox.getChildren().clear();
        showContent(false);
    }

    public CommitRecord currentCommit() {
        return current;
    }

    private void loadBodyAsync(Path root, CommitRecord commit) {
        Label loading = new Label("正在读取提交说明…");
        loading.getStyleClass().add("muted");
        bodyBox.getChildren().setAll(loading);

        String targetHash = commit.hash();
        bodyLoadSlot.start(
                token -> diffService.readCommitBody(root, targetHash, token),
                body -> renderBody(body),
                error -> {
                    String message = error instanceof GitException gitError
                            ? gitError.userMessage() : BODY_READ_FALLBACK;
                    Label errorLabel = new Label("未能读取完整提交说明：" + message);
                    errorLabel.getStyleClass().add("inline-error");
                    errorLabel.setWrapText(true);
                    bodyBox.getChildren().setAll(errorLabel,
                            MessageDialog.technicalDetailsPane(MessageDialog.technicalDetailsText(error), 5, true));
                });
    }

    private void renderBody(String body) {
        if (body == null || body.isBlank()) {
            bodyBox.getChildren().clear();
            return;
        }
        Label label = new Label(preview(body, BODY_MAX_LINES));
        label.getStyleClass().add("summary-body");
        label.setWrapText(true);
        bodyBox.getChildren().setAll(label);
    }

    /** 摘要区只显示正文前几行，超出时加省略提示；完整正文在 P5。包级可见供单测。 */
    static String preview(String body, int maxLines) {
        List<String> lines = body.lines().toList();
        List<String> shown = lines.size() <= maxLines ? lines : lines.subList(0, maxLines);
        return String.join("\n", shown)
                + (lines.size() > maxLines ? "\n……（完整说明请在差异页查看）" : "");
    }

    private void addParentItem(List<Node> items, CommitRecord commit, Set<String> visibleHashes) {
        Label title = new Label("父提交");
        title.setTooltip(tooltip(PARENT_HELP));
        items.add(title);
        if (commit.isRoot()) {
            Label root = new Label("无（根提交）");
            root.getStyleClass().add("muted");
            items.add(root);
            return;
        }
        List<String> parents = commit.parentHashes();
        for (int i = 0; i < parents.size(); i++) {
            if (i > 0) {
                Label comma = new Label(",");
                comma.getStyleClass().add("muted");
                items.add(comma);
            }
            String hash = parents.get(i);
            String shortHash = hash.length() > 7 ? hash.substring(0, 7) : hash;
            if (visibleHashes.contains(hash)) {
                Hyperlink link = new Hyperlink(shortHash);
                link.getStyleClass().addAll("mono", "parent-link");
                link.setTooltip(tooltip("点击在列表中定位父提交 " + shortHash));
                link.setOnAction(event -> onParentSelected.accept(hash));
                items.add(link);
            } else {
                Label missing = new Label(shortHash);
                missing.getStyleClass().addAll("mono", "muted");
                missing.setTooltip(tooltip(SHALLOW_PARENT_HELP));
                missing.setOnMouseClicked(event -> statusHint.accept(
                        "父提交 " + shortHash + " 不在当前筛选结果中，清除筛选后可查看"));
                items.add(missing);
            }
        }
    }

    private void addHashItem(List<Node> items, CommitRecord commit) {
        items.add(new Label("哈希"));
        Label hashLabel = new Label(commit.hash());
        hashLabel.getStyleClass().addAll("mono", "muted");
        items.add(hashLabel);
        Button copy = new Button("复制");
        copy.getStyleClass().add("copy-hash-button");
        copy.setTooltip(tooltip("复制完整哈希到剪贴板"));
        copy.setOnAction(event -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(commit.hash());
            Clipboard.getSystemClipboard().setContent(content);
            copy.setText("已复制");
            copyFeedbackTimer.setOnFinished(e -> copy.setText("复制"));
            copyFeedbackTimer.playFromStart();
        });
        items.add(copy);
    }

    private void showContent(boolean shown) {
        for (Node node : List.of(placeholder, subjectLabel, metaPane, bodyStack, actionBar)) {
            node.setVisible(shown);
            node.setManaged(shown);
        }
        placeholder.setVisible(!shown);
        placeholder.setManaged(!shown);
    }

    private static Label label(String title, String value) {
        Label label = new Label(title + " " + value);
        return label;
    }

    private static String authorText(CommitRecord commit) {
        return commit.authorEmail().isEmpty()
                ? commit.authorName()
                : commit.authorName() + " <" + commit.authorEmail() + ">";
    }

    private static Label dot() {
        Label dot = new Label("·");
        dot.getStyleClass().add("muted");
        return dot;
    }

    private static Tooltip tooltip(String text) {
        Tooltip tip = new Tooltip(text);
        tip.setShowDelay(Duration.millis(300));
        tip.setWrapText(true);
        tip.setMaxWidth(360);
        return tip;
    }

}
