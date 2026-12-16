package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.BookmarkRules;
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
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * P6 书签笔记页（§2.2.5 ①②）：集中展示当前仓库的全部书签，可搜索、按标签筛选、排序。
 *
 * <p>卡片显示短哈希、提交标题、标签、笔记第一行、作者、提交时间与笔记更新时间；提交已不在历史中的
 * 书签以警告虚线卡片（{@code .is-invalidated}）标出"已失效"，仍用创建时的快照显示标题与作者。
 * 双击有效书签进入 P5（T12），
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
    /** 只显示提交仍在当前历史中的书签；失效书签默认仍然列出（§2.2.5 ②、issue #65）。 */
    private final ToggleButton onlyValidToggle = new ToggleButton("仅看有效书签");
    private final ListView<BookmarkEntry> list = new ListView<>();
    private final Label footerLabel = new Label();
    /** 两种空状态各建一次：每敲一个字都重建占位节点没有意义，也会让滚动位置与焦点闪一下。 */
    private final Label noMatchHintLabel = new Label(noMatchHint(false));
    private final Node noBookmarksPlaceholder = createNoBookmarksPlaceholder();
    private final Node noMatchPlaceholder = createNoMatchPlaceholder();

    private List<BookmarkEntry> entries = List.of();
    private AuthorColors authorColors = AuthorColors.EMPTY;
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

        getStyleClass().add("gv-bookmarks-view");
        VBox filterCard = new VBox(8, createToolbar(), createTagBar());
        filterCard.getStyleClass().addAll("gv-card", "gv-bookmarks-filter");
        getChildren().addAll(createHeader(), filterCard, createList(), createFooter());
        VBox.setVgrow(list, Priority.ALWAYS);
        configureKeyboardAndMouse();
        // 设置页切换时间格式或时区后，卡片上的提交时间与笔记更新时间要按新规则重绘（§3.4.2）
        this.timeDisplay.addListener((observable, previous, current) -> list.refresh());
        applyQuery();
    }

    /** 同步当前仓库提交人配色，使书签卡片的作者指示圆点与 P3/P4 同色。 */
    void setAuthorColors(AuthorColors colors) {
        this.authorColors = Objects.requireNonNull(colors, "colors");
        list.refresh();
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
        tagBar.setMaxWidth(Double.MAX_VALUE);
        onlyValidToggle.getStyleClass().add("gv-only-valid-toggle");
        onlyValidToggle.setMinWidth(Region.USE_PREF_SIZE);
        onlyValidToggle.setOnAction(event -> applyQuery());
        HBox filterRow = new HBox(8, tagBar, onlyValidToggle);
        filterRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(tagBar, Priority.ALWAYS);
        VBox box = new VBox(4, tagTitle, filterRow);
        box.getStyleClass().add("bookmarks-tag-bar");
        return box;
    }

    private ListView<BookmarkEntry> createList() {
        list.getStyleClass().add("bookmark-list");
        list.setCellFactory(view -> new BookmarkCell());
        list.setPlaceholder(noBookmarksPlaceholder);
        return list;
    }

    /** 仓库一条书签都没有时的引导。 */
    private Node createNoBookmarksPlaceholder() {
        return placeholder("这个仓库还没有书签",
                "在提交历史中选中一条提交，按 Ctrl+D 或右键“加入书签”，即可写下标签与笔记。");
    }

    /** 有书签、只是当前搜索/标签条件筛不出结果时的提示。 */
    private Node createNoMatchPlaceholder() {
        noMatchHintLabel.getStyleClass().add("muted");
        noMatchHintLabel.setWrapText(true);
        noMatchHintLabel.setMaxWidth(460);
        return placeholder("没有符合条件的书签", noMatchHintLabel);
    }

    private Node placeholder(String titleText, String hintText) {
        Label hint = new Label(hintText);
        hint.getStyleClass().add("muted");
        hint.setWrapText(true);
        hint.setMaxWidth(460);
        return placeholder(titleText, hint);
    }

    private Node placeholder(String titleText, Label hint) {
        Label title = new Label(titleText);
        title.getStyleClass().add("empty-state-title");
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

    /**
     * 双击空白处不应触发卡片动作：确认点击落在某个真实卡片上。
     *
     * <p>{@code ListView} 的空白区域填充的是一格{@code isEmpty()} 为 true 的 {@code ListCell}，
     * 只判断 {@code instanceof ListCell} 会把卡片下方的空白也算成卡片。
     */
    private boolean isOnCard(MouseEvent event) {
        if (!(event.getTarget() instanceof Node target)) {
            return false;
        }
        for (Node node = target; node != null && node != list; node = node.getParent()) {
            if (node instanceof ListCell<?> cell) {
                return !cell.isEmpty();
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
            UiSupport.keepOneSelected(group);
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

    /** 本仓库书签用到的全部标签（与 P7 的输入提示同一条去重/排序规则）。 */
    private List<String> allTags() {
        List<String> tags = new ArrayList<>();
        for (BookmarkEntry entry : entries) {
            tags.addAll(entry.bookmark().tags());
        }
        return BookmarkRules.distinctSortedTags(tags);
    }

    private void applyQuery() {
        BookmarkQuery query = new BookmarkQuery(searchField.getText(), selectedTag, sortBox.getValue());
        boolean onlyValid = onlyValidToggle.isSelected();
        List<BookmarkEntry> visible = query.apply(visibleEntries(entries, onlyValid));
        list.getItems().setAll(visible);
        summaryLabel.setText("显示 " + visible.size() + " / " + entries.size() + " 条");
        int dangling = (int) entries.stream().filter(entry -> !entry.valid()).count();
        footerLabel.setText("共 " + entries.size() + " 条书签（" + dangling + " 条失效）");
        noMatchHintLabel.setText(noMatchHint(onlyValid));
        // 仓库本来就没有书签，才提示"去提交历史里加一条"；只是筛不出结果时要说清是条件的问题，
        // 否则底部写着"共 N 条书签"、中间却说"这个仓库还没有书签"（§2.2.5 ②）
        list.setPlaceholder(entries.isEmpty() ? noBookmarksPlaceholder : noMatchPlaceholder);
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

    /**
     * 筛不出结果时的提示文案：打开"仅看有效书签"后失效书签被隐藏，必须告诉用户先关掉开关，
     * 而不只是让他换关键词（§2.2.5 ②、初学者文案要求见 {@code AGENTS.md}）。
     */
    static String noMatchHint(boolean onlyValid) {
        if (onlyValid) {
            return "当前只显示有效书签，关闭“仅看有效书签”即可查看失效书签；"
                    + "也可以换个关键词，或点标签栏的“全部”。";
        }
        return "换个关键词，或点标签栏的“全部”看所有书签。";
    }

    /**
     * "仅看有效书签"开关的视图层过滤（§2.2.5 ②、issue #65）。
     *
     * <p>只决定列不列出，不删除任何记录：关掉开关后失效书签立即回到列表。过滤放在界面层是
     * 有意的——{@link BookmarkQuery} 与 {@code BookmarkService} 的检索/持久化语义不因这个
     * 显示开关而改变（issue 的"不改动 BookmarkService"）。
     *
     * @param entries  全部书签
     * @param onlyValid 是否只保留提交仍在当前历史中的书签
     */
    static List<BookmarkEntry> visibleEntries(List<BookmarkEntry> entries, boolean onlyValid) {
        Objects.requireNonNull(entries, "entries");
        if (!onlyValid) {
            return List.copyOf(entries);
        }
        List<BookmarkEntry> valid = new ArrayList<>(entries.size());
        for (BookmarkEntry entry : entries) {
            if (entry.valid()) {
                valid.add(entry);
            }
        }
        return List.copyOf(valid);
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
            // 失效书签没有可查看的提交：菜单项灰掉，而不是让人点一下发现没反应
            viewCommit.disableProperty().bind(Bindings.createBooleanBinding(
                    () -> {
                        BookmarkEntry item = getItem();
                        return item == null || !item.valid();
                    }, itemProperty()));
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
            Label subject = new Label(UiSupport.commitSubjectText(entry.subject(), false));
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
            card.getStyleClass().add("gv-bookmark-card");
            card.setMaxWidth(Double.MAX_VALUE);
            if (!entry.valid()) {
                // 失效书签用语义状态类（spec §6.7），快照入口与编辑/跳转按钮都保留
                card.getStyleClass().add("is-invalidated");
            }

            if (!bookmark.tags().isEmpty()) {
                FlowPane tags = new FlowPane(6, 4);
                for (String tag : bookmark.tags()) {
                    Label label = new Label(tag);
                    label.getStyleClass().add("bookmark-tag-label");
                    HBox chip = new HBox(label);
                    chip.getStyleClass().add("gv-tag");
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

            String authorColor = entry.commit() != null
                    ? authorColors.styleClassFor(entry.commit())
                    : authorColors.styleClassFor("", entry.author());
            HBox authorMeta = new HBox(4, UiSupport.authorDot(authorColor), new Label("作者：" + entry.author()));
            authorMeta.setAlignment(Pos.CENTER_LEFT);
            FlowPane meta = new FlowPane(12, 2);
            meta.getStyleClass().add("bookmark-card-meta");
            meta.getChildren().addAll(
                    authorMeta,
                    new Label("提交：" + display.formatSnapshot(bookmark.commitTimeSnapshot())),
                    new Label("笔记更新：" + display.formatSnapshot(bookmark.updatedAt())));
            card.getChildren().add(meta);
            return card;
        }
    }
}
