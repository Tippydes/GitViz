package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.ChangeType;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.service.git.GitException;
import javafx.animation.PauseTransition;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.TableColumn;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.util.Duration;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * P3/P5 共用的小控件与文案辅助（§2.2.2 ⑥）：提示气泡、作者文字、短哈希、剪贴板与错误节点。
 *
 * <p>这些方法不读仓库、不写文件，也不持有控件状态；反馈计时器由调用方传入。
 */
public final class UiSupport {

    private UiSupport() {
    }

    public static Tooltip tooltip(String text) {
        Tooltip tip = new Tooltip(text);
        tip.setShowDelay(Duration.millis(300));
        tip.setWrapText(true);
        tip.setMaxWidth(360);
        return tip;
    }

    public static Label dot() {
        Label label = new Label("·");
        label.getStyleClass().add("muted");
        return label;
    }

    public static String shortHash(String hash) {
        Objects.requireNonNull(hash, "hash");
        return hash.length() > 7 ? hash.substring(0, 7) : hash;
    }

    public static String authorText(CommitRecord commit) {
        Objects.requireNonNull(commit, "commit");
        return commit.authorEmail().isEmpty()
                ? commit.authorName()
                : commit.authorName() + " <" + commit.authorEmail() + ">";
    }

    /** 复制完整哈希，无按钮反馈（右键菜单用）。 */
    public static void copyToClipboard(String text) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
    }

    /** 复制完整哈希，并把按钮短暂改成"已复制"。 */
    public static void copyWithFeedback(String text, Button button, PauseTransition timer) {
        Objects.requireNonNull(button, "button");
        Objects.requireNonNull(timer, "timer");
        copyToClipboard(text);
        button.setText("已复制");
        timer.setOnFinished(event -> button.setText("复制"));
        timer.playFromStart();
    }

    /**
     * 正文/差异读取失败时的初学者提示 + 默认折叠的技术详情（§1.2 面向初学者的文案）。
     */
    public static Node[] inlineErrorNodes(String prefix, String fallbackMessage, Throwable error) {
        String message = error instanceof GitException gitError
                ? gitError.userMessage() : fallbackMessage;
        Label errorLabel = new Label(prefix + message);
        errorLabel.getStyleClass().add("inline-error");
        errorLabel.setWrapText(true);
        return new Node[]{errorLabel,
                MessageDialog.technicalDetailsPane(MessageDialog.technicalDetailsText(error), 5, true)};
    }

    /** 同时切换控件的可见性与布局占位，避免 P5 两处面板重复实现。 */
    public static void setShown(Node node, boolean shown) {
        node.setVisible(shown);
        node.setManaged(shown);
    }

    /** 统一配置 TableView 列宽范围，避免 P3/P4 表格重复设置 min/pref/max。 */
    public static void sizedColumn(TableColumn<?, ?> column, double min, double pref, double max) {
        column.setMinWidth(min);
        column.setPrefWidth(pref);
        column.setMaxWidth(max);
    }

    /** 切换节点上的作者色样式类（先清旧槽再挂新槽，虚拟化复用不串色）。 */
    static void applyAuthorColor(Node node, String colorClass) {
        node.getStyleClass().removeAll(AuthorColors.allStyleClasses());
        if (colorClass != null && !colorClass.isEmpty()) {
            node.getStyleClass().add(colorClass);
        }
    }

    /** 8×8 实心作者色圆点，用于 P4 堆叠图/作者表与 P6 书签元信息。 */
    static Region authorDot(String colorClass) {
        Region dot = new Region();
        dot.getStyleClass().add("gv-author-dot");
        dot.setMinSize(8, 8);
        dot.setPrefSize(8, 8);
        dot.setMaxSize(8, 8);
        applyAuthorColor(dot, colorClass);
        return dot;
    }

    /** 带 6×6 色点的紧凑作者胶囊，用于 P3 摘要、P5 详情头等非虚拟化静态区。 */
    static HBox authorPill(String text, String colorClass) {
        Region dot = new Region();
        dot.getStyleClass().add("gv-author-pill-dot");
        dot.setMinSize(6, 6);
        dot.setPrefSize(6, 6);
        dot.setMaxSize(6, 6);
        Label label = new Label(text);
        label.getStyleClass().add("gv-author-pill-text");
        label.setTextOverrun(OverrunStyle.ELLIPSIS);
        HBox pill = new HBox(4, dot, label);
        pill.setAlignment(Pos.CENTER_LEFT);
        pill.setMaxWidth(Region.USE_PREF_SIZE);
        pill.getStyleClass().add("gv-author-pill");
        applyAuthorColor(pill, colorClass);
        return pill;
    }

    /** 列表与时间线共用的提交标题：空说明显示占位文字，已加书签时前加 ★。 */
    static String commitSubjectText(String subject, boolean bookmarked) {
        String base = subject == null || subject.isEmpty() ? "（无提交说明）" : subject;
        return (bookmarked ? "★ " : "") + base;
    }

    /**
     * P5 文件状态徽章的样式状态类（ui-design-spec.md §6.6）：`A` 新增、`M` 修改、`D` 删除，
     * `R`/`C`/`T` 属结构变化，统一留信息色。
     *
     * <p>放在这里而不是 {@code ChangedFileCell}：单元格是 JavaFX 控件，类初始化要拉起工具包，
     * 这层纯映射的对应关系就没法脱离 JavaFX 单测了。
     */
    static String changeBadgeStyleClass(ChangeType type) {
        return switch (Objects.requireNonNull(type, "type")) {
            case A -> "is-add";
            case M -> "is-modify";
            case D -> "is-del";
            case R, C, T -> "is-info";
        };
    }

    /**
     * 导航式单选：再次点击当前项不取消选中，否则列表会在"全部"与空结果之间跳一下。
     *
     * <p>P3 的列表/时间线、工作区左侧导航、P6 的标签栏都是这个交互，逻辑放在一处避免三份实现漂移。
     */
    static void keepOneSelected(ToggleGroup group) {
        group.selectedToggleProperty().addListener((observable, previous, current) -> {
            if (current == null && previous != null) {
                previous.setSelected(true);
            }
        });
    }

    /** 列表行与时间线提交行共用的右键菜单（§2.2.2 ⑤）。 */
    static ContextMenu commitContextMenu(Supplier<CommitRecord> commitSupplier,
                                         Consumer<CommitRecord> onViewDiff,
                                         Consumer<CommitRecord> onEditBookmark,
                                         Consumer<String> onOnlyAuthor) {
        Objects.requireNonNull(commitSupplier, "commitSupplier");
        Objects.requireNonNull(onViewDiff, "onViewDiff");
        Objects.requireNonNull(onEditBookmark, "onEditBookmark");
        Objects.requireNonNull(onOnlyAuthor, "onOnlyAuthor");
        MenuItem viewDiff = new MenuItem("查看差异");
        viewDiff.setOnAction(event -> {
            CommitRecord commit = commitSupplier.get();
            if (commit != null) {
                onViewDiff.accept(commit);
            }
        });
        MenuItem copyHash = new MenuItem("复制完整哈希");
        copyHash.setOnAction(event -> {
            CommitRecord commit = commitSupplier.get();
            if (commit != null) {
                copyToClipboard(commit.hash());
            }
        });
        MenuItem addBookmark = new MenuItem("加入书签");
        addBookmark.setOnAction(event -> {
            CommitRecord commit = commitSupplier.get();
            if (commit != null) {
                onEditBookmark.accept(commit);
            }
        });
        MenuItem onlyAuthor = new MenuItem("只看该作者的提交");
        onlyAuthor.setOnAction(event -> {
            CommitRecord commit = commitSupplier.get();
            if (commit != null) {
                onOnlyAuthor.accept(commit.authorEmail());
            }
        });
        return new ContextMenu(viewDiff, copyHash, addBookmark, onlyAuthor);
    }
}
