package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.BookmarkRules;
import edu.pbl.gitviz.model.CommitBookmark;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.service.BookmarkService;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogEvent;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Window;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * P7 书签编辑对话框（§2.2.5 ③④⑤、§2.3.1 T13/T15）。
 *
 * <p>对话框只修改 {@link BookmarkEditorState} 副本；保存通过 {@link BookmarkService} 立即尝试写盘。
 * 只读模式下对话框保持打开，笔记仍可选中复制。
 */
final class BookmarkDialog {

    enum Action {
        SAVED,
        DELETED
    }

    record Result(Action action, CommitBookmark bookmark) {
        Result {
            Objects.requireNonNull(action, "action");
        }
    }

    private static final String READ_ONLY_SAVE_MESSAGE =
            "当前无法写入 bookmarks.json。书签没有保存，对话框会保持打开，可先复制笔记；"
                    + "请检查数据目录权限或磁盘空间后重试。";
    private static final String READ_ONLY_DELETE_MESSAGE =
            "当前无法写入 bookmarks.json，无法删除书签。对话框会保持打开，可先复制笔记；"
                    + "请检查数据目录权限或磁盘空间后重试。";

    private final Dialog<Result> dialog = new Dialog<>();
    private final BookmarkService service;
    private final CommitRecord commit;
    private final CommitBookmark draft;
    private final boolean editing;
    private final BookmarkEditorState state;

    private final FlowPane tagPane = new FlowPane(6, 6);
    private final TextField tagField = new TextField();
    private final ListView<String> suggestions = new ListView<>();
    private final TextArea noteArea = new TextArea();
    private final Label noteCount = new Label();
    private final Label problemLabel = new Label();
    private final Label warningLabel = new Label();
    private ButtonType saveType;
    private ButtonType deleteType;

    private boolean closingNormally;

    private BookmarkDialog(Window owner, BookmarkService service, CommitRecord commit, CommitBookmark draft) {
        this.service = Objects.requireNonNull(service, "service");
        this.commit = Objects.requireNonNull(commit, "commit");
        this.draft = Objects.requireNonNull(draft, "draft");
        this.editing = service.find(draft.repoId(), commit.hash()).isPresent();
        this.state = new BookmarkEditorState(draft);

        dialog.initOwner(owner);
        dialog.initModality(Modality.APPLICATION_MODAL);
        dialog.setTitle(editing ? "编辑书签" : "添加书签");
        dialog.setResizable(true);
        // 保存/删除/取消都在事件过滤器里校验并手动设置 Result 后关闭。若保留 JavaFX
        // 默认转换器，按钮关闭时会把 ButtonType 塞进 Dialog<Result>，运行时发生 ClassCastException。
        dialog.setResultConverter(buttonType -> null);
        configureContent();
    }

    static Optional<Result> show(Window owner, BookmarkService service, CommitRecord commit, CommitBookmark draft) {
        BookmarkDialog editor = new BookmarkDialog(owner, service, commit, draft);
        return editor.showAndWait();
    }

    private void configureContent() {
        DialogPane pane = dialog.getDialogPane();
        pane.getStylesheets().add(Objects.requireNonNull(
                BookmarkDialog.class.getResource("gitviz.css"), "gitviz.css").toExternalForm());
        pane.getStyleClass().add("bookmark-dialog");
        pane.setPrefWidth(640);

        Label heading = new Label(editing ? "编辑书签与笔记" : "添加书签与笔记");
        heading.getStyleClass().add("dialog-title");
        Label commitLine = new Label(commit.shortHash() + " · " + displaySubject());
        commitLine.getStyleClass().add("bookmark-dialog-commit");
        commitLine.setWrapText(true);
        Label authorLine = new Label("作者：" + commit.authorName());
        authorLine.getStyleClass().add("muted");
        authorLine.setWrapText(true);

        Label tagTitle = new Label("标签");
        tagTitle.getStyleClass().add("form-label");
        configureTags();

        Label noteTitle = new Label("笔记");
        noteTitle.getStyleClass().add("form-label");
        configureNote();

        problemLabel.getStyleClass().add("dialog-error");
        problemLabel.setWrapText(true);
        problemLabel.setManaged(false);
        problemLabel.setVisible(false);
        boolean readOnly = !service.canPersist();
        warningLabel.getStyleClass().add("dialog-warning");
        warningLabel.setWrapText(true);
        warningLabel.setManaged(readOnly);
        warningLabel.setVisible(readOnly);
        if (readOnly) {
            warningLabel.setText(READ_ONLY_SAVE_MESSAGE);
        }

        VBox body = new VBox(10, heading, commitLine, authorLine,
                new VBox(6, tagTitle, tagPane, tagField, suggestions),
                new VBox(6, noteTitle, noteArea, noteCount),
                problemLabel, warningLabel);
        body.setPadding(new Insets(2, 4, 2, 4));
        pane.setContent(body);

        saveType = new ButtonType("保存", ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType("取消", ButtonData.CANCEL_CLOSE);
        pane.getButtonTypes().addAll(saveType, cancelType);
        Button saveButton = (Button) pane.lookupButton(saveType);
        saveButton.setDefaultButton(true);
        saveButton.setId("bookmark-save-button");
        saveButton.addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            attemptSave();
        });

