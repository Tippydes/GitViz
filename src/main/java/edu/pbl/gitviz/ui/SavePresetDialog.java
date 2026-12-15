package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.FilterPresetRules;
import edu.pbl.gitviz.service.Authors;
import edu.pbl.gitviz.service.DateRange;
import edu.pbl.gitviz.service.FilterPresetService;
import edu.pbl.gitviz.service.FilterSnapshot;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Window;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * P10 保存筛选方案对话框（§2.2.7(b)、§2.3.1 T16/T17）。
 *
 * <p>接收 P3 传入的 {@link FilterSnapshot} 不可变副本；名称 1～30 字且同一仓库内唯一，
 * 重名时显示“已存在同名方案”与“覆盖已有方案”选项；每个仓库最多 20 个方案。
 */
final class SavePresetDialog {

    private final Dialog<FilterPresetService.SaveResult> dialog = new Dialog<>();
    private final FilterPresetService service;
    private final String repoId;
    private final List<Authors.Summary> repoAuthors;
    private final SavePresetState state;

    private final TextField nameField = new TextField();
    private final Label duplicateLabel = new Label("已存在同名方案");
    private final CheckBox overwriteBox = new CheckBox("覆盖已有方案");
    private final HBox duplicateRow = new HBox(10, duplicateLabel, overwriteBox);
    private final CheckBox defaultBox = new CheckBox("设为该仓库的默认方案");
    private final Label problemLabel = new Label();
    private final Label warningLabel = new Label();
    private ButtonType saveType;
    private boolean showEmptyNameError;

    private SavePresetDialog(Window owner, FilterPresetService service, String repoId,
                             FilterSnapshot snapshot, List<Authors.Summary> repoAuthors) {
        this.service = Objects.requireNonNull(service, "service");
        this.repoId = Objects.requireNonNull(repoId, "repoId");
        this.repoAuthors = List.copyOf(Objects.requireNonNull(repoAuthors, "repoAuthors"));

        Set<String> existingNames = new LinkedHashSet<>();
        service.forRepository(repoId).forEach(preset -> existingNames.add(preset.name()));
        this.state = new SavePresetState(
                Objects.requireNonNull(snapshot, "snapshot"),
                existingNames,
                service.isAtLimit(repoId),
                service.canPersist(),
                service.canPersistDefault());

        dialog.initOwner(owner);
        dialog.initModality(Modality.APPLICATION_MODAL);
        dialog.setTitle("保存筛选方案");
        dialog.setResizable(true);
        // 与 BookmarkDialog 保持一致：保存/取消通过事件过滤器手动 setResult，防止默认转换器返回 ButtonType
        dialog.setResultConverter(buttonType -> null);
        configureContent();
    }

    static Optional<FilterPresetService.SaveResult> show(Window owner, FilterPresetService service, String repoId,
                                                         FilterSnapshot snapshot, List<Authors.Summary> repoAuthors) {
        SavePresetDialog editor = new SavePresetDialog(owner, service, repoId, snapshot, repoAuthors);
        return editor.dialog.showAndWait().filter(Objects::nonNull);
    }

