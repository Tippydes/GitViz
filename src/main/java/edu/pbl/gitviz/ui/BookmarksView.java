package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitBookmark;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.service.BookmarkEntry;
import edu.pbl.gitviz.service.BookmarkQuery;
import edu.pbl.gitviz.service.TimeDisplay;
import javafx.beans.binding.Bindings;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * P6 书签笔记页（§2.2.5 ①②）：集中展示当前仓库的全部书签，可搜索、按标签筛选、排序。
 *
 * <p>卡片显示短哈希、提交标题、标签、笔记第一行、作者、提交时间与笔记更新时间；提交已不在历史中的
 * 书签以灰色虚线卡片标出"已失效"，仍用创建时的快照显示标题与作者。双击有效书签进入 P5（T12），
 * 双击失效书签由 {@code onDangling} 弹出 P9 说明与"保留 / 删除书签"（T23）；Enter 或右键"编辑…"
 * 打开 P7（T14）。
 *
 * <p>搜索、标签与排序由 {@link BookmarkQuery} 计算，本类只负责布局与交互。
 */
public final class BookmarksView extends VBox {

    private static final String NO_NOTE_TEXT = "（没有笔记）";
    private static final int NOTE_PREVIEW_LENGTH = 100;

    private final ObservableValue<TimeDisplay> timeDisplay;
    private final Consumer<CommitRecord> onOpenCommit;
    private final Consumer<BookmarkEntry> onEdit;
    private final Consumer<BookmarkEntry> onDangling;

    private final Label summaryLabel = new Label();
    private final TextField searchField = new TextField();
    private final FlowPane tagBar = new FlowPane(6, 6);
    private final ComboBox<BookmarkQuery.Sort> sortBox = new ComboBox<>();
    private final ListView<BookmarkEntry> list = new ListView<>();
    private final Label footerLabel = new Label();

    private List<BookmarkEntry> entries = List.of();
    private String selectedTag;
    /** 重建标签栏时忽略按钮事件，避免把"程序设置选中"当成用户点击。 */
    private boolean rebuildingTags;

    public BookmarksView(ObservableValue<TimeDisplay> timeDisplay,
                         Consumer<CommitRecord> onOpenCommit,
                         Consumer<BookmarkEntry> onEdit,
                         Consumer<BookmarkEntry> onDangling) {
        this.timeDisplay = Objects.requireNonNull(timeDisplay, "timeDisplay");
        this.onOpenCommit = Objects.requireNonNull(onOpenCommit, "onOpenCommit");
        this.onEdit = Objects.requireNonNull(onEdit, "onEdit");
        this.onDangling = Objects.requireNonNull(onDangling, "onDangling");

        getStyleClass().add("bookmarks-view");
        getChildren().addAll(createHeader(), createToolbar(), createTagBar(), createList(), createFooter());
        VBox.setVgrow(list, Priority.ALWAYS);
        configureKeyboardAndMouse();
        // 设置页切换时间格式或时区后，卡片上的提交时间与笔记更新时间要按新规则重绘（§3.4.2）
        this.timeDisplay.addListener((observable, previous, current) -> list.refresh());
        applyQuery();
    }

    /** 换仓库或书签被修改后刷新数据；尽量保持原选中项（按 bookmarkId 定位）。 */
    public void setEntries(List<BookmarkEntry> newEntries) {
        String selectedId = selectedBookmarkId();
        entries = List.copyOf(newEntries);
        // 原来选中的标签可能已经没有书签在用：回到"全部"，否则列表会空白且标签栏里找不到它
        if (selectedTag != null && allTags().stream().noneMatch(selectedTag::equalsIgnoreCase)) {
            selectedTag = null;
        }
        rebuildTagBar();
        applyQuery();
        restoreSelection(selectedId);
    }

    /** Ctrl+F：把光标移到搜索框并选中已有的关键词。 */
    public void focusSearch() {
        searchField.requestFocus();
        searchField.selectAll();
    }

    private HBox createHeader() {
        Label title = new Label("书签笔记");
        title.getStyleClass().add("section-title");
        summaryLabel.getStyleClass().add("muted");
        HBox header = new HBox(12, title, summaryLabel);
        header.setAlignment(Pos.BASELINE_LEFT);
        return header;
    }

