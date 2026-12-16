package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.PersistenceNotice;
import edu.pbl.gitviz.service.RecentRepos;
import edu.pbl.gitviz.service.git.GitVersion;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Dragboard;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Line;
import javafx.scene.shape.SVGPath;
import javafx.util.Duration;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * P1 欢迎页（§2.2.1）：右上角的 Git 环境状态胶囊，左侧三种等价打开方式（拖入文件夹、"选择文件夹…"、
 * 路径输入），右侧最近打开的仓库列表，以及底部版本与数据目录。
 */
public final class WelcomeView extends BorderPane {

    private static final String DROP_HINT = "请拖入文件夹";

    /** 内容区最大宽度：宽窗口下居中成一块，而不是被拉成横跨整屏的稀疏两栏（spec 6.3）。 */
    private static final double CONTENT_MAX_WIDTH = 760;

    private final TextField pathField = new TextField();
    private final Label dropHint = new Label();
    private final Label gitPill = new Label();
    private final Tooltip gitTooltip = new Tooltip();
    private final VBox noticeBox = new VBox(8);
    private final RecentReposView recentRepos;
    private final Runnable onOpenSettings;
    private final Runnable onOpenGitSettings;

    /**
     * @param onOpen              打开仓库（三种方式共用）
     * @param onChooseFolder      弹出系统目录选择器
     * @param recentActions       最近仓库列表上的操作（打开、置顶、重命名、重新定位）
     * @param dataDirectory       数据目录，显示在页面底部
     * @param onOpenDataDirectory 点击数据目录时执行（由调用方放到后台线程）
     * @param recentListing       按过滤词取最近仓库列表；规则由服务层计算
     * @param onOpenSettings      打开 P8 的"常规"分组（"设置"按钮与 Ctrl+,）
     * @param onOpenGitSettings   打开 P8 的"Git 环境"分组（状态胶囊点击，§2.2.1 ①）
     */
    public WelcomeView(Consumer<String> onOpen, Runnable onChooseFolder,
                       RecentRepoActions recentActions, Path dataDirectory,
                       Runnable onOpenDataDirectory, Function<String, RecentRepos.Listing> recentListing,
                       Runnable onOpenSettings, Runnable onOpenGitSettings) {
        Objects.requireNonNull(onOpen, "onOpen");
        Objects.requireNonNull(onChooseFolder, "onChooseFolder");
        Objects.requireNonNull(dataDirectory, "dataDirectory");
        Objects.requireNonNull(onOpenDataDirectory, "onOpenDataDirectory");
        this.onOpenSettings = Objects.requireNonNull(onOpenSettings, "onOpenSettings");
        this.onOpenGitSettings = Objects.requireNonNull(onOpenGitSettings, "onOpenGitSettings");
        getStyleClass().add("gv-welcome-view");
        this.recentRepos = new RecentReposView(Objects.requireNonNull(recentActions, "recentActions"), recentListing);

        setTop(centered(createHeader(), false));
        noticeBox.setVisible(false);
        noticeBox.setManaged(false);
        VBox content = createContent(onOpen, onChooseFolder);
        VBox.setVgrow(content, Priority.ALWAYS);
        VBox centerBox = new VBox(16, noticeBox, content);
        HBox center = centered(centerBox, true);
        BorderPane.setMargin(center, new Insets(16, 0, 0, 0));
        setCenter(center);
        setBottom(centered(createFooter(dataDirectory, onOpenDataDirectory), false));
        setGitChecking();
    }

    /**
     * 把一块内容放进居中的横向容器并限制最大宽度。
     *
     * @param fillHeight 中间区域要撑满可用高度，否则最近仓库列表不会随窗口变高；页眉与页脚保持首选高度
     */
    private static HBox centered(Region content, boolean fillHeight) {
        content.setMaxWidth(CONTENT_MAX_WIDTH);
        if (fillHeight) {
            content.setMaxHeight(Double.MAX_VALUE);
        }
        HBox holder = new HBox(content);
        holder.setAlignment(Pos.TOP_CENTER);
        HBox.setHgrow(content, Priority.ALWAYS);
        return holder;
    }