        if (editing) {
            deleteType = new ButtonType("删除书签", ButtonData.OTHER);
            pane.getButtonTypes().add(0, deleteType);
            pane.lookupButton(deleteType).addEventFilter(ActionEvent.ACTION, event -> {
                event.consume();
                attemptDelete();
            });
        }

        Button cancelButton = (Button) pane.lookupButton(cancelType);
        cancelButton.addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            attemptCancel();
        });
        cancelButton.setCancelButton(true);

        dialog.setOnCloseRequest(this::onCloseRequest);
        updateEditorUi();
        Platform.runLater(tagField::requestFocus);
    }

    private void configureTags() {
        tagField.setPromptText("输入标签后按 Enter");
        tagField.getStyleClass().add("bookmark-tag-field");
        tagField.setTooltip(UiSupport.tooltip("最多 5 个；每个 1～20 字；不能包含逗号或换行"));
        tagField.textProperty().addListener((observable, previous, current) -> {
            clearProblem();
            updateSuggestions(current);
        });
        // 在事件捕获阶段拦截 Enter，避免触发 Dialog 默认按钮"保存"
        tagField.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ENTER) {
                event.consume();
                addTypedTag();
            }
        });
        suggestions.setPrefHeight(120);
        suggestions.getStyleClass().add("bookmark-suggestions");
        suggestions.setVisible(false);
        suggestions.setManaged(false);
        suggestions.setOnMouseClicked(event -> {
            String selected = suggestions.getSelectionModel().getSelectedItem();
            if (selected != null) {
                tagField.setText(selected);
                addTypedTag();
                tagField.requestFocus();
            }
        });
        Runnable hideSuggestionsOnBlur = () -> Platform.runLater(() -> {
            if (!tagField.isFocused() && !suggestions.isFocused() && !suggestions.isHover()) {
                setSuggestionsShown(false);
            }
        });
        tagField.focusedProperty().addListener((observable, previous, focused) -> {
            if (!focused) {
                hideSuggestionsOnBlur.run();
            }
        });
        suggestions.focusedProperty().addListener((observable, previous, focused) -> {
            if (!focused) {
                hideSuggestionsOnBlur.run();
            }
        });
    }

    private void configureNote() {
        noteArea.setPrefRowCount(8);
        noteArea.setWrapText(true);
        noteArea.getStyleClass().add("bookmark-note");
        noteCount.getStyleClass().add("bookmark-note-count");
        noteCount.setMaxWidth(Double.MAX_VALUE);
        noteCount.setAlignment(Pos.CENTER_RIGHT);
        noteArea.setText(state.note());
        noteArea.textProperty().addListener((observable, previous, current) -> {
            state.setNote(current);
            clearProblem();
            updateEditorUi();
        });
    }

    private void addTypedTag() {
        if (tagField.getText().isBlank()) {
            clearProblem();
            return;
        }
        String problem = state.addTag(tagField.getText());
        if (problem != null) {
            showProblem(problem);
            return;
        }
        tagField.clear();
        clearProblem();
        updateEditorUi();
    }

    private void removeTag(int index) {
        state.removeTag(index);
        clearProblem();
        updateEditorUi();
        updateSuggestions(tagField.getText());
    }

    private void updateEditorUi() {
        tagPane.getChildren().clear();
        List<String> tags = state.tags();
        for (int i = 0; i < tags.size(); i++) {
            int index = i;
            Label label = new Label(tags.get(i));
            label.getStyleClass().add("bookmark-tag-label");
            Button remove = new Button("×");
            remove.getStyleClass().add("bookmark-tag-remove");
            remove.setTooltip(UiSupport.tooltip("删除标签“" + tags.get(i) + "”"));
            remove.setOnAction(event -> removeTag(index));
            HBox chip = new HBox(4, label, remove);
            chip.getStyleClass().add("bookmark-tag");
            chip.setAlignment(Pos.CENTER_LEFT);
            tagPane.getChildren().add(chip);
        }
        if (tags.isEmpty()) {
            Label empty = new Label("还没有标签");
            empty.getStyleClass().add("muted");
            tagPane.getChildren().add(empty);
        }
        tagField.setDisable(tags.size() >= BookmarkRules.MAX_TAGS);
        noteCount.setText(state.noteLength() + " / " + BookmarkRules.MAX_NOTE_LENGTH);
        noteCount.getStyleClass().remove("over-limit");
        if (state.noteLength() > BookmarkRules.MAX_NOTE_LENGTH) {
            noteCount.getStyleClass().add("over-limit");
        }
        dialog.getDialogPane().lookupButton(saveType).setDisable(!state.canSave());
    }

    private void updateSuggestions(String text) {
        String query = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
        if (query.isEmpty()) {
            suggestions.getItems().clear();
            setSuggestionsShown(false);
            return;
        }
        List<String> candidates = service.existingTags(draft.repoId()).stream()
                .filter(tag -> state.tags().stream().noneMatch(tag::equalsIgnoreCase))
                .filter(tag -> tag.toLowerCase(Locale.ROOT).contains(query))
                .limit(6)
                .toList();
        suggestions.getItems().setAll(candidates);
        setSuggestionsShown(!candidates.isEmpty());
    }

    private void setSuggestionsShown(boolean shown) {
        suggestions.setVisible(shown);
        suggestions.setManaged(shown);
    }

    /** 新建模式下即使空笔记也要保存以起标记作用；编辑模式下未改动时跳过无意义的重写与时间刷新。 */
    static boolean shouldPersistOnSave(boolean editing, BookmarkEditorState state) {
        return !editing || state.isDirty();
    }

    private void attemptSave() {
        String pending = tagField.getText();
        String pendingProblem = state.addPendingTag(pending);
        if (pendingProblem != null) {
            showProblem(pendingProblem);
            tagField.requestFocus();
            return;
        }
        if (pending != null && !pending.isBlank()) {
            tagField.clear();
            clearProblem();
            updateEditorUi();
        }
        String saveProblem = state.saveProblem();
        if (saveProblem != null) {
            showProblem(saveProblem);
            return;
        }
        if (!shouldPersistOnSave(editing, state)) {
            closingNormally = true;
            dialog.setResult(null);
            dialog.close();
            return;
        }
        if (!ensureWritable(READ_ONLY_SAVE_MESSAGE)) {
            return;
        }
        try {
            BookmarkService.SaveResult saved = service.saveEdits(draft, state.note(), state.tags());
            if (!saved.persisted()) {
                showProblem(READ_ONLY_SAVE_MESSAGE);
                return;
            }
            closeWith(new Result(Action.SAVED, saved.bookmark()));
        } catch (IllegalArgumentException e) {
            showProblem(e.getMessage());
        }
    }

    private void attemptDelete() {
        if (!ensureWritable(READ_ONLY_DELETE_MESSAGE)) {
            return;
        }
        Window owner = dialog.getDialogPane().getScene().getWindow();
        boolean confirmed = MessageDialog.confirm(owner, "删除书签",
                "将删除这次提交的书签、标签和全部笔记。此操作无法撤销。", "删除书签");
        if (!confirmed) {
            return;
        }
        try {
            BookmarkService.DeleteResult deleted = service.delete(draft.repoId(), draft.bookmarkId());
            if (!deleted.removed()) {
                showProblem("未找到要删除的书签（可能已被移除），请关闭后刷新列表重试。");
                return;
            }
            if (!deleted.persisted()) {
                showProblem(READ_ONLY_DELETE_MESSAGE);
                return;
            }
            closeWith(new Result(Action.DELETED, draft));
        } catch (IllegalArgumentException e) {
            showProblem(e.getMessage());
        }
    }

    private boolean ensureWritable(String readOnlyMessage) {
        if (!service.canPersist()) {
            showProblem(readOnlyMessage);
            return false;
        }
        return true;
    }

    private void attemptCancel() {
        if (state.isDirty() || !tagField.getText().isBlank()) {
            Window owner = dialog.getDialogPane().getScene().getWindow();
            boolean discard = MessageDialog.confirm(owner, "放弃未保存的修改？",
                    "这次修改的标签和笔记尚未保存。选择“放弃修改”后，内容会丢失。", "放弃修改");
            if (!discard) {
                return;
            }
        }
        closingNormally = true;
        dialog.setResult(null);
        dialog.close();
    }

    private void onCloseRequest(DialogEvent event) {
        if (closingNormally) {
            return;
        }
        event.consume();
        attemptCancel();
    }

    private void showProblem(String message) {
        problemLabel.setText(message == null || message.isBlank() ? "保存失败，请重试。" : message);
        problemLabel.setManaged(true);
        problemLabel.setVisible(true);
    }

    private void clearProblem() {
        problemLabel.setText("");
        problemLabel.setManaged(false);
        problemLabel.setVisible(false);
    }

    private void closeWith(Result result) {
        closingNormally = true;
        dialog.setResult(result);
        dialog.close();
    }

    private Optional<Result> showAndWait() {
        return dialog.showAndWait().filter(Objects::nonNull);
    }

    private String displaySubject() {
        return UiSupport.commitSubjectText(commit.subject(), false);
    }
}
