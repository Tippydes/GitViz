package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.service.LoadProgress;
import edu.pbl.gitviz.service.LoadStep;
import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Window;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * P2 加载进度对话框（§2.2.6(a)、图 7）：顶部是要打开的路径，中间是步骤清单——已完成的打勾、
 * 进行中的显示"▶"和实时数字、未开始的显示空心圆——下面是进度条和百分比，右下角是"取消"。
 *
 * <p>与 {@link MessageDialog} 一样做成工厂：对话框的按钮会关闭窗口，而取消还要先终止 git 子进程，
 * 所以两者分开——{@link #show} 返回后由 {@link #close()} 在加载结束时关闭，或由用户点"取消"触发
 * {@code onCancel}，再关闭。
 */
final class LoadingDialog {

    private final Dialog<Void> dialog;
    private final LoadTask task;
    private final Runnable onCancel;
    private final List<Label> markers = new ArrayList<>();
    private final List<Label> texts = new ArrayList<>();
    /** 每一步完成时的文字（含"检查缓存"的结论），打勾后继续显示。 */
    private final String[] concluded = new String[LoadStep.values().length];
    /** 已经因为结束或取消而关闭：此后用户再操作（按 Esc、点 X）都不再重复处理。 */
    private boolean closing;

    private LoadingDialog(Window owner, Path path, LoadTask task, Runnable onCancel) {
        this.task = Objects.requireNonNull(task, "task");
        this.onCancel = Objects.requireNonNull(onCancel, "onCancel");

        dialog = new Dialog<>();
        dialog.initOwner(owner);
        // 加载期间界面是模态的（§2.1）：下面的页面收不到鼠标和键盘
        dialog.initModality(Modality.APPLICATION_MODAL);
        dialog.setTitle("正在打开仓库");
        dialog.setResizable(false);

        DialogPane pane = dialog.getDialogPane();
        // 主题与字号也要作用于 P2：它和主窗口共用 gitviz.css，但需要自己挂 dark 类与字号（§2.2.7 ①）
        Appearance.style(pane);
        // 通用弹窗基类：圆角、表面容器底色、4px 网格内边距与描边由 .gv-dialog 统一（spec 6.3）
        pane.getStyleClass().add("gv-dialog");
        pane.setContent(content(path));
        pane.setPrefWidth(480);
        pane.setMinHeight(Region.USE_PREF_SIZE);

        ButtonType cancel = new ButtonType("取消", ButtonData.CANCEL_CLOSE);
        pane.getButtonTypes().add(cancel);
        // P2 里按 Esc 等同取消（AC、T06）。这里用事件过滤器，不依赖"取消"按钮是否已经创建
        pane.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ESCAPE) {
                requestCancel();
                event.consume();
            }
        });
        // 窗口以任何方式关闭（"取消"、Esc、右上角的 X）都算取消：加载一半被丢下，也不能留下半成品。
        // 内部关闭（close()）会先置位 closing，因此不会被当成取消。
        dialog.setOnHidden(event -> {
            if (!closing) {
                requestCancel();
            }
        });

        task.loadProgressProperty().addListener((observable, previous, current) -> render(current));
        render(task.loadProgressProperty().get());
    }

    /** 显示 P2 并返回句柄；加载成功、失败或被取消后由调用方 {@link #close()}。 */
    static LoadingDialog show(Window owner, Path path, LoadTask task, Runnable onCancel) {
        LoadingDialog loading = new LoadingDialog(owner, path, task, onCancel);
        loading.dialog.show();
        return loading;
    }

    /** 加载结束（成功或失败）后关闭；已经关闭时什么也不做。 */
    void close() {
        if (closing) {
            return;
        }
        closing = true;
        hide();
    }

    private VBox content(Path path) {
        Label pathLabel = new Label(path.toAbsolutePath().normalize().toString());
        pathLabel.getStyleClass().add("loading-path");
        pathLabel.setWrapText(true);

        // 间距与对齐由 .gv-step-list / .gv-step 提供，这里只管组装（spec 6.3）
        VBox steps = new VBox();
        steps.getStyleClass().add("gv-step-list");
        for (LoadStep step : LoadStep.values()) {
            Label marker = new Label("○");
            marker.getStyleClass().add("gv-step-marker");
            Label text = new Label(LoadTask.label(step));
            text.getStyleClass().add("gv-step-text");
            HBox row = new HBox(marker, text);
            row.getStyleClass().add("gv-step");
            markers.add(marker);
            texts.add(text);
            steps.getChildren().add(row);
        }

        ProgressBar bar = new ProgressBar();
        bar.progressProperty().bind(task.progressProperty());
        bar.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(bar, Priority.ALWAYS);

        Label percent = new Label();
        // 总数还不知道时进度条是不确定态，此时不显示百分比，免得出现"0%"误导用户
        percent.textProperty().bind(Bindings.createStringBinding(
                () -> task.getProgress() < 0 ? "" : Math.round(task.getProgress() * 100) + "%",
                task.progressProperty()));
        percent.getStyleClass().add("loading-percent");

        HBox progressRow = new HBox(8, bar, percent);
        progressRow.setAlignment(Pos.CENTER_LEFT);
        progressRow.setMinWidth(Region.USE_PREF_SIZE);

        VBox box = new VBox(14, pathLabel, steps, progressRow);
        box.getStyleClass().add("loading-body");
        return box;
    }

    /** 画步骤清单：这一步之前的都已完成，当前这一步用 Task 的说明文字（含实时数字与结论）。 */
    private void render(LoadProgress progress) {
        for (LoadStep step : LoadStep.values()) {
            int index = step.ordinal();
            boolean done = index < progress.step().ordinal();
            boolean active = step == progress.step();

            Label marker = markers.get(index);
            Label text = texts.get(index);
            marker.setText(done ? "✓" : active ? "▶" : "○");
            marker.getStyleClass().removeAll("gv-step-done", "gv-step-active", "gv-step-pending");
            marker.getStyleClass().add(done ? "gv-step-done" : active ? "gv-step-active" : "gv-step-pending");

            if (active) {
                String message = task.getMessage();
                String shown = message == null || message.isBlank() ? LoadTask.describe(progress) : message;
                text.setText(shown);
                // 记住完成时的文字：检查缓存的结论（命中 / 需要重建）要留在这行里，
                // 否则这一步打勾之后文字又变回"检查缓存"，用户就看不到结论了（§2.2.6(a)）
                concluded[index] = shown;
            } else if (done) {
                // 对话框 300 毫秒后才创建：这一步可能早就完成了，而 Task 的 message 已经换成了下一步。
                // 结论从 LoadTask 按步骤留下的记录里取，不能只看本实例的 concluded
                text.setText(completedText(step, concluded[index], task.detailOf(step)));
            } else {
                text.setText(LoadTask.label(step));
            }
            text.getStyleClass().remove("is-active");
            if (active) {
                text.getStyleClass().add("is-active");
            }
        }
    }

    /**
     * 已完成的步骤该显示什么文字。
     *
     * <p>优先用 {@link LoadTask} 按步骤留下的最新结论：本实例的 {@code concluded} 只记着"那一步当时
     * 显示过的字"，可能已经过时——命中缓存之后再发现 CSV 损坏，结论会从"缓存命中"变成
     * "缓存损坏，重新读取"，用户看到的必须是后者（§2.2.6(a)、#13 AC）。
     *
     * <p>没有结论的步骤（如"读取提交"只有计数）退回本实例记住的最后一次文字，这样打勾之后仍保留
     * 最终数字；两者都没有时显示步骤名。
     */
    static String completedText(LoadStep step, String concluded, String detail) {
        if (detail != null) {
            return detail;
        }
        return concluded != null ? concluded : LoadTask.label(step);
    }

    /** 用户点了"取消"、按了 Esc 或关掉窗口：先让调用方终止后台任务，再关闭。 */
    private void requestCancel() {
        if (closing) {
            return;
        }
        closing = true;
        onCancel.run();
        // 正常顺序下，取消会让任务进入 CANCELLED，由调用方在 finishLoading() 里关掉对话框；
        // 这里再关一次是为了兜住"任务早已结束、inFlight 已清空"的情况。
        hide();
    }

    private void hide() {
        if (dialog.isShowing()) {
            dialog.close();
        }
    }
}