    /** 显示持久化异常恢复、高版本只读或只读模式提醒（不弹窗，提供"打开数据目录"）。 */
    public void setPersistenceNotices(List<PersistenceNotice> notices, Runnable onOpenDataDirectory,
                                      Consumer<PersistenceNotice> onDismissNotice) {
        Objects.requireNonNull(notices, "notices");
        Objects.requireNonNull(onOpenDataDirectory, "onOpenDataDirectory");
        Objects.requireNonNull(onDismissNotice, "onDismissNotice");
        noticeBox.getChildren().clear();
        boolean hasNotices = !notices.isEmpty();
        noticeBox.setVisible(hasNotices);
        noticeBox.setManaged(hasNotices);
        for (PersistenceNotice notice : notices) {
            noticeBox.getChildren().add(createNoticeBanner(notice, onOpenDataDirectory, onDismissNotice));
        }
    }

    private HBox createNoticeBanner(PersistenceNotice notice, Runnable onOpenDataDirectory,
                                    Consumer<PersistenceNotice> onDismissNotice) {
        Label summary = new Label(notice.summary());
        summary.getStyleClass().add("notice-summary");
        summary.setWrapText(true);

        VBox textColumn = new VBox(2, summary);
        if (!notice.detail().isBlank()) {
            Label detail = new Label(notice.detail());
            detail.getStyleClass().add("notice-detail");
            detail.setWrapText(true);
            textColumn.getChildren().add(detail);
        }
        HBox.setHgrow(textColumn, Priority.ALWAYS);

        HBox actions = new HBox(8);
        actions.setAlignment(Pos.CENTER_RIGHT);
        if (notice.offerOpenDataDirectory()) {
            Hyperlink openDir = new Hyperlink("打开数据目录");
            openDir.getStyleClass().add("footer-link");
            openDir.setOnAction(event -> onOpenDataDirectory.run());
            actions.getChildren().add(openDir);
        }
        if (!notice.persistent()) {
            Button dismiss = new Button("知道了");
            dismiss.getStyleClass().add("notice-dismiss");
            dismiss.setOnAction(event -> onDismissNotice.accept(notice));
            actions.getChildren().add(dismiss);
        }

        HBox banner = new HBox(12, textColumn, actions);
        banner.setAlignment(Pos.CENTER_LEFT);
        banner.getStyleClass().addAll("notice-banner",
                notice.isWarning() ? "notice-banner-warning" : "notice-banner-info");
        if (notice.technicalDetails() != null && !notice.technicalDetails().isBlank()) {
            Tooltip.install(banner, new Tooltip(notice.technicalDetails()));
        }
        return banner;
    }

    public void focusPathField() {
        Platform.runLater(pathField::requestFocus);
    }

    public void setPathText(String text) {
        pathField.setText(text == null ? "" : text);
    }

    /** 按当前过滤词刷新右侧列表；回到 P1 或打开仓库成功后调用。 */
    public void refreshRecent() {
        recentRepos.refresh();
    }

    /** 更新“路径已失效”的记录集合（服务层在后台检查好，界面渲染时只读它）。 */
    public void setMissingRepos(Set<String> repoIds) {
        recentRepos.setMissingRepos(repoIds);
    }

    /** 状态胶囊：检测中（灰）。 */
    public void setGitChecking() {
        setPill("正在检测 Git…", "pill-checking", null, false);
    }

    /** 状态胶囊：已就绪（绿，附版本号）。 */
    public void setGitReady(GitVersion version) {
        setPill("Git " + version + " 已就绪", "pill-ready", "Git 可以正常使用。", false);
    }

    /** 状态胶囊：未检测到 Git（红）。 */
    public void setGitMissing() {
        setPill("未检测到 Git", "pill-missing",
                "读取提交历史需要 Git。\n"
                        + "请从 https://git-scm.com/downloads 下载并安装 Git，"
                        + "安装时保持默认的“将 Git 加入 PATH”选项，然后重新打开本程序。\n"
                        + "也可以点击这里，在设置中指定 git 的位置。", true);
    }

    /** 状态胶囊：版本过低（橙）。 */
    public void setGitTooOld(GitVersion version) {
        setPill("Git " + version + " 版本过低（需要 2.31）", "pill-too-old",
                "当前 Git 版本是 " + version + "，程序需要 2.31 或更高版本。\n"
                        + "旧版本缺少读取合并提交所需的选项，读出的历史会不完整。\n"
                        + "请从 https://git-scm.com/downloads 升级 Git，或点击这里在设置中指定另一个 git。", true);
    }

