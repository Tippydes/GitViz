package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.DiffLine;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;

import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.function.IntSupplier;

/**
 * P5 右侧统一差异行单元格：左侧两列旧/新行号 + 标记符 + 等宽代码文本。
 *
 * <p>行类型用 `.gv-diff-line` 加状态类（`.is-add` / `.is-del` / `.is-hunk` / `.is-context` / `.is-note`）
 * 表达，底色与行号底色全部由 `gitviz.css` 引用令牌决定（ui-design-spec.md §6.6）。
 *
 * <p>差异字号由 {@link DiffPane} 以 {@link IntSupplier} 注入。{@code gitviz.css} 对
 * {@code .gv-diff-code} 与 {@code .gv-diff-gutter} 各有一条直接命中子节点的字号规则（#18 之后是
 * {@code em}，跟随界面字号缩放），样式表的优先级高于从列表继承的字号，因此注入的字号只能写在
 * 各标签的内联样式上才真正生效（§3.4.2）。
 *
 * <p>未注入时（{@link DiffPane#DIFF_FONT_SIZE_UNSET}）不写任何内联字号，把字号完全交回 CSS，
 * 这样 #18 的界面字号缩放仍然有效；行号列宽度此时也用 CSS 的默认值，不额外设定。
 */
final class DiffLineCell extends ListCell<DiffLine> {

    /**
     * 行类型与 {@code .gv-diff-line} 组合出的状态类，切换行时整体换掉。
     * 由 {@link #styleClassOf} 反查生成，新增行类型时只需要改那一处 switch。
     */
    private static final List<String> ROW_STYLE_CLASSES = Arrays.stream(DiffLine.Kind.values())
            .map(DiffLineCell::styleClassOf)
            .toList();

    /** CSS 中 {@code .gv-diff-code} 在默认界面字号下的实际像素：行号与标记符按它等比缩放。 */
    private static final int BASE_FONT_SIZE = 13;
    private static final double LINE_NUMBER_WIDTH = 48;
    private static final double MARKER_WIDTH = 20;
    /** 行号与标记符比代码文本小 1px（原 CSS 为 12px / 13px），缩放后不小于此值。 */
    private static final int MIN_GUTTER_FONT_SIZE = 10;

    private final Label oldLineLabel = new Label();
    private final Label newLineLabel = new Label();
    private final Label markerLabel = new Label();
    private final Label textLabel = new Label();
    private final HBox row = new HBox(0, oldLineLabel, newLineLabel, markerLabel, textLabel);
    private final Function<String, Tooltip> tooltipFactory;
    private final IntSupplier diffFontSize;
    /** 已应用的字号；单元格会被回收复用，同字号时不必重复写内联样式。 */
    private int appliedFontSize = DiffPane.DIFF_FONT_SIZE_UNSET;

    DiffLineCell(Function<String, Tooltip> tooltipFactory, IntSupplier diffFontSize) {
        this.tooltipFactory = tooltipFactory;
        this.diffFontSize = diffFontSize;
        // 基类只挂一次；行类型是 .is-* 状态类，在 updateItem 里整体换掉
        getStyleClass().add("gv-diff-line");
        configureGutter(oldLineLabel);
        configureGutter(newLineLabel);
        newLineLabel.getStyleClass().add("gv-diff-gutter-end");
        configureGutter(markerLabel);
        markerLabel.getStyleClass().add("gv-diff-marker");
        markerLabel.setAlignment(Pos.CENTER);
        // 未注入字号时的默认宽度，与改造前 diff- 单元格一致
        setFixedWidth(oldLineLabel, LINE_NUMBER_WIDTH);
        setFixedWidth(newLineLabel, LINE_NUMBER_WIDTH);
        setFixedWidth(markerLabel, MARKER_WIDTH);

        textLabel.getStyleClass().addAll("mono", "gv-diff-code");
        textLabel.setMinWidth(Region.USE_PREF_SIZE);

        row.setAlignment(Pos.CENTER_LEFT);
    }