    private HBox createToolbar() {
        searchField.setPromptText("搜索笔记和提交说明（Ctrl+F）");
        searchField.getStyleClass().add("bookmark-search");
        searchField.textProperty().addListener((observable, previous, current) -> applyQuery());
        HBox.setHgrow(searchField, Priority.ALWAYS);

        Label sortTitle = new Label("排序");
        sortTitle.getStyleClass().add("muted");
        sortBox.getItems().setAll(BookmarkQuery.Sort.values());
        sortBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(BookmarkQuery.Sort sort) {
                return sort == null ? "" : sort.label();
            }

            @Override
            public BookmarkQuery.Sort fromString(String text) {
                return null;
            }
        });
        sortBox.getSelectionModel().select(BookmarkQuery.Sort.UPDATED);
        sortBox.setOnAction(event -> applyQuery());

        HBox toolbar = new HBox(8, searchField, sortTitle, sortBox);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        toolbar.getStyleClass().add("bookmarks-toolbar");
        return toolbar;
    }

    private VBox createTagBar() {
        Label tagTitle = new Label("标签");
        tagTitle.getStyleClass().add("muted");
        tagBar.setAlignment(Pos.CENTER_LEFT);
        VBox box = new VBox(4, tagTitle, tagBar);
        box.getStyleClass().add("bookmarks-tag-bar");
        return box;
    }

    private ListView<BookmarkEntry> createList() {
        list.getStyleClass().add("bookmark-list");
        list.setCellFactory(view -> new BookmarkCell());
        list.setPlaceholder(emptyPlaceholder());
        return list;
    }

    private Node emptyPlaceholder() {
        Label title = new Label("这个仓库还没有书签");
        title.getStyleClass().add("empty-state-title");
        Label hint = new Label("在提交历史中选中一条提交，按 Ctrl+D 或右键“加入书签”，即可写下标签与笔记。");
        hint.getStyleClass().add("muted");
        hint.setWrapText(true);
        hint.setMaxWidth(460);
        VBox placeholder = new VBox(6, title, hint);
        placeholder.setAlignment(Pos.CENTER);
        return placeholder;
    }

    private Label createFooter() {
        footerLabel.getStyleClass().add("bookmarks-footer");
        return footerLabel;
    }

    private void configureKeyboardAndMouse() {
        // Enter 打开 P7（T14）；双击有效书签进 P5（T12），双击失效书签弹出说明（T23）
        list.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER) {
                BookmarkEntry selected = list.getSelectionModel().getSelectedItem();
                if (selected != null) {
                    event.consume();
                    onEdit.accept(selected);
                }
            }
        });
        list.setOnMouseClicked(event -> {
            if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2
                    && isOnCard(event)) {
                activate(list.getSelectionModel().getSelectedItem());
            }
        });
    }

    /** 双击空白处不应触发卡片动作：确认点击落在某个卡片上。 */
    private boolean isOnCard(MouseEvent event) {
        if (!(event.getTarget() instanceof Node target)) {
            return false;
        }
        for (Node node = target; node != null && node != list; node = node.getParent()) {
            if (node instanceof ListCell<?>) {
                return true;
            }
        }
        return false;
    }

    private void activate(BookmarkEntry entry) {
        if (entry == null) {
            return;
        }
        if (entry.valid()) {
            onOpenCommit.accept(entry.commit());
        } else {
            onDangling.accept(entry);
        }
    }

    private void rebuildTagBar() {
        rebuildingTags = true;
        try {
            tagBar.getChildren().clear();
            ToggleGroup group = new ToggleGroup();
            ToggleButton all = createTagButton("全部", null, group);
            all.setSelected(selectedTag == null);
            tagBar.getChildren().add(all);
            for (String tag : allTags()) {
                ToggleButton button = createTagButton(tag, tag, group);
                button.setSelected(selectedTag != null && selectedTag.equalsIgnoreCase(tag));
                tagBar.getChildren().add(button);
            }
            // 导航式单选：再次点击当前标签不会取消选中，否则列表会在"全部"与空结果之间跳
            group.selectedToggleProperty().addListener((observable, previous, current) -> {
                if (current == null && previous != null) {
                    previous.setSelected(true);
                }
            });
        } finally {
            rebuildingTags = false;
        }
    }

    private ToggleButton createTagButton(String label, String tag, ToggleGroup group) {
        ToggleButton button = new ToggleButton(label);
        button.setToggleGroup(group);
        button.getStyleClass().add("bookmark-tag-filter");
        button.setOnAction(event -> {
            if (rebuildingTags) {
                return;
            }
            selectedTag = tag;
            applyQuery();
        });
        return button;
    }

    /** 本仓库书签用到的全部标签，不区分大小写去重，保留首次出现的写法（与 P7 的提示一致）。 */
    private List<String> allTags() {
        Map<String, String> byKey = new LinkedHashMap<>();
        for (BookmarkEntry entry : entries) {
            for (String tag : entry.bookmark().tags()) {
                byKey.putIfAbsent(tag.toLowerCase(Locale.ROOT), tag);
            }
        }
        return byKey.values().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    private void applyQuery() {
        BookmarkQuery query = new BookmarkQuery(searchField.getText(), selectedTag, sortBox.getValue());
        List<BookmarkEntry> visible = query.apply(entries);
        list.getItems().setAll(visible);
        summaryLabel.setText("显示 " + visible.size() + " / " + entries.size() + " 条");
        int dangling = (int) entries.stream().filter(entry -> !entry.valid()).count();
        footerLabel.setText("共 " + entries.size() + " 条书签（" + dangling + " 条失效）");
        list.setPlaceholder(emptyPlaceholder());
    }

    private String selectedBookmarkId() {
        BookmarkEntry selected = list.getSelectionModel().getSelectedItem();
        return selected == null ? null : selected.bookmark().bookmarkId();
    }

    private void restoreSelection(String bookmarkId) {
        if (bookmarkId == null) {
            return;
        }
        for (BookmarkEntry entry : list.getItems()) {
            if (entry.bookmark().bookmarkId().equals(bookmarkId)) {
                list.getSelectionModel().select(entry);
                list.scrollTo(entry);
                return;
            }
        }
    }

    /**
     * 笔记预览：只取第一行，超过 {@code maxLength} 字时截断并加省略号（§2.2.5 ②）。
     * 空白笔记返回空串，由调用方显示占位提示。
     */
    static String notePreview(String note, int maxLength) {
        if (note == null || note.isBlank() || maxLength <= 0) {
            return "";
        }
        String text = note.strip();
        int lineEnd = text.length();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r') {
                lineEnd = i;
                break;
            }
        }
        String firstLine = text.substring(0, lineEnd).strip();
        return firstLine.length() <= maxLength ? firstLine : firstLine.substring(0, maxLength) + "…";
    }

    private final class BookmarkCell extends ListCell<BookmarkEntry> {

        BookmarkCell() {
            setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            ContextMenu menu = new ContextMenu();
            MenuItem viewCommit = new MenuItem("查看该提交");
            viewCommit.setOnAction(event -> {
                BookmarkEntry item = getItem();
                if (item != null && item.valid()) {
                    onOpenCommit.accept(item.commit());
                }
            });
            MenuItem edit = new MenuItem("编辑…");
            edit.setOnAction(event -> {
                BookmarkEntry item = getItem();
                if (item != null) {
                    onEdit.accept(item);
                }
            });
            menu.getItems().addAll(viewCommit, edit);
            contextMenuProperty().bind(
                    Bindings.when(emptyProperty()).then((ContextMenu) null).otherwise(menu));
            // 右键菜单作用于被点的那一行，先把它选中，避免"菜单是旧的、行已是新的"
            addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
                if (event.getButton() == MouseButton.SECONDARY && !isEmpty()) {
                    list.getSelectionModel().select(getItem());
                }
            });
        }

        @Override
        protected void updateItem(BookmarkEntry entry, boolean empty) {
            super.updateItem(entry, empty);
            if (empty || entry == null) {
                setGraphic(null);
            } else {
                setGraphic(createCard(entry));
            }
        }

        private Node createCard(BookmarkEntry entry) {
            CommitBookmark bookmark = entry.bookmark();
            TimeDisplay display = timeDisplay.getValue();

            Label hash = new Label(UiSupport.shortHash(bookmark.commitHash()));
            hash.getStyleClass().add("bookmark-card-hash");
            Label subject = new Label(entry.subject().isEmpty() ? "（无提交说明）" : entry.subject());
            subject.getStyleClass().add("bookmark-card-title");
            subject.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(subject, Priority.ALWAYS);
            if (entry.valid()) {
                subject.setTooltip(UiSupport.tooltip(entry.subject()));
            }

            HBox titleRow = new HBox(8, hash, subject);
            titleRow.setAlignment(Pos.CENTER_LEFT);
            if (!entry.valid()) {
                Label badge = new Label("已失效");
                badge.getStyleClass().add("bookmark-dangling-badge");
                badge.setTooltip(UiSupport.tooltip(
                        "这条书签指向的提交已不在当前历史中（可能被 rebase、reset 或 amend 改写）。\n"
                                + "卡片用创建书签时保存的快照显示标题、作者和时间，笔记仍然保留。\n"
                                + "双击可以查看说明，并决定保留还是删除。"));
                titleRow.getChildren().add(badge);
            }

            VBox card = new VBox(6, titleRow);
            card.getStyleClass().add("bookmark-card");
            card.setMaxWidth(Double.MAX_VALUE);
            if (!entry.valid()) {
                card.getStyleClass().add("dangling");
            }

            if (!bookmark.tags().isEmpty()) {
                FlowPane tags = new FlowPane(6, 4);
                for (String tag : bookmark.tags()) {
                    Label label = new Label(tag);
                    label.getStyleClass().add("bookmark-tag-label");
                    HBox chip = new HBox(label);
                    chip.getStyleClass().add("bookmark-tag");
                    tags.getChildren().add(chip);
                }
                card.getChildren().add(tags);
            }

            Label note = new Label(notePreview(bookmark.note(), NOTE_PREVIEW_LENGTH));
            note.getStyleClass().add("bookmark-card-note");
            if (note.getText().isEmpty()) {
                note.setText(NO_NOTE_TEXT);
                note.getStyleClass().add("muted");
            } else {
                note.setTooltip(UiSupport.tooltip(bookmark.note()));
            }
            card.getChildren().add(note);

            FlowPane meta = new FlowPane(12, 2);
            meta.getStyleClass().add("bookmark-card-meta");
            meta.getChildren().addAll(
                    new Label("作者：" + entry.author()),
                    new Label("提交：" + display.formatSnapshot(bookmark.commitTimeSnapshot())),
                    new Label("笔记更新：" + display.formatSnapshot(bookmark.updatedAt())));
            card.getChildren().add(meta);
            return card;
        }
    }
}