    private Pane createHeader() {
        StackPane brandMark = createBrandMark();

        Label title = new Label("Git 提交历史可视化与仓库分析工具");
        title.getStyleClass().add("gv-welcome-title");
        Label subtitle = new Label("选择一个本地 Git 仓库，全程只读地查看提交历史与贡献统计");
        subtitle.getStyleClass().add("welcome-subtitle");

        gitPill.getStyleClass().add("git-pill");
        gitTooltip.setShowDelay(Duration.millis(300));
        gitTooltip.setWrapText(true);
        gitTooltip.setMaxWidth(380);

        Pane spacer = new Pane();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button settingsButton = new Button("⚙ 设置");
        settingsButton.setTooltip(new Tooltip("打开设置（Ctrl+,）"));
        settingsButton.setOnAction(event -> onOpenSettings.run());

        HBox header = new HBox(12, brandMark, new VBox(4, title, subtitle), spacer, settingsButton, gitPill);
        header.setAlignment(Pos.CENTER_LEFT);
        return header;
    }

    /** 品牌徽章（对齐 Gitviz Ui Design.svg 欢迎页节点图标，全部走 CSS 语义令牌）。 */
    private static StackPane createBrandMark() {
        Pane glyph = new Pane();
        glyph.setMinSize(26, 26);
        glyph.setPrefSize(26, 26);
        glyph.setMaxSize(26, 26);

        Line trunk = new Line(7, 8, 7, 18);
        trunk.getStyleClass().add("gv-brand-line");
        SVGPath branch = new SVGPath();
        branch.setContent("M 7 8 C 7 13, 19 13, 19 13");
        branch.getStyleClass().add("gv-brand-branch");
        Circle topNode = new Circle(7, 6, 3);
        topNode.getStyleClass().add("gv-brand-node");
        Circle bottomNode = new Circle(7, 20, 3);
        bottomNode.getStyleClass().add("gv-brand-node");
        Circle branchNode = new Circle(19, 13, 3);
        branchNode.getStyleClass().add("gv-brand-node-accent");
        glyph.getChildren().addAll(trunk, branch, topNode, bottomNode, branchNode);

        StackPane mark = new StackPane(glyph);
        mark.getStyleClass().add("gv-brand-mark");
        return mark;
    }

    /** 对齐设计稿 P1 纵向堆叠布局：上方打开卡片、下方最近仓库卡片，居中 760px 下路径与列表都有充裕宽度。 */
    private VBox createContent(Consumer<String> onOpen, Runnable onChooseFolder) {
        VBox dropZone = createDropZone(onOpen, onChooseFolder);

        Label pathLabel = new Label("仓库路径");
        pathLabel.getStyleClass().add("field-label");
        pathField.setPromptText("输入或粘贴仓库路径，例如 D:\\pbl\\git-visualizer");
        pathField.getStyleClass().add("mono");
        HBox.setHgrow(pathField, Priority.ALWAYS);

        Button openButton = new Button("打开");
        openButton.getStyleClass().add("gv-primary-button");
        // 路径框为空时"打开"不可用
        openButton.disableProperty().bind(Bindings.createBooleanBinding(
                () -> pathField.getText() == null || pathField.getText().isBlank(), pathField.textProperty()));
        // 回车（TextField 的 onAction）和"打开"按钮走同一个入口；不用 defaultButton，避免同一次回车触发两次
        Runnable submit = () -> {
            if (!pathField.getText().isBlank()) {
                onOpen.accept(pathField.getText());
            }
        };
        pathField.setOnAction(event -> submit.run());
        openButton.setOnAction(event -> submit.run());

        HBox inputRow = new HBox(8, pathField, openButton);
        inputRow.setAlignment(Pos.CENTER_LEFT);

        Label inputHint = new Label("可以直接选择仓库根目录，也可以选择其中的任意子目录。");
        inputHint.getStyleClass().add("muted");

        VBox card = new VBox(12, dropZone, pathLabel, inputRow, inputHint);
        card.getStyleClass().add("welcome-card");
        card.setMaxWidth(Double.MAX_VALUE);

        VBox recentPanel = recentRepos;
        recentPanel.setMaxWidth(Double.MAX_VALUE);
        // 允许纵向压缩：窗口只有 640 高时由列表自己滚动，而不是把内容顶出可视区
        recentPanel.setMinHeight(0);
        VBox.setVgrow(recentPanel, Priority.ALWAYS);

        VBox layout = new VBox(16, card, recentPanel);
        layout.setAlignment(Pos.TOP_LEFT);
        layout.setMinHeight(0);
        return layout;
    }

