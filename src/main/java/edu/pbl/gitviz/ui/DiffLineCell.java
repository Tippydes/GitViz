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

/**
 * P5 右侧统一差异行单元格：左侧两列旧/新行号 + 标记符 + 等宽代码文本。
 */
final class DiffLineCell extends ListCell<DiffLine> {

    private static final List<String> ROW_STYLE_CLASSES = List.of(
            "diff-line-hunk", "diff-line-add", "diff-line-del", "diff-line-context", "diff-line-note");

    private final Label oldLineLabel = new Label();
    private final Label newLineLabel = new Label();
    private final Label markerLabel = new Label();
    private final Label textLabel = new Label();
    private final HBox row = new HBox(0, oldLineLabel, newLineLabel, markerLabel, textLabel);
    private final Function<String, Tooltip> tooltipFactory;

    DiffLineCell(Function<String, Tooltip> tooltipFactory) {
        this.tooltipFactory = tooltipFactory;
        configureGutter(oldLineLabel, 48);
        configureGutter(newLineLabel, 48);
        configureGutter(markerLabel, 20);
        markerLabel.setAlignment(Pos.CENTER);

        textLabel.getStyleClass().addAll("mono", "diff-code-text");
        textLabel.setMinWidth(Region.USE_PREF_SIZE);

        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("diff-line-row");
    }

    private static void configureGutter(Label label, double width) {
        label.setMinWidth(width);
        label.setPrefWidth(width);
        label.setMaxWidth(width);
        label.setAlignment(Pos.CENTER_RIGHT);
        label.getStyleClass().addAll("mono", "diff-gutter");
    }

    @Override
    protected void updateItem(DiffLine line, boolean empty) {
        super.updateItem(line, empty);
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
}
