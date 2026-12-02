package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.DiffLine;
import edu.pbl.gitviz.model.DiffOptions;
import edu.pbl.gitviz.model.FileChange;
import edu.pbl.gitviz.model.FileDiff;
import edu.pbl.gitviz.service.DiffFold;
import edu.pbl.gitviz.service.DiffService;
import edu.pbl.gitviz.service.FileChangeFormat;
import edu.pbl.gitviz.service.RepositorySession;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * P5 差异子面板（§2.2.4 ④⑤）：路径栏、差异选项栏、提示横幅、差异内容区与按需异步读取。
 *
 * <p>由 {@link CommitDetailView} 通过包内方法协调：外部只传入当前会话/提交与选中的文件，
 * 子面板内部持有差异区状态。选项改动时通过 {@link #onOptionsChangedRequest} 回调让父视图
 * 重读当前选中文件；#19 之后默认选项、折叠阈值与字号只需注入本类，不必再改父视图。
 */
final class DiffPane extends VBox {

    private static final String DIFF_READ_FALLBACK_MESSAGE =
            "读取文件差异时发生了意外错误。请点击其他文件或按 F5 刷新仓库；若仍无法解决，可展开下方技术详情协助排查。";

    private final DiffService diffService;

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

    private final LoadSlot<FileDiff> diffLoadSlot;

    /** 选项改动后请求重读当前文件，由父视图用列表选中项响应。 */
    private final Runnable onOptionsChangedRequest;

    /** 本次浏览的差异选项。离开 P5 时复位成默认值，不改写设置（§2.2.4 ⑤）。 */
    private DiffOptions diffOptions = DiffOptions.DEFAULTS;
    /** 大差异折叠阈值；#19 之后来自设置（§3.4.2）。 */
    private int largeDiffThreshold = DiffFold.DEFAULT_THRESHOLD_LINES;
    /** 正在把控件同步回默认值时，忽略控件监听器，避免误触发重新读取。 */
    private boolean syncingDiffOptions;
    private FileDiff currentDiff;

    private RepositorySession session;
    private String targetHash;

    DiffPane(DiffService diffService, Executor backgroundExecutor, Runnable onOptionsChangedRequest) {
        this.diffService = Objects.requireNonNull(diffService, "diffService");
        Objects.requireNonNull(backgroundExecutor, "backgroundExecutor");
        this.onOptionsChangedRequest = Objects.requireNonNull(onOptionsChangedRequest, "onOptionsChangedRequest");
        this.diffLoadSlot = new LoadSlot<>(backgroundExecutor);

        getStyleClass().add("detail-card-pane");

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

        diffListView.setCellFactory(list -> new DiffLineCell(UiSupport::tooltip));
        diffListView.getStyleClass().add("diff-lines-list");

        diffStatusBox.setAlignment(Pos.CENTER);
        diffStatusBox.getStyleClass().add("diff-status-box");

        diffContentStack.getChildren().addAll(diffListView, diffStatusBox);
        VBox.setVgrow(diffContentStack, Priority.ALWAYS);

        getChildren().addAll(pathBar, mergeDiffBanner, encodingBanner, diffContentStack);
    }

    /** 合并提交提示条：相对第一父提交的差异。 */
    void showMergeBanner(String firstParentShort) {
        mergeDiffBannerLabel.setText("合并提交：以下显示相对第一父提交（" + firstParentShort + "）的差异");
        setShown(mergeDiffBanner, true);
    }

    /** 切换提交时取消未完成的差异读取，避免过期回调覆盖新提交的内容。 */
    void cancelLoad() {
        diffLoadSlot.cancel();
    }

    /** 离开 P5 或切换仓库：取消读取、复位选项、清空状态。 */
    void clear() {
        diffLoadSlot.cancel();
        session = null;
        targetHash = null;
        diffPathLabel.setText("");
        diffPathLabel.setTooltip(null);
        hideMergeBanner();
        hideEncodingBanner();
        resetDiffOptions();
        currentDiff = null;
        diffListView.getItems().clear();
        diffStatusBox.getChildren().clear();
    }

    /** 无变更文件、过滤无匹配等不经过 {@link #loadDiffFor} 的路径统一走这里。 */
    void resetDiffArea(String pathText, String message) {
        diffPathLabel.setText(pathText);
        diffPathLabel.setTooltip(null);
        hideEncodingBanner();
        currentDiff = null;
        showDiffMessage(message);
    }

    /** 读取指定文件在当前提交下的差异。 */
    void loadDiffFor(RepositorySession session, String targetHash, FileChange change) {
        diffLoadSlot.cancel();
        currentDiff = null;
        this.session = session;
        this.targetHash = targetHash;
        if (session == null || targetHash == null) {
            return;
        }
        String fullPath = FileChangeFormat.fullDisplay(change);
        diffPathLabel.setText(fullPath);
        diffPathLabel.setTooltip(UiSupport.tooltip(fullPath));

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
        DiffOptions options = diffOptions;
        diffLoadSlot.start(
                token -> diffService.readFileDiff(repoRoot, targetHash, change, options, token),
                this::renderFileDiff,
                error -> showDiffStatusNodes(UiSupport.inlineErrorNodes("未能读取文件差异：",
                        DIFF_READ_FALLBACK_MESSAGE, error)));
    }

    /** 选项改变后供父视图重读当前选中文件；选项状态留在子面板内。 */
    DiffOptions options() {
        return diffOptions;
    }

    /** #19 注入入口：设置页初始值到来前，仅影响本次浏览，不写盘。 */
    void setOptions(DiffOptions options) {
        diffOptions = Objects.requireNonNull(options, "options");
        syncControlsFromOptions();
    }

    /** #19 注入入口：折叠阈值。 */
    void setLargeDiffThreshold(int lines) {
        largeDiffThreshold = lines;
    }

    private HBox createDiffOptionsBar() {
        ignoreWhitespaceCheck.setSelected(DiffOptions.DEFAULTS.ignoreWhitespace());
        ignoreWhitespaceCheck.getStyleClass().add("diff-option");
        ignoreWhitespaceCheck.setTooltip(UiSupport.tooltip("对应 git 的 -w：忽略空格和缩进的变化，只看实际内容改动"));
        ignoreWhitespaceCheck.selectedProperty().addListener((obs, prev, curr) -> onDiffOptionsChanged());

        contextLinesLabel.getStyleClass().add("diff-option-label");
        contextLinesLabel.setTooltip(UiSupport.tooltip("差异块上下各显示几行未改动的内容"));
        for (int lines = DiffOptions.MIN_CONTEXT_LINES; lines <= DiffOptions.MAX_CONTEXT_LINES; lines++) {
            contextLinesBox.getItems().add(lines);
        }
        contextLinesBox.setValue(DiffOptions.DEFAULTS.contextLines());
        contextLinesBox.setVisibleRowCount(11);
        contextLinesBox.getStyleClass().add("diff-context-combo");
        contextLinesBox.setTooltip(UiSupport.tooltip("上下文行数（0～10），只影响本次浏览"));
        contextLinesBox.valueProperty().addListener((obs, prev, curr) -> onDiffOptionsChanged());

        HBox bar = new HBox(6, ignoreWhitespaceCheck, contextLinesLabel, contextLinesBox);
        bar.setAlignment(Pos.CENTER_RIGHT);
        return bar;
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
        expand.setTooltip(UiSupport.tooltip("展开后按逐行列表显示；大文件展开后滚动仍然流畅"));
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

    /** 选项改变后只对本次浏览生效：更新选项状态，再请父视图重读当前文件。 */
    private void onDiffOptionsChanged() {
        if (syncingDiffOptions) {
            return;
        }
        diffOptions = readOptionsFromControls();
        onOptionsChangedRequest.run();
    }

    private DiffOptions readOptionsFromControls() {
        Integer lines = contextLinesBox.getValue();
        return new DiffOptions(ignoreWhitespaceCheck.isSelected(),
                lines == null ? DiffOptions.DEFAULTS.contextLines() : lines);
    }

    private void syncControlsFromOptions() {
        syncingDiffOptions = true;
        try {
            ignoreWhitespaceCheck.setSelected(diffOptions.ignoreWhitespace());
            contextLinesBox.setValue(diffOptions.contextLines());
        } finally {
            syncingDiffOptions = false;
        }
    }

    /** 离开 P5 时把选项恢复成设置里的初始值（目前是默认值）。 */
    private void resetDiffOptions() {
        diffOptions = DiffOptions.DEFAULTS;
        syncControlsFromOptions();
    }

    private void setEncodingBanner(boolean shown) {
        encodingBannerLabel.setText("文件可能不是 UTF-8 编码，部分字符可能显示异常");
        setShown(encodingBanner, shown);
    }

    private void hideEncodingBanner() {
        encodingBannerLabel.setText("");
        setShown(encodingBanner, false);
    }

    void hideMergeBanner() {
        mergeDiffBannerLabel.setText("");
        setShown(mergeDiffBanner, false);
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

    private static void setShown(Node node, boolean shown) {
        node.setVisible(shown);
        node.setManaged(shown);
    }
}