    private VBox createDropZone(Consumer<String> onOpen, Runnable onChooseFolder) {
        Label prompt = new Label("把仓库文件夹拖到这里");
        prompt.getStyleClass().add("drop-zone-title");

        Button chooseButton = new Button("选择文件夹…");
        chooseButton.setTooltip(new Tooltip("从系统中选择仓库文件夹（Ctrl+O）"));
        chooseButton.setOnAction(event -> onChooseFolder.run());

        dropHint.getStyleClass().add("drop-zone-hint");
        dropHint.setVisible(false);
        dropHint.setManaged(false);

        VBox dropZone = new VBox(8, prompt, chooseButton, dropHint);
        dropZone.setAlignment(Pos.CENTER);
        dropZone.getStyleClass().add("gv-drop-zone");

        dropZone.setOnDragOver(event -> {
            if (event.getDragboard().hasFiles()) {
                event.acceptTransferModes(TransferMode.COPY);
            }
            event.consume();
        });
        dropZone.setOnDragEntered(event -> {
            dropZone.getStyleClass().add("is-active");
            event.consume();
        });
        dropZone.setOnDragExited(event -> {
            dropZone.getStyleClass().remove("is-active");
            event.consume();
        });
        dropZone.setOnDragDropped(event -> {
            dropZone.getStyleClass().remove("is-active");
            String folder = folderFromDrag(event.getDragboard());
            // 拖入的是文件而不是文件夹时，只在虚线框内提示，不进入打开流程
            showDropHint(folder == null);
            event.setDropCompleted(folder != null);
            event.consume();
            if (folder != null) {
                onOpen.accept(folder);
            }
        });
        // 一旦开始输入路径，之前的拖放提示就不再需要
        pathField.textProperty().addListener((observable, previous, current) -> showDropHint(false));
        return dropZone;
    }

    /** 拖放的必须恰好是文件夹；拖入文件或空白内容时返回 null。多个项目时取第一个文件夹。 */
    private static String folderFromDrag(Dragboard dragboard) {
        if (!dragboard.hasFiles()) {
            return null;
        }
        List<File> files = dragboard.getFiles();
        if (files == null || files.isEmpty()) {
            return null;
        }
        for (File file : files) {
            if (!file.isDirectory()) {
                return null;
            }
        }
        return files.get(0).getAbsolutePath();
    }

    private void showDropHint(boolean visible) {
        dropHint.setText(DROP_HINT);
        dropHint.setVisible(visible);
        dropHint.setManaged(visible);
    }

    private void setPill(String text, String stateStyleClass, String tooltip, boolean clickable) {
        gitPill.setText(text);
        gitPill.getStyleClass().removeAll("pill-checking", "pill-ready", "pill-missing", "pill-too-old");
        gitPill.getStyleClass().add(stateStyleClass);
        gitTooltip.setText(tooltip == null ? "" : tooltip);
        gitPill.setTooltip(tooltip == null ? null : gitTooltip);
        // 红色 / 橙色胶囊可以点击，直接打开设置的"Git 环境"分组（§2.2.1 ①）
        gitPill.getStyleClass().remove("pill-clickable");
        if (clickable) {
            gitPill.getStyleClass().add("pill-clickable");
            gitPill.setOnMouseClicked(event -> onOpenGitSettings.run());
        } else {
            gitPill.setOnMouseClicked(null);
        }
    }

    /** 底部：程序版本与数据目录位置（§2.2.1 ⑤）。 */
    private HBox createFooter(Path dataDirectory, Runnable onOpenDataDirectory) {
        Label version = new Label("版本 " + AppInfo.VERSION);
        version.getStyleClass().add("muted");

        Label separator = new Label("·");
        separator.getStyleClass().add("muted");

        Label dataLabel = new Label("数据目录");
        dataLabel.getStyleClass().add("muted");

        Hyperlink dataLink = new Hyperlink(dataDirectory.toString());
        dataLink.getStyleClass().add("footer-link");
        dataLink.setOnAction(event -> onOpenDataDirectory.run());

        HBox footer = new HBox(8, version, separator, dataLabel, dataLink);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.getStyleClass().add("welcome-footer");
        return footer;
    }
}
