package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.service.RecentRepos;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextField;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * P1 右侧的"最近打开的仓库"列表（§2.2.1 ③④）。
 *
 * <p>置顶的在前、其余按最近打开时间倒序；右上角的输入框按名称或路径即时过滤；双击打开；
 * 右键提供打开、置顶 / 取消置顶、重命名、重新定位、从列表移除（T24）；底部显示"已显示 N / 10 条"，
 * 置顶的记录不计入上限。
 *
 * <p>路径已不存在的记录以灰色显示，前面加警告图标，右侧提供"重新定位…"按钮；双击这样的记录
 * 仍然进入打开流程，由校验链报告"路径不存在"。
 *
 * <p>规则本身由服务层算好（{@link RecentRepos.Listing}），本类只负责显示：过滤词一变就向服务层重新要一份，
 * 这样上限是在过滤之后才截断的，第 11 条起的仓库同样能被搜到。
 */
final class RecentReposView extends VBox {

    private static final DateTimeFormatter OPENED_AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final TextField filterField = new TextField();
    private final ListView<RepositoryRecord> list = new ListView<>();
    private final Label countLabel = new Label();
    private final RecentRepoActions actions;
    private final Function<String, RecentRepos.Listing> listing;
    /** 路径已失效的 repoId，由服务层在后台检查好；界面只读，不在渲染单元格时碰文件系统。 */
    private Set<String> missingRepoIds = Set.of();

    RecentReposView(RecentRepoActions actions, Function<String, RecentRepos.Listing> listing) {
        this.actions = Objects.requireNonNull(actions, "actions");
        this.listing = Objects.requireNonNull(listing, "listing");
        getStyleClass().add("recent-panel");
        setSpacing(10);

        Label title = new Label("最近打开的仓库");
        title.getStyleClass().add("section-title");

        filterField.setPromptText("按名称或路径筛选");
        filterField.getStyleClass().add("recent-filter");
        filterField.textProperty().addListener((observable, previous, current) -> refresh());

        Pane spacer = new Pane();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox header = new HBox(8, title, spacer, filterField);
        header.setAlignment(Pos.CENTER_LEFT);

        list.getStyleClass().add("gv-recent-list");
        list.setCellFactory(view -> new RecentRepoCell());
        list.setPlaceholder(emptyState());
        list.setMinHeight(0);
        VBox.setVgrow(list, Priority.ALWAYS);

        countLabel.getStyleClass().add("muted");
        countLabel.getStyleClass().add("recent-count");

        getChildren().addAll(header, list, countLabel);
        refresh();
    }

    /** 按当前过滤词向服务层重新要一份列表；记录变化（打开、置顶、重命名、重新定位）后也调用它。 */
    void refresh() {
        RecentRepos.Listing current = listing.apply(filterField.getText());
        list.setItems(FXCollections.observableArrayList(current.visible()));
        String text = "已显示 " + current.nonPinnedShown() + " / " + current.maxRecent() + " 条";
        if (current.nonPinnedTotal() > current.nonPinnedShown()) {
            text += "（共 " + current.nonPinnedTotal() + " 条未置顶）";
        }
        countLabel.setText(text);
    }

    /**
     * 更新"路径已失效"的记录集合：由 {@link MainWindow} 在后台检查完成后传入（§2.2.1 ③）。
     *
     * <p>不在这里调 {@code Files.isDirectory}：失效记录可能指向断开的网络盘，渲染时同步 stat
     * 会把整个窗口卡住；而且每次滚动、过滤重排都会重复检查。
     */
    void setMissingRepos(Set<String> repoIds) {
        this.missingRepoIds = Set.copyOf(repoIds);
        refresh();
    }

    private static Label emptyState() {
        Label label = new Label("还没有打开过仓库，可以把文件夹拖到左侧");
        label.getStyleClass().add("muted");
        label.setWrapText(true);
        label.setMaxWidth(320);
        return label;
    }

    /** 路径已不存在的记录：记录被手工改坏时同样按失效处理，避免整页崩掉。 */
    private boolean isMissing(RepositoryRecord record) {
        return missingRepoIds.contains(record.repoId());
    }

    /**
     * 两行显示：名称 + 路径；右侧是最近打开时间与上次的提交数。
     * 失效时右侧换成琥珀徽章与"重新定位…"，名称与路径保持原样，该条不隐藏。
     */
    private final class RecentRepoCell extends ListCell<RepositoryRecord> {

        private final Label avatar = new Label();
        private final Label warning = new Label("⚠ 路径失效 · 可重定位");
        private final Label name = new Label();
        private final Label path = new Label();
        private final Label openedAt = new Label();
        private final Label commitCount = new Label();
        private final Button relocateButton = new Button("重新定位…");
        /**
         * 置顶星标：独立节点而不是往名称前拼 "★ "。拼进文字会跟着名称一起被省略号截断、
         * 也压不掉（无法单独控色），issue 要求"清晰呈现置顶星标"（spec 6.3）。
         */
        private final Label pinStar = new Label("★ 置顶");
        // 星标是独立节点，名称加粗，对齐交给 .gv-recent-name-row 的 CSS 规则（spec §6.3）
        private final HBox nameRow = new HBox(8, name, pinStar);
        private final VBox left = new VBox(4, nameRow, path);
        private final VBox right = new VBox(4, warning, openedAt, commitCount, relocateButton);
        private final HBox row;

