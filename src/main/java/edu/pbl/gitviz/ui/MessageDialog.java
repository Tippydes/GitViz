package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitBookmark;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.service.CacheUsage;
import edu.pbl.gitviz.service.ErrorAction;
import edu.pbl.gitviz.service.ErrorInfo;
import edu.pbl.gitviz.service.RepositoryRemovalService;
import edu.pbl.gitviz.service.git.GitException;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Window;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * P9 消息提示（§2.2.6）的形态：
 *
 * <ul>
 *   <li><b>错误</b>：图标、标题、给初学者看的中文说明、出错的路径、默认折叠的"技术详情"（命令、退出码、
 *       原始输出，可复制），以及按错误类型给出的操作（表 3）；</li>
 *   <li><b>确认</b>：说明 + "确认 / 取消"，默认按钮是"取消"，误按 Enter 不会执行危险操作；</li>
 *   <li><b>单行输入与提示</b>：用于重命名校验（{@link #promptText}）与普通提示（{@link #inform}）；</li>
 *   <li><b>单实例提示</b>：启动检测到 {@code app.lock} 被占用时提示“程序已在运行”后退出（T01）。</li>
 * </ul>
 *
 * <p>"复制命令""复制详情"做成内容区里的小按钮，而不是底部操作按钮：底部按钮会自动关闭对话框，
 * 复制之后对话框应当保持打开，用户才能执行命令或重试。
 */
final class MessageDialog {

    /** 复制类操作不放进按钮栏，见类注释。 */
    private static final List<ErrorAction> INLINE_ACTIONS = List.of(ErrorAction.COPY_COMMAND, ErrorAction.COPY_DETAILS);

    private MessageDialog() {
    }

    /** T01：启动时未获得单实例锁，提示“程序已在运行”后由调用方退出。 */
    static void showAlreadyRunning(Path dataDirectory) {
        Dialog<Void> dialog = new Dialog<>();
        dialog.initModality(Modality.APPLICATION_MODAL);
        dialog.setTitle("程序已在运行");
        dialog.setResizable(true);

        DialogPane pane = configurePane(dialog, "!", "dialog-icon-error", "程序已在运行", 560);
        Label message = wrappedLabel(
                "另一个 GitViz 窗口正在运行。为避免同时修改本地数据文件导致覆盖，同一时刻只允许打开一个实例。\n\n"
                        + "请切换到已打开的窗口继续使用；如果确认没有其他实例，可检查数据目录中的 app.lock 是否被占用。",
                500);
        Label path = wrappedLabel("数据目录：" + dataDirectory, 500);
        path.getStyleClass().add("dialog-path");
        pane.setContent(new VBox(10, message, path));

        ButtonType exit = new ButtonType("退出", ButtonData.OK_DONE);
        pane.getButtonTypes().add(exit);
        Button exitButton = (Button) pane.lookupButton(exit);
        if (exitButton != null) {
            exitButton.setDefaultButton(true);
            exitButton.setCancelButton(true);
        }
        dialog.showAndWait();
    }

    /**
     * 显示错误提示，返回用户选择的操作（关闭窗口或按 Esc 时返回 {@link ErrorAction#CLOSE}）。
     */
    static Optional<ErrorAction> showError(Window owner, ErrorInfo info) {
        Dialog<ErrorAction> dialog = new Dialog<>();
        dialog.initOwner(owner);
        dialog.initModality(Modality.APPLICATION_MODAL);
        dialog.setTitle("打开仓库失败");
        dialog.setResizable(true);

        DialogPane pane = configurePane(dialog, "!", "dialog-icon-error", info.title(), 620);
        pane.setContent(content(info));

        Map<ButtonType, ErrorAction> actions = new LinkedHashMap<>();
        for (ErrorAction action : info.actions()) {
            // 复制类操作在内容区里；"关闭"统一放在最后
            if (INLINE_ACTIONS.contains(action) || action == ErrorAction.CLOSE) {
                continue;
            }
            ButtonType type = new ButtonType(label(action), ButtonData.OTHER);
            pane.getButtonTypes().add(type);
            actions.put(type, action);
        }
        ButtonType close = new ButtonType("关闭", ButtonData.CANCEL_CLOSE);
        pane.getButtonTypes().add(close);
        actions.put(close, ErrorAction.CLOSE);

        highlightPrimary(pane, actions);
        dialog.setResultConverter(actions::get);
        return dialog.showAndWait();
    }

    /**
     * 显示确认对话框，返回用户是否选择了"确认"。默认按钮和 Esc 都是"取消"（§2.2.6(c)）。
     *
     * @param confirmText 确认按钮的文字，例如"一并删除"
     */
    static boolean confirm(Window owner, String title, String message, String confirmText) {
        Dialog<Boolean> dialog = new Dialog<>();
        dialog.initOwner(owner);
        dialog.initModality(Modality.APPLICATION_MODAL);
        dialog.setTitle(title);
        dialog.setResizable(true);

        DialogPane pane = configurePane(dialog, "?", "dialog-icon-question", title, 560);
        pane.setContent(new VBox(wrappedLabel(message, 520)));

        ButtonType confirm = new ButtonType(confirmText, ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType("取消", ButtonData.CANCEL_CLOSE);
        pane.getButtonTypes().addAll(confirm, cancel);
        // 默认按钮是"取消"：误按 Enter 不会执行危险操作
        Button confirmButton = (Button) pane.lookupButton(confirm);
        Button cancelButton = (Button) pane.lookupButton(cancel);
        if (confirmButton != null) {
            confirmButton.setDefaultButton(false);
        }
        if (cancelButton != null) {
            cancelButton.setDefaultButton(true);
        }
        dialog.setResultConverter(button -> button == confirm);
        return dialog.showAndWait().orElse(false);
    }

    /**
     * 单行文本输入（重命名仓库用，§2.2.1 ④）。规则由调用方传入，对话框只负责显示实时提示与禁用按钮，
     * 不自己实现一遍长度或空白规则（那样改阈值时两处会悄悄漂移）。
     *
     * @param validation 输入文字 → 不合格原因；合格时返回 null
     * @return 用户确认后的名称（已去首尾空格）；取消时为 empty
     */
    static Optional<String> promptText(Window owner, String title, String message, String initial,
                                       Function<String, String> validation) {
        Dialog<String> dialog = new Dialog<>();
        dialog.initOwner(owner);
        dialog.initModality(Modality.APPLICATION_MODAL);
        dialog.setTitle(title);
        dialog.setResizable(true);

        DialogPane pane = configurePane(dialog, "✎", "dialog-icon-question", title, 460);
        Label hint = wrappedLabel(message, 420);
        TextField field = new TextField(initial == null ? "" : initial);
        field.setPrefColumnCount(28);
        Label problem = wrappedLabel("", 420);
        problem.getStyleClass().add("dialog-error");
        pane.setContent(new VBox(8, hint, field, problem));

        ButtonType confirm = new ButtonType("确定", ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType("取消", ButtonData.CANCEL_CLOSE);
        pane.getButtonTypes().addAll(confirm, cancel);
        Button confirmButton = (Button) pane.lookupButton(confirm);

        Runnable validate = () -> {
            String error = validation.apply(field.getText());
            problem.setText(error == null ? "" : error);
            problem.setVisible(error != null);
            problem.setManaged(error != null);
            if (confirmButton != null) {
                confirmButton.setDisable(error != null);
            }
        };
        field.textProperty().addListener((observable, previous, current) -> validate.run());
        validate.run();

        dialog.setResultConverter(button -> button == confirm ? field.getText().strip() : null);
        Platform.runLater(() -> {
            field.requestFocus();
            field.selectAll();
        });
        return Optional.ofNullable(dialog.showAndWait().orElse(null));
    }

    /**
     * 失效书签的处置（§2.2.5 ②、§2.3.1 T23）：说明为什么失效，让用户选择保留还是删除。
     * 关闭窗口或按 Esc 视为保留；"删除书签"不是默认按钮，避免误按 Enter 丢掉笔记。
     */
    static DanglingChoice chooseForDanglingBookmark(Window owner, CommitBookmark bookmark, boolean canDelete) {
        Dialog<DanglingChoice> dialog = new Dialog<>();
        dialog.initOwner(owner);
        dialog.initModality(Modality.APPLICATION_MODAL);
        dialog.setTitle("书签已失效");
        dialog.setResizable(true);

        DialogPane pane = configurePane(dialog, "?", "dialog-icon-question", "这条书签已失效", 600);
        String explain = "书签指向的提交 " + UiSupport.shortHash(bookmark.commitHash())
                + " 已不在当前历史中。常见原因是组员执行了 git rebase、git reset 或 git commit --amend "
                + "改写了历史；也可能该提交在还没有拉取的分支上。\n\n"
                + "标题、作者和提交时间来自创建书签时保存的快照，笔记和标签也完整保存在 bookmarks.json 中，"
                + "不会因为历史改写而丢失。可以保留它（历史恢复后会自动重新匹配），也可以现在删除。";
        VBox content = new VBox(10, wrappedLabel(explain, 560));
        if (!canDelete) {
            Label readOnly = wrappedLabel(
                    "当前无法写入 bookmarks.json（数据目录只读或磁盘空间不足），因此暂时不能删除书签。",
                    560);
            readOnly.getStyleClass().add("dialog-warning");
            readOnly.setWrapText(true);
            content.getChildren().add(readOnly);
        }
        pane.setContent(content);

        ButtonType keep = new ButtonType("保留", ButtonData.CANCEL_CLOSE);
        ButtonType delete = new ButtonType("删除书签", ButtonData.OTHER);
        pane.getButtonTypes().addAll(keep, delete);
        Button keepButton = (Button) pane.lookupButton(keep);
        Button deleteButton = (Button) pane.lookupButton(delete);
        if (keepButton != null) {
            keepButton.setDefaultButton(true);
            keepButton.setCancelButton(true);
        }
        if (deleteButton != null) {
            deleteButton.setDefaultButton(false);
            deleteButton.setDisable(!canDelete);
        }
        dialog.setResultConverter(button -> button == delete ? DanglingChoice.DELETE : DanglingChoice.KEEP);
        return dialog.showAndWait().orElse(DanglingChoice.KEEP);
    }

    /** 失效书签的两种处置（T23）；关闭窗口等同于保留。 */
    enum DanglingChoice {
        KEEP,
        DELETE
    }

    /** 从列表移除的三种结果（T24）；关闭窗口或按 Esc 等同取消。 */
    enum RemovalChoice {
        KEEP,
        DELETE,
        CANCEL
    }

    /**
     * 「从列表移除」的确认框（§2.2.6(c)、T24）：写明将删除的缓存大小与关联的书签数、方案数，
     * 让用户在"保留书签与方案"和"一并删除"之间选择。
     *
     * <p>默认按钮与 Esc 都是"取消"：这个对话框一出现就带着一个不可撤销的选项，误按 Enter 不能落到它上面。
     *
     * @param inUse 统计出来的关联数据；缓存大小为 0 时说明没有可删的缓存
     */
    static RemovalChoice chooseRemoval(Window owner, RepositoryRecord record, RepositoryRemovalService.InUse inUse) {
        Dialog<RemovalChoice> dialog = new Dialog<>();
        dialog.initOwner(owner);
        dialog.initModality(Modality.APPLICATION_MODAL);
        dialog.setTitle("从列表移除");
        dialog.setResizable(true);

        DialogPane pane = configurePane(dialog, "?", "dialog-icon-question", "从列表移除仓库", 620);
        String cache = inUse.cacheBytes() == 0
                ? "没有需要删除的缓存"
                : "将删除的分析缓存 " + CacheUsage.formatBytes(inUse.cacheBytes()) + "（下次打开要重新读取提交）";
        String message = "「" + record.displayName() + "」将从最近列表中移除。\n\n"
                + cache + "。\n"
                + "这个仓库有 " + inUse.bookmarkCount() + " 条书签、" + inUse.presetCount() + " 个筛选方案。\n\n"
                + "保留书签与方案：记录只是归档并从列表中隐藏，书签和方案原样保留；"
                + "以后再打开同一路径，它们会自动回来。\n"
                + "一并删除：书签、筛选方案和仓库记录一起删除，无法撤销。";
        pane.setContent(new VBox(10, wrappedLabel(message, 580)));

        ButtonType keep = new ButtonType("保留书签与方案", ButtonData.OTHER);
        ButtonType delete = new ButtonType("一并删除", ButtonData.OTHER);
        ButtonType cancel = new ButtonType("取消", ButtonData.CANCEL_CLOSE);
        pane.getButtonTypes().addAll(keep, delete, cancel);
        Button cancelButton = (Button) pane.lookupButton(cancel);
        if (cancelButton != null) {
            cancelButton.setDefaultButton(true);
            cancelButton.setCancelButton(true);
        }
        Button deleteButton = (Button) pane.lookupButton(delete);
        if (deleteButton != null) {
            // 不可撤销的那个选项离默认焦点远一点：视觉上也标成危险操作
            deleteButton.getStyleClass().add("danger-button");
            deleteButton.setDefaultButton(false);
        }
        Button keepButton = (Button) pane.lookupButton(keep);
        if (keepButton != null) {
            keepButton.setDefaultButton(false);
        }
        dialog.setResultConverter(button -> {
            if (button == keep) {
                return RemovalChoice.KEEP;
            }
            if (button == delete) {
                return RemovalChoice.DELETE;
            }
            return RemovalChoice.CANCEL;
        });
        return dialog.showAndWait().orElse(RemovalChoice.CANCEL);
    }

    /**
     * 只说明一件事的提示框（例如“这个文件夹已经是列表中的另一个仓库”），只有一个“知道了”。
     */
    static void inform(Window owner, String title, String message) {
        Dialog<Void> dialog = new Dialog<>();
        dialog.initOwner(owner);
        dialog.initModality(Modality.APPLICATION_MODAL);
        dialog.setTitle(title);
        // 与 showError / confirm / promptText 保持一致：文案较长时用户可以拉大窗口
        dialog.setResizable(true);

        DialogPane pane = configurePane(dialog, "i", "dialog-icon-question", title, 560);
        pane.setContent(new VBox(wrappedLabel(message, 520)));
        pane.getButtonTypes().add(new ButtonType("知道了", ButtonData.CANCEL_CLOSE));
        dialog.showAndWait();
    }

    private static DialogPane configurePane(Dialog<?> dialog, String glyph, String iconStyle,
                                            String headerText, double prefWidth) {
        DialogPane pane = dialog.getDialogPane();
        // 对话框是独立场景：把当前主题与字号也套上，深色模式下不会弹出一个白底提示（#18）
        Appearance.style(pane);
        // 通用弹窗基类：底色、描边、圆角与 4px 网格内边距统一由 .gv-dialog 提供（spec 6.3）
        pane.getStyleClass().add("gv-dialog");
        pane.setGraphic(icon(glyph, iconStyle));
        pane.setHeaderText(headerText);
        pane.setPrefWidth(prefWidth);
        pane.setMinHeight(Region.USE_PREF_SIZE);
        return pane;
    }

    private static Label wrappedLabel(String text, double maxWidth) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMaxWidth(maxWidth);
        return label;
    }

    private static VBox content(ErrorInfo info) {
        Label message = wrappedLabel(info.message(), 540);

        VBox content = new VBox(10, message);

        if (info.pathText() != null && !info.pathText().isBlank()) {
            Label path = wrappedLabel("路径：" + info.pathText(), 540);
            path.getStyleClass().add("dialog-path");
            content.getChildren().add(path);
        }

        String copyCommand = info.copyCommandText();
        if (copyCommand != null) {
            content.getChildren().add(copyButton("复制命令", copyCommand));
        }

        String details = info.technicalDetails();
        if (details != null) {
            // "复制详情"放在折叠面板外面：默认折叠时也能直接点，且复制后对话框不关闭（§2.2.6(b) 表 3）
            content.getChildren().add(copyButton("复制详情", details));
            content.getChildren().add(technicalDetailsPane(details, 8, false, false));
        }
        return content;
    }

    static TitledPane technicalDetailsPane(String details, int rowCount, boolean wrapText) {
        return technicalDetailsPane(details, rowCount, wrapText, true);
    }

    /**
     * @param withCopyButton 是否在面板内部再放一个"复制详情"；P9 把它放到面板外面，默认折叠时也能点
     */
    private static TitledPane technicalDetailsPane(String details, int rowCount, boolean wrapText,
                                                   boolean withCopyButton) {
        TextArea area = new TextArea(details);
        area.setEditable(false);
        area.setWrapText(wrapText);
        area.setPrefRowCount(rowCount);
        area.getStyleClass().add("gv-technical-details");
        VBox.setVgrow(area, Priority.ALWAYS);

        VBox box = new VBox(8, area);
        if (withCopyButton) {
            Button copyDetails = copyButton("复制详情", details);
            HBox footer = new HBox(copyDetails);
            footer.setAlignment(Pos.CENTER_RIGHT);
            box.getChildren().add(footer);
        }
        TitledPane technical = new TitledPane("技术详情（可复制）", box);
        // 默认折叠：避免初学者先被英文输出吓到
        technical.setExpanded(false);
        return technical;
    }

    static String technicalDetailsText(Throwable error) {
        if (error instanceof GitException gitError) {
            return gitError.technicalDetails();
        }
        StringWriter writer = new StringWriter();
        error.printStackTrace(new PrintWriter(writer));
        return writer.toString();
    }

    private static Button copyButton(String text, String content) {
        Button button = new Button(text);
        button.setOnAction(event -> {
            ClipboardContent clipboard = new ClipboardContent();
            clipboard.putString(content);
            Clipboard.getSystemClipboard().setContent(clipboard);
            button.setText("已复制");
            button.setDisable(true);
        });
        return button;
    }

    private static Label icon(String glyph, String styleClass) {
        Label icon = new Label(glyph);
        icon.getStyleClass().addAll("dialog-icon", styleClass);
        return icon;
    }

    /** 主要操作（重新选择 / 重试 / 打开设置）设为默认按钮，"关闭"作为取消按钮。 */
    private static void highlightPrimary(DialogPane pane, Map<ButtonType, ErrorAction> actions) {
        for (Map.Entry<ButtonType, ErrorAction> entry : actions.entrySet()) {
            Button button = (Button) pane.lookupButton(entry.getKey());
            if (button == null) {
                continue;
            }
            boolean primary = switch (entry.getValue()) {
                case RESELECT, RETRY, OPEN_SETTINGS -> true;
                default -> false;
            };
            if (primary && !button.isDefaultButton()) {
                button.setDefaultButton(true);
            }
        }
    }

    private static String label(ErrorAction action) {
        return switch (action) {
            case RESELECT -> "重新选择…";
            case RELOCATE -> "重新定位…";
            case OPEN_SETTINGS -> "打开设置";
            case RETRY -> "重试";
            case COPY_COMMAND -> "复制命令";
            case COPY_DETAILS -> "复制详情";
            case CLOSE -> "关闭";
        };
    }
}
