package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.DiffLine;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;

import java.util.List;
import java.util.function.Function;
import java.util.function.IntSupplier;

/**
 * P5 右侧统一差异行单元格：左侧两列旧/新行号 + 标记符 + 等宽代码文本。
 *
 * <p>差异字号由 {@link DiffPane} 以 {@link IntSupplier} 注入。{@code gitviz.css} 对
 * {@code .diff-code-text}（13px）与 {@code .diff-gutter}（12px）各有一条直接命中子节点的字号规则，
 * 样式表的优先级高于从列表继承的字号，因此字号只能写在各标签的内联样式上才真正生效（§3.4.2）。
 */
final class DiffLineCell extends ListCell<DiffLine> {

    private static final List<String> ROW_STYLE_CLASSES = List.of(
            "diff-line-hunk", "diff-line-add", "diff-line-del", "diff-line-context", "diff-line-note");

    /** CSS 中 {@code .diff-code-text} 的字号：行号与标记符按它等比缩放，未注入设置时即为现状。 */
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
    private int appliedFontSize = -1;

    DiffLineCell(Function<String, Tooltip> tooltipFactory, IntSupplier diffFontSize) {
        this.tooltipFactory = tooltipFactory;
        this.diffFontSize = diffFontSize;
        configureGutter(oldLineLabel);
        configureGutter(newLineLabel);
        configureGutter(markerLabel);
        markerLabel.setAlignment(Pos.CENTER);

        textLabel.getStyleClass().addAll("mono", "diff-code-text");
        textLabel.setMinWidth(Region.USE_PREF_SIZE);

        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("diff-line-row");
    }

    private static void configureGutter(Label label) {
        label.setAlignment(Pos.CENTER_RIGHT);
        label.getStyleClass().addAll("mono", "diff-gutter");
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

        switch (line.kind()) {
            case HUNK_HEADER -> {
                getStyleClass().add("diff-line-hunk");
                markerLabel.setText("");
            }
            case ADDITION -> {
                getStyleClass().add("diff-line-add");
                markerLabel.setText("+");
            }
            case DELETION -> {
                getStyleClass().add("diff-line-del");
                markerLabel.setText("-");
            }
            case CONTEXT -> {
                getStyleClass().add("diff-line-context");
                markerLabel.setText(" ");
            }
            case NOTE -> {
                getStyleClass().add("diff-line-note");
                markerLabel.setText("");
                textLabel.setText("文件末尾没有换行符（" + line.text() + "）");
                setTooltip(tooltipFactory.apply(line.text()));
            }
        }
        setGraphic(row);
    }

    /** 把当前字号写到各标签的内联样式上，行号列宽度随字号等比放大，避免数字被截断。 */
    private void applyFontSize() {
        int size = diffFontSize.getAsInt();
        if (size == appliedFontSize) {
            return;
        }
        appliedFontSize = size;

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