    private static void configureGutter(Label label) {
        label.setAlignment(Pos.CENTER_RIGHT);
        label.getStyleClass().addAll("mono", "gv-diff-gutter");
    }

    @Override
    protected void updateItem(DiffLine line, boolean empty) {
        super.updateItem(line, empty);
        applyFontSize();
        getStyleClass().removeAll(ROW_STYLE_CLASSES);
        if (empty || line == null) {
            setGraphic(null);
            setTooltip(null);
            return;
        }
        oldLineLabel.setText(line.oldLine() == null ? "" : Integer.toString(line.oldLine()));
        newLineLabel.setText(line.newLine() == null ? "" : Integer.toString(line.newLine()));
        textLabel.setText(line.text());
        setTooltip(null);

        getStyleClass().add(styleClassOf(line.kind()));
        switch (line.kind()) {
            case HUNK_HEADER -> markerLabel.setText("");
            case ADDITION -> markerLabel.setText("+");
            case DELETION -> markerLabel.setText("-");
            case CONTEXT -> markerLabel.setText(" ");
            case NOTE -> {
                markerLabel.setText("");
                textLabel.setText("文件末尾没有换行符（" + line.text() + "）");
                setTooltip(tooltipFactory.apply(line.text()));
            }
        }
        setGraphic(row);
    }

    /**
     * 行类型 → {@code .gv-diff-line} 上的状态类。
     *
     * <p>这是这组类名的唯一来源：{@link #ROW_STYLE_CLASSES} 由它反查生成，
     * 新增行类型时只改这里，不会出现"清除时漏掉新状态、回收的单元格残留旧底色"。
     */
    static String styleClassOf(DiffLine.Kind kind) {
        return switch (kind) {
            case HUNK_HEADER -> "is-hunk";
            case ADDITION -> "is-add";
            case DELETION -> "is-del";
            case CONTEXT -> "is-context";
            case NOTE -> "is-note";
        };
    }

    /**
     * 把当前字号写到各标签的内联样式上，行号列宽度随字号等比放大，避免数字被截断。
     *
     * <p>未注入（{@link DiffPane#DIFF_FONT_SIZE_UNSET}）时清空内联样式与宽度缩放，
     * 让 {@code gitviz.css} 的 {@code em} 规则重新接管，跟随界面字号缩放。
     */
    private void applyFontSize() {
        int size = diffFontSize.getAsInt();
        if (size == appliedFontSize) {
            return;
        }
        appliedFontSize = size;

        if (size == DiffPane.DIFF_FONT_SIZE_UNSET) {
            oldLineLabel.setStyle(null);
            newLineLabel.setStyle(null);
            markerLabel.setStyle(null);
            textLabel.setStyle(null);
            setFixedWidth(oldLineLabel, LINE_NUMBER_WIDTH);
            setFixedWidth(newLineLabel, LINE_NUMBER_WIDTH);
            setFixedWidth(markerLabel, MARKER_WIDTH);
            return;
        }

        String gutterStyle = "-fx-font-size: " + Math.max(MIN_GUTTER_FONT_SIZE, size - 1) + "px;";
        oldLineLabel.setStyle(gutterStyle);
        newLineLabel.setStyle(gutterStyle);
        markerLabel.setStyle(gutterStyle);
        textLabel.setStyle("-fx-font-size: " + size + "px;");

        double scale = (double) size / BASE_FONT_SIZE;
        setFixedWidth(oldLineLabel, LINE_NUMBER_WIDTH * scale);
        setFixedWidth(newLineLabel, LINE_NUMBER_WIDTH * scale);
        setFixedWidth(markerLabel, MARKER_WIDTH * scale);
    }

    private static void setFixedWidth(Label label, double width) {
        label.setMinWidth(width);
        label.setPrefWidth(width);
        label.setMaxWidth(width);
    }
}
