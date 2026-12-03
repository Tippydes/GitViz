package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.AppSettings;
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

    private static final String ENCODING_BANNER_TEXT = "文件可能不是 UTF-8 编码，部分字符可能显示异常";
    private static final String BINARY_NOTICE = "二进制文件，不显示文本差异";

    /**
     * 差异字号的"未注入"哨兵值。未注入时不向差异行写内联字号，让 {@code gitviz.css} 的
     * {@code em} 规则继续跟随界面字号（#18）缩放；#19 显式注入后才切换成固定像素。
     */
    static final int DIFF_FONT_SIZE_UNSET = -1;

    private final DiffService diffService;

    // 差异区控件
    private final Label diffPathLabel = new Label();
    private final CheckBox ignoreWhitespaceCheck = new CheckBox("忽略空白");
    private final Label contextLinesLabel = new Label("上下文");
    private final ComboBox<Integer> contextLinesBox = new ComboBox<>();
    private final HBox mergeDiffBanner = createBanner("merge-diff-notice");
    private final Label mergeDiffBannerLabel = new Label();
    private final HBox encodingBanner = createBanner("diff-encoding-notice");
    private final Label encodingBannerLabel = new Label();
    private final StackPane diffContentStack = new StackPane();
    private final ListView<DiffLine> diffListView = new ListView<>();
    private final VBox diffStatusBox = new VBox(10);

    private final LoadSlot<FileDiff> diffLoadSlot;

    /** 选项改动后请求重读当前文件，由父视图用列表选中项响应。 */
    private final Runnable onOptionsChangedRequest;

    /** 设置页注入的默认值（§3.4.2），离开 P5 时回到它；未注入前是设计默认值。 */
    private DiffOptions defaultOptions = DiffOptions.DEFAULTS;
    /** 本次浏览的差异选项，改动不改写设置（§2.2.4 ⑤）。 */
    private DiffOptions diffOptions = DiffOptions.DEFAULTS;
    /** 大差异折叠阈值；#19 之后来自设置（§3.4.2）。 */
    private int largeDiffThreshold = DiffFold.DEFAULT_THRESHOLD_LINES;
    /** 差异字号；未注入时为 {@link #DIFF_FONT_SIZE_UNSET}，此时沿用 CSS 的 em 缩放（§3.4.2）。 */
    private int diffFontSize = DIFF_FONT_SIZE_UNSET;
    /** 界面字号；差异字号以它为基准换算成实际像素（#19、§2.2.7 ③）。 */
    private int uiFontSize = AppSettings.DEFAULT_FONT_SIZE;
    /** 正在把控件同步回默认值时，忽略控件监听器，避免误触发重新读取。 */
    private boolean syncingDiffOptions;
    /** 是否正在浏览某次提交的差异；浏览期间注入默认选项不立即改动当前选项（见 {@link #setDefaultOptions}）。 */
    private boolean browsing;
    private FileDiff currentDiff;

    DiffPane(DiffService diffService, Executor backgroundExecutor, Runnable onOptionsChangedRequest) {
        // 原 CommitDetailView.createDiffPane() 用 new VBox(8, ...) 构造，.detail-card-pane 未定义 -fx-spacing，
        // 子面板必须显式带上 8px 间距，否则路径栏、横幅与内容区的垂直间距会丢失（AC 3）。
        super(8);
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

        configureBanner(mergeDiffBanner, mergeDiffBannerLabel);
        configureBanner(encodingBanner, encodingBannerLabel);

        diffListView.setCellFactory(list -> new DiffLineCell(UiSupport::tooltip, this::effectiveFontSize));
        diffListView.getStyleClass().add("diff-lines-list");

        diffStatusBox.setAlignment(Pos.CENTER);
        diffStatusBox.getStyleClass().add("diff-status-box");

        diffContentStack.getChildren().addAll(diffListView, diffStatusBox);
        VBox.setVgrow(diffContentStack, Priority.ALWAYS);

        getChildren().addAll(pathBar, mergeDiffBanner, encodingBanner, diffContentStack);
    }

    /** 两处横幅的统一样式配置与初始隐藏（§2.2.4 ④）。 */
    private static HBox createBanner(String styleClass) {
        HBox banner = new HBox(6);
        banner.getStyleClass().add(styleClass);
        return banner;
    }

    private static void configureBanner(HBox banner, Label label) {
        label.setWrapText(true);
        banner.getChildren().add(label);
        banner.setAlignment(Pos.CENTER_LEFT);
        UiSupport.setShown(banner, false);
    }

    private static void showBanner(HBox banner, Label label, String text) {
        label.setText(text);
        UiSupport.setShown(banner, true);
    }

    private static void hideBanner(HBox banner, Label label) {
        label.setText("");
        UiSupport.setShown(banner, false);
    }

    /** 合并提交提示条：相对第一父提交的差异。 */
    void showMergeBanner(String firstParentShort) {
        showBanner(mergeDiffBanner, mergeDiffBannerLabel,
                "合并提交：以下显示相对第一父提交（" + firstParentShort + "）的差异");
    }

    /** 非合并提交时收起横幅。 */
    void hideMergeBanner() {
        hideBanner(mergeDiffBanner, mergeDiffBannerLabel);
    }

    /** 切换提交时取消未完成的差异读取，避免过期回调覆盖新提交的内容。 */
    void cancelLoad() {
        diffLoadSlot.cancel();
    }

    /** 离开 P5 或切换仓库：取消读取、复位选项、清空状态。 */
    void clear() {
        diffLoadSlot.cancel();
        browsing = false;
        diffPathLabel.setText("");
        diffPathLabel.setTooltip(null);
        hideBanner(mergeDiffBanner, mergeDiffBannerLabel);
        hideBanner(encodingBanner, encodingBannerLabel);
        resetDiffOptions();
        currentDiff = null;
        diffListView.getItems().clear();
        diffStatusBox.getChildren().clear();
    }

    /** 无变更文件、过滤无匹配等不经过 {@link #loadDiffFor} 的路径统一走这里。 */
    void resetDiffArea(String pathText, String message) {
        // 仍停留在 P5 查看提交，只是没有文件可显示：同样算"浏览中"，
        // 否则此时注入默认选项会把用户刚拨动的控件重置掉。
        browsing = true;
        diffPathLabel.setText(pathText);
        diffPathLabel.setTooltip(null);
        hideBanner(encodingBanner, encodingBannerLabel);
        currentDiff = null;
        showDiffMessage(message);
    }

    /** 读取指定文件在当前提交下的差异。 */
    void loadDiffFor(RepositorySession session, String targetHash, FileChange change) {
        diffLoadSlot.cancel();
        currentDiff = null;
        if (session == null || targetHash == null) {
            browsing = false;
            return;
        }
        browsing = true;
        String fullPath = FileChangeFormat.fullDisplay(change);
        diffPathLabel.setText(fullPath);
        diffPathLabel.setTooltip(UiSupport.tooltip(fullPath));

        if (change.binary()) {
            showBinaryNotice();
            return;
        }

        ProgressIndicator spinner = new ProgressIndicator();
        spinner.setMaxSize(36, 36);
        Label loadingLabel = new Label("正在读取文件差异…");
        loadingLabel.getStyleClass().add("muted");
        showDiffStatusNodes(spinner, loadingLabel);
        // 新的一次读取开始后，上一条文件的编码提示不再适用
        hideBanner(encodingBanner, encodingBannerLabel);

        // 在 JavaFX 应用线程先取出不可变的值，避免后台线程访问可变字段
        Path repoRoot = session.repoRoot();
        DiffOptions options = diffOptions;
        diffLoadSlot.start(
                token -> diffService.readFileDiff(repoRoot, targetHash, change, options, token),
                this::renderFileDiff,
                error -> showDiffStatusNodes(UiSupport.inlineErrorNodes("未能读取文件差异：",
                        DIFF_READ_FALLBACK_MESSAGE, error)));
    }

    /**
     * #19 注入入口：设置页的默认差异选项（§3.4.2）。
     *
     * <p>只记录默认值，{@link #clear()} 时用它复位；若当前没有在浏览某次提交（例如设置页改了默认值
     * 但还没打开过差异），同时把控件与当前选项同步成新默认值。正在浏览时不改动当前选项，
     * 否则工具栏显示的选项会与已经渲染出来的差异内容不一致。
     */
    void setDefaultOptions(DiffOptions options) {
        defaultOptions = Objects.requireNonNull(options, "options");
        if (!browsing) {
            diffOptions = defaultOptions;
            syncControlsFromOptions();
        }
    }

    /** #19 注入入口：折叠阈值，取值 1000～50000（§3.4.2，见 {@link AppSettings}）。只影响之后读取的差异。 */
    void setLargeDiffThreshold(int lines) {
        if (lines < AppSettings.MIN_LARGE_DIFF || lines > AppSettings.MAX_LARGE_DIFF) {
            throw new IllegalArgumentException("大差异折叠阈值必须在 " + AppSettings.MIN_LARGE_DIFF + "～"
                    + AppSettings.MAX_LARGE_DIFF + " 之间: " + lines);
        }
        largeDiffThreshold = lines;
    }

    /**
     * #19 注入入口：差异字号，取值 10～24（§3.4.2，见 {@link AppSettings}）。
     *
     * <p>这是"界面字号为默认值（14）时的字号"，实际像素由 {@link #effectiveFontSize()} 按界面字号换算，
     * 因此界面字号放大时差异区一起放大，两个设置都有效（§2.2.7 ③）。
     *
     * <p>字号由 {@link DiffLineCell} 写到行标签的内联样式上（{@code gitviz.css} 的子节点字号规则会盖住
     * 列表继承的字号）。未调用本方法时不写内联样式，差异行跟随 CSS 的 {@code em} 规则随界面字号缩放。
     */
    void setDiffFontSize(int size) {
        if (size < AppSettings.MIN_DIFF_FONT_SIZE || size > AppSettings.MAX_DIFF_FONT_SIZE) {
            throw new IllegalArgumentException("差异区字号必须在 " + AppSettings.MIN_DIFF_FONT_SIZE + "～"
                    + AppSettings.MAX_DIFF_FONT_SIZE + " 之间: " + size);
        }
        if (diffFontSize != size) {
            diffFontSize = size;
            diffListView.refresh();
        }
    }

    /** #19 注入入口：界面字号，12～20。差异字号以它为基准换算成实际像素（§2.2.7 ③）。 */
    void setUiFontSize(int size) {
        if (size < AppSettings.MIN_FONT_SIZE || size > AppSettings.MAX_FONT_SIZE) {
            throw new IllegalArgumentException("界面字号必须在 " + AppSettings.MIN_FONT_SIZE + "～"
                    + AppSettings.MAX_FONT_SIZE + " 之间: " + size);
        }
        if (uiFontSize != size) {
            uiFontSize = size;
            diffListView.refresh();
        }
    }

    /**
     * 差异行实际渲染的字号：{@link #DIFF_FONT_SIZE_UNSET} 表示还没注入设置，交回 CSS 的 em 规则；
     * 否则按界面字号等比换算（默认 13 / 14 时正好是 13，与 CSS 的 0.929em 一致）。
     */
    private int effectiveFontSize() {
        if (diffFontSize == DIFF_FONT_SIZE_UNSET) {
            return DIFF_FONT_SIZE_UNSET;
        }
        return AppSettings.effectiveDiffFontSize(diffFontSize, uiFontSize);
    }

    private HBox createDiffOptionsBar() {
        ignoreWhitespaceCheck.setSelected(defaultOptions.ignoreWhitespace());
        ignoreWhitespaceCheck.getStyleClass().add("diff-option");
        ignoreWhitespaceCheck.setTooltip(UiSupport.tooltip("对应 git 的 -w：忽略空格和缩进的变化，只看实际内容改动"));
        ignoreWhitespaceCheck.selectedProperty().addListener((obs, prev, curr) -> onDiffOptionsChanged());

        contextLinesLabel.getStyleClass().add("diff-option-label");
        contextLinesLabel.setTooltip(UiSupport.tooltip("差异块上下各显示几行未改动的内容"));
        for (int lines = DiffOptions.MIN_CONTEXT_LINES; lines <= DiffOptions.MAX_CONTEXT_LINES; lines++) {
            contextLinesBox.getItems().add(lines);
        }
        contextLinesBox.setValue(defaultOptions.contextLines());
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
            showBinaryNotice();
            return;
        }
        if (diff.nonUtf8()) {
            showBanner(encodingBanner, encodingBannerLabel, ENCODING_BANNER_TEXT);
        } else {
            hideBanner(encodingBanner, encodingBannerLabel);
        }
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
        UiSupport.setShown(diffListView, true);
        UiSupport.setShown(diffStatusBox, false);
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
                lines == null ? defaultOptions.contextLines() : lines);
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

    /** 离开 P5 时把选项恢复成设置里的初始值（未注入时为设计默认值）。 */
    private void resetDiffOptions() {
        diffOptions = defaultOptions;
        syncControlsFromOptions();
    }

    /** 二进制文件不渲染文本差异；上一条文件的编码提示同时失效。 */
    private void showBinaryNotice() {
        hideBanner(encodingBanner, encodingBannerLabel);
        showDiffMessage(BINARY_NOTICE);
    }

    private void showDiffMessage(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("muted");
        label.setWrapText(true);
        showDiffStatusNodes(label);
    }

    private void showDiffStatusNodes(Node... nodes) {
        diffListView.getItems().clear();
        UiSupport.setShown(diffListView, false);
        diffStatusBox.getChildren().setAll(nodes);
        UiSupport.setShown(diffStatusBox, true);
    }
}