    private void configureContent() {
        DialogPane pane = dialog.getDialogPane();
        Appearance.style(pane);
        // 通用弹窗基类 + P10 自身类名（spec §6.7）
        pane.getStyleClass().addAll("gv-dialog", "gv-preset-dialog");
        pane.setPrefWidth(480);

        Label heading = new Label("保存筛选方案");
        heading.getStyleClass().add("dialog-title");

        Label nameTitle = new Label("方案名称");
        nameTitle.getStyleClass().add("form-label");
        nameField.setPromptText("例如：近一月-张同学");
        nameField.textProperty().addListener((obs, prev, curr) -> {
            showEmptyNameError = false;
            state.setName(curr);
            overwriteBox.setSelected(state.isOverwrite());
            refreshUi();
        });
        Label nameHint = new Label("1～" + FilterPresetRules.MAX_NAME_LENGTH + " 字，同一仓库内不可重名");
        nameHint.getStyleClass().add("muted");

        duplicateLabel.getStyleClass().add("preset-duplicate-hint");
        overwriteBox.selectedProperty().addListener((obs, prev, curr) -> {
            state.setOverwrite(curr);
            refreshUi();
        });
        duplicateRow.setAlignment(Pos.CENTER_LEFT);
        UiSupport.setShown(duplicateRow, false);

        Label summaryTitle = new Label("将保存以下条件");
        summaryTitle.getStyleClass().add("form-label");
        VBox summaryBox = new VBox(4);
        summaryBox.getStyleClass().add("preset-summary-box");
        for (String line : SavePresetState.describeConditions(state.snapshot(), repoAuthors)) {
            Label item = new Label(line);
            item.setWrapText(true);
            summaryBox.getChildren().add(item);
        }
        if (DateRange.fromRangeType(state.snapshot().rangeType()).isRelative()) {
            Label relativeHint = new Label("提示：相对时间范围每次应用时都会以当天为基准重新计算。");
            relativeHint.getStyleClass().add("muted");
            relativeHint.setWrapText(true);
            summaryBox.getChildren().add(relativeHint);
        }

        defaultBox.selectedProperty().addListener((obs, prev, curr) -> {
            state.setAsDefault(curr);
            refreshUi();
        });
        Label defaultHint = new Label("打开该仓库时自动应用");
        defaultHint.getStyleClass().addAll("muted", "preset-default-hint");
        VBox defaultSection = new VBox(2, defaultBox, defaultHint);

        problemLabel.getStyleClass().add("dialog-error");
        problemLabel.setWrapText(true);
        warningLabel.getStyleClass().add("dialog-warning");
        warningLabel.setWrapText(true);

        VBox body = new VBox(10,
                heading,
                new VBox(6, nameTitle, nameField, nameHint, duplicateRow),
                new VBox(6, summaryTitle, summaryBox),
                defaultSection,
                problemLabel,
                warningLabel);
        body.setPadding(new Insets(2, 4, 2, 4));
        pane.setContent(body);

        saveType = new ButtonType("保存", ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType("取消", ButtonData.CANCEL_CLOSE);
        pane.getButtonTypes().addAll(cancelType, saveType);

        Button saveButton = (Button) pane.lookupButton(saveType);
        saveButton.setDefaultButton(true);
        saveButton.addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            attemptSave();
        });

        Button cancelButton = (Button) pane.lookupButton(cancelType);
        cancelButton.setCancelButton(true);
        cancelButton.addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            dialog.setResult(null);
            dialog.close();
        });

        refreshUi();
        Platform.runLater(nameField::requestFocus);
    }

    private void refreshUi() {
        UiSupport.setShown(duplicateRow, state.showOverwriteOption());

        String problem = state.liveProblem(showEmptyNameError);
        problemLabel.setText(problem == null ? "" : problem);
        UiSupport.setShown(problemLabel, problem != null);

        String warning = state.persistenceWarning();
        warningLabel.setText(warning == null ? "" : warning);
        UiSupport.setShown(warningLabel, warning != null);

        Button saveButton = (Button) dialog.getDialogPane().lookupButton(saveType);
        if (saveButton != null) {
            saveButton.setText(state.saveButtonText());
            saveButton.setDisable(!state.canSave());
        }
    }

    private void attemptSave() {
        showEmptyNameError = true;
        refreshUi();
        if (!state.canSave()) {
            return;
        }
        try {
            FilterPresetService.SaveResult result = service.save(new FilterPresetService.SaveRequest(
                    repoId,
                    state.strippedName(),
                    state.snapshot(),
                    state.isOverwrite(),
                    state.isSetAsDefault()));
            if (!result.persisted()) {
                warningLabel.setText("当前无法写入数据文件，方案没有保存。请检查数据目录权限或磁盘空间。");
                UiSupport.setShown(warningLabel, true);
                return;
            }
            dialog.setResult(result);
            dialog.close();
        } catch (IllegalArgumentException e) {
            problemLabel.setText(e.getMessage());
            UiSupport.setShown(problemLabel, true);
        }
    }
}
