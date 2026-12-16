package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.service.DiffService;
import edu.pbl.gitviz.service.TimeDisplay;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Pos;
import javafx.animation.PauseTransition;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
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
    private static final String FILTERED_OUT_PARENT_HELP =
            "该父提交不在当前筛选结果中，无法在列表中定位。可清除筛选后再查看。";

    private final DiffService diffService;
    private final ObservableValue<TimeDisplay> timeDisplay;
    private final Consumer<String> onParentSelected;
    private final Consumer<String> onOpenDetail;
    private final Consumer<CommitRecord> onEditBookmark;
    private final Consumer<String> statusHint;
    private final LoadSlot<String> bodyLoadSlot;
    private final PauseTransition copyFeedbackTimer = new PauseTransition(Duration.seconds(1.5));

    private final HBox cardHeader = new HBox(8);
    private final Label placeholder = new Label("选择一条提交以查看摘要");
    private final Label subjectLabel = new Label();
    private final VBox metaBox = new VBox(8);
    private final FlowPane metaPane = new FlowPane(8, 4);
    private final HBox overviewBar = new HBox(8);
    private final Label overviewLabel = new Label();
    private final HBox hashRow = new HBox(8);
    private final Label hashLabel = new Label();
    private final Button copyButton = new Button("复制");
    private final VBox bodyBox = new VBox(4);
    private final HBox actionBar = new HBox(8);
    private final VBox cardContent = new VBox(12);

    private Path repoRoot;
    private CommitRecord current;
    private Set<String> visibleHashes = Set.of();
    private AuthorColors authorColors = AuthorColors.EMPTY;

    public CommitSummaryView(DiffService diffService,
                             Executor backgroundExecutor,
                             ObservableValue<TimeDisplay> timeDisplay,
                             Consumer<String> onParentSelected,
                             Consumer<String> onOpenDetail,
                             Consumer<CommitRecord> onEditBookmark,
                             Consumer<String> statusHint) {
        this.diffService = Objects.requireNonNull(diffService, "diffService");
        Objects.requireNonNull(backgroundExecutor, "backgroundExecutor");
        this.timeDisplay = Objects.requireNonNull(timeDisplay, "timeDisplay");
        this.onParentSelected = Objects.requireNonNull(onParentSelected, "onParentSelected");
        this.onOpenDetail = Objects.requireNonNull(onOpenDetail, "onOpenDetail");
        this.onEditBookmark = Objects.requireNonNull(onEditBookmark, "onEditBookmark");
        this.statusHint = Objects.requireNonNull(statusHint, "statusHint");
        this.bodyLoadSlot = new LoadSlot<>(backgroundExecutor);

        getStyleClass().add("gv-summary-card");
        setAlignment(Pos.TOP_LEFT);
        configure();
        clear();
        // 时区/格式变化统一由 HistoryView.applyFilter() 刷新摘要（它也会重算筛选结果）。
        // 不在这里单独监听，否则会和 applyFilter 各调一次 show()，造成多余调度与加载闪烁（二轮复审收口）。
    }

    private void configure() {
        Label headerTitle = new Label("提交摘要");
        headerTitle.getStyleClass().add("section-subtitle");
        cardHeader.getStyleClass().add("gv-summary-head");
        cardHeader.setAlignment(Pos.CENTER_LEFT);
        cardHeader.getChildren().add(headerTitle);

        placeholder.getStyleClass().addAll("muted", "gv-summary-placeholder");
        subjectLabel.getStyleClass().add("gv-summary-subject");
        subjectLabel.setWrapText(true);
        metaPane.getStyleClass().add("gv-summary-meta");
        metaPane.setAlignment(Pos.CENTER_LEFT);
        // 变更概览条：整条 primary-container 浅底（§6.4），与上面一行纯文字的元信息分开
        overviewBar.getStyleClass().add("gv-summary-overview");
        overviewBar.setAlignment(Pos.CENTER_LEFT);
        overviewBar.setMinWidth(0);
        overviewBar.setMaxWidth(Double.MAX_VALUE);
        overviewLabel.getStyleClass().add("gv-summary-stats");
        overviewLabel.setWrapText(true);
        overviewBar.getChildren().add(overviewLabel);
        hashRow.setAlignment(Pos.CENTER_LEFT);
        hashRow.setMinWidth(0);
        hashRow.setMaxWidth(Double.MAX_VALUE);
        Label hashTitle = new Label("完整哈希");
        hashTitle.getStyleClass().add("muted");
        hashLabel.getStyleClass().addAll("mono", "gv-summary-hash");
        hashLabel.setWrapText(true);
        hashLabel.setMinWidth(80);
        hashLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(hashLabel, Priority.ALWAYS);
        bodyBox.getStyleClass().add("gv-summary-body-box");
        VBox.setVgrow(bodyBox, Priority.ALWAYS);

        copyButton.getStyleClass().add("gv-copy-hash");
        copyButton.setTooltip(UiSupport.tooltip("复制完整哈希到剪贴板"));
        copyButton.setOnAction(event -> {
            if (current == null) {
                return;
            }
            UiSupport.copyWithFeedback(current.hash(), copyButton, copyFeedbackTimer);
        });
        hashRow.getChildren().addAll(hashTitle, hashLabel, copyButton);

        metaBox.getStyleClass().add("gv-summary-meta-box");
        metaBox.getChildren().addAll(hashRow, metaPane);

        Button viewDiff = new Button("查看差异");
        viewDiff.getStyleClass().add("gv-primary-button");
        viewDiff.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(viewDiff, Priority.ALWAYS);
        viewDiff.setTooltip(UiSupport.tooltip("进入提交详情与差异页（双击提交或按 Enter 也可进入）"));
        viewDiff.setOnAction(event -> {
            if (current != null) {
                onOpenDetail.accept(current.hash());
            }
        });

        Button editNote = new Button("★ 编辑笔记");
        editNote.setTooltip(UiSupport.tooltip("为这次提交添加或编辑书签与笔记（Ctrl+D）"));
        editNote.setOnAction(event -> {
            if (current != null) {
                onEditBookmark.accept(current);
            }
        });
        actionBar.getStyleClass().add("gv-summary-actions");
        actionBar.getChildren().addAll(viewDiff, editNote);
        actionBar.setAlignment(Pos.CENTER_LEFT);

        cardContent.getStyleClass().add("gv-summary-content");
        cardContent.getChildren().addAll(placeholder, subjectLabel, metaBox, overviewBar, bodyBox, actionBar);
        VBox.setVgrow(cardContent, Priority.ALWAYS);
        getChildren().addAll(cardHeader, cardContent);
    }

    /** 同步当前仓库的提交人配色映射，使摘要区作者胶囊与列表/时间线保持同色。 */
    void setAuthorColors(AuthorColors colors) {
        this.authorColors = Objects.requireNonNull(colors, "colors");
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
        resetCopyFeedback();
        this.repoRoot = Objects.requireNonNull(repoRoot, "repoRoot");
        this.current = commit;
        this.visibleHashes = Set.copyOf(visibleHashes);

        subjectLabel.getStyleClass().remove("muted");
        if (commit.subject().isEmpty()) {
            subjectLabel.setText("（无提交说明）");
            subjectLabel.getStyleClass().add("muted");
        } else {
            subjectLabel.setText(commit.subject());
        }
        subjectLabel.setTooltip(UiSupport.tooltip(commit.subject()));

        List<Node> items = new ArrayList<>();
        HBox authorItem = new HBox(4, new Label("作者"),
                UiSupport.authorPill(UiSupport.authorText(commit), authorColors.styleClassFor(commit)));
        authorItem.setAlignment(Pos.CENTER_LEFT);
        items.add(authorItem);
        items.add(UiSupport.dot());
        items.add(label("时间", timeDisplay.getValue().formatWithOffset(commit)));
        items.add(UiSupport.dot());
        addParentItem(items, commit, visibleHashes);
        metaPane.getChildren().setAll(items);
        overviewLabel.setText(commit.statsReady()
                ? "变更 " + commit.filesChanged() + " 个文件 · +" + commit.additions() + " −" + commit.deletions()
                : "文件变更：后台统计中…");
        hashLabel.setText(commit.hash());

        loadBodyAsync(repoRoot, commit);
        showContent(true);
    }

    /** 离开 P3 或换仓库时取消后台读取并释放引用。 */
    public void clear() {
        bodyLoadSlot.cancel();
        resetCopyFeedback();
        repoRoot = null;
        current = null;
        visibleHashes = Set.of();
        subjectLabel.setText("");
        metaPane.getChildren().clear();
        overviewLabel.setText("");
        hashLabel.setText("");
        bodyBox.getChildren().clear();
        setBodyShown(false);
        showContent(false);
    }

    /** 切换提交或离开时停掉计时器并复位按钮，避免文案卡在"已复制"（二轮复审收口）。 */
    private void resetCopyFeedback() {
        copyFeedbackTimer.stop();
        copyButton.setText("复制");
    }

    private void loadBodyAsync(Path root, CommitRecord commit) {
        Label loading = new Label("正在读取提交说明…");
        loading.getStyleClass().add("muted");
        bodyBox.getChildren().setAll(loading);
        setBodyShown(true);

        String targetHash = commit.hash();
        bodyLoadSlot.start(
                token -> diffService.readCommitBody(root, targetHash, token),
                body -> renderBody(body),
                error -> {
                    bodyBox.getChildren().setAll(UiSupport.inlineErrorNodes(
                            "未能读取完整提交说明：", BODY_READ_FALLBACK, error));
                    setBodyShown(true);
                });
    }

    private void renderBody(String body) {
        if (body == null || body.isBlank()) {
            bodyBox.getChildren().clear();
            setBodyShown(false);
            return;
        }
        Label label = new Label(preview(body, BODY_MAX_LINES));
        label.getStyleClass().add("gv-summary-body");
        label.setWrapText(true);
        bodyBox.getChildren().setAll(label);
        setBodyShown(true);
    }

    /** 无正文时不占位：否则会留下正文框的分隔线与上下内边距（§2.2.2 ⑥）。 */
    private void setBodyShown(boolean shown) {
        bodyBox.setVisible(shown);
        bodyBox.setManaged(shown);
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
        title.setTooltip(UiSupport.tooltip(PARENT_HELP));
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
            String shortHash = UiSupport.shortHash(hash);
            if (visibleHashes.contains(hash)) {
                Hyperlink link = new Hyperlink(shortHash);
                link.getStyleClass().addAll("mono", "gv-parent-link");
                link.setTooltip(UiSupport.tooltip("点击在列表中定位父提交 " + shortHash));
                link.setOnAction(event -> onParentSelected.accept(hash));
                items.add(link);
            } else {
                Label missing = new Label(shortHash);
                missing.getStyleClass().addAll("mono", "muted");
                missing.setTooltip(UiSupport.tooltip(FILTERED_OUT_PARENT_HELP));
                missing.setOnMouseClicked(event -> statusHint.accept(
                        "父提交 " + shortHash + " 不在当前筛选结果中，清除筛选后可查看"));
                items.add(missing);
            }
        }
    }

    private void showContent(boolean shown) {
        // bodyBox 的可见性由正文读取结果单独控制；这里只切换摘要区整体
        for (Node node : List.of(placeholder, subjectLabel, metaBox, overviewBar, actionBar)) {
            node.setVisible(shown);
            node.setManaged(shown);
        }
        placeholder.setVisible(!shown);
        placeholder.setManaged(!shown);
    }

    private static Label label(String title, String value) {
        return new Label(title + " " + value);
    }
}