        private final MenuItem openItem = new MenuItem("打开");
        private final MenuItem pinItem = new MenuItem("置顶");
        private final MenuItem renameItem = new MenuItem("重命名…");
        private final MenuItem relocateItem = new MenuItem("重新定位…");
        private final MenuItem removeItem = new MenuItem("从列表移除…");
        private final ContextMenu menu = new ContextMenu(openItem, pinItem, renameItem, relocateItem,
                new SeparatorMenuItem(), removeItem);

        RecentRepoCell() {
            avatar.getStyleClass().add("gv-recent-avatar");
            avatar.setAlignment(Pos.CENTER);
            name.getStyleClass().add("recent-name");
            path.getStyleClass().addAll("mono", "muted", "recent-path");
            openedAt.getStyleClass().add("recent-meta");
            commitCount.getStyleClass().addAll("muted", "recent-meta");
            warning.getStyleClass().add("gv-badge-invalid");
            relocateButton.getStyleClass().add("recent-relocate");
            pinStar.getStyleClass().add("gv-pin-mark");
            nameRow.getStyleClass().add("gv-recent-name-row");
            pinStar.setMinWidth(Region.USE_PREF_SIZE);
            pinStar.setVisible(false);
            pinStar.setManaged(false);
            warning.setVisible(false);
            warning.setManaged(false);
            relocateButton.setVisible(false);
            relocateButton.setManaged(false);
            // 名称和路径可以压缩：窗口变窄时显示省略号，而不是把右侧的时间和按钮挤出面板。
            // prefWidth 设为 0 是关键——否则 ListCell 的首选宽度会跟着长名称一起涨，出现横向滚动条。
            name.setMinWidth(0);
            path.setMinWidth(0);
            name.setPrefWidth(0);
            path.setPrefWidth(0);
            name.setMaxWidth(Double.MAX_VALUE);
            path.setMaxWidth(Double.MAX_VALUE);
            // 名称行同样按 0 首选宽度参与压缩，星标占固定宽度、名称吃掉剩余空间
            HBox.setHgrow(name, Priority.ALWAYS);
            nameRow.setMinWidth(0);
            nameRow.setPrefWidth(0);
            nameRow.setMaxWidth(Double.MAX_VALUE);
            left.setMinWidth(0);
            left.setPrefWidth(0);

            right.setAlignment(Pos.CENTER_RIGHT);
            right.setMinWidth(Region.USE_PREF_SIZE);
            Pane spacer = new Pane();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            HBox.setHgrow(left, Priority.ALWAYS);
            // 间距与对齐由 .gv-recent-item 提供，这里只给四段排序（spec 6.3）
            row = new HBox(avatar, left, spacer, right);
            row.getStyleClass().add("gv-recent-item");

            setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2 && !isEmpty()) {
                    actions.open(getItem());
                }
            });
            // 右键先选中这一行，菜单里的操作才对应看得见的那条记录
            setOnContextMenuRequested(event -> {
                if (!isEmpty()) {
                    list.getSelectionModel().select(getIndex());
                }
            });

            openItem.setOnAction(event -> withItem(actions::open));
            pinItem.setOnAction(event -> withItem(record -> actions.setPinned(record, !record.pinned())));
            renameItem.setOnAction(event -> withItem(actions::rename));
            relocateItem.setOnAction(event -> withItem(actions::relocate));
            removeItem.setOnAction(event -> withItem(actions::remove));
            menu.setOnShowing(event -> {
                RepositoryRecord record = getItem();
                if (record != null) {
                    pinItem.setText(record.pinned() ? "取消置顶" : "置顶");
                }
            });
            relocateButton.setOnAction(event -> {
                withItem(actions::relocate);
                event.consume();
            });
        }

        private void withItem(Consumer<RepositoryRecord> action) {
            RepositoryRecord record = getItem();
            if (record != null) {
                action.accept(record);
            }
        }

        @Override
        protected void updateItem(RepositoryRecord record, boolean empty) {
            super.updateItem(record, empty);
            if (empty || record == null) {
                setGraphic(null);
                setContextMenu(null);
                getStyleClass().remove("is-invalidated");
                return;
            }
            boolean missing = isMissing(record);
            String displayName = record.displayName();
            avatar.setText(displayName == null || displayName.isBlank()
                    ? "G" : displayName.substring(0, 1).toUpperCase());
            name.setText(displayName);
            // 星标单独成节点：名称截断时它仍留在行首，颜色也不受名称文字色影响
            pinStar.setVisible(record.pinned());
            pinStar.setManaged(record.pinned());
            // 路径保持原样：失效与否由旁边的琥珀徽章说明，不再往路径里塞括号备注
            path.setText(record.path());
            openedAt.setText(OPENED_AT.format(record.lastOpenedAt()));

            warning.setVisible(missing);
            warning.setManaged(missing);
            relocateButton.setVisible(missing);
            relocateButton.setManaged(missing);
            // 失效时右侧改挂徽章与"重新定位…"，时间与提交数让位，避免把名称挤到只剩几个字
            openedAt.setVisible(!missing);
            openedAt.setManaged(!missing);
            commitCount.setVisible(!missing);
            commitCount.setManaged(!missing);
            if (!missing) {
                commitCount.setText(record.lastCommitCount() + " 次提交");
            }

            // 单元格会被复用：先清掉上一次的状态类，避免样式类越积越多
            getStyleClass().remove("is-invalidated");
            if (missing) {
                getStyleClass().add("is-invalidated");
            }
            setGraphic(row);
            setContextMenu(menu);
        }
    }
}
