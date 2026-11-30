package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.service.RecentRepos;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * P1 右侧的"最近打开的仓库"列表（§2.2.1 ③）。
 *
 * <p>置顶的在前、其余按最近打开时间倒序；右上角的输入框按名称或路径即时过滤；双击打开；
 * 底部显示"已显示 N / 10 条"，置顶的记录不计入上限。
 * 右键菜单（置顶、重命名、重新定位、移除）与失效路径的显示由 #6、#20 加入。
 */
final class RecentReposView extends VBox {

    private static final DateTimeFormatter OPENED_AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final TextField filterField = new TextField();
    private final ListView<RepositoryRecord> list = new ListView<>();
    private final Label countLabel = new Label();
    private final Consumer<RepositoryRecord> onOpen;

    private List<RepositoryRecord> records = List.of();

    RecentReposView(Consumer<RepositoryRecord> onOpen) {
        this.onOpen = Objects.requireNonNull(onOpen, "onOpen");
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

        list.getStyleClass().add("recent-list");
        list.setCellFactory(view -> new RecentRepoCell());
        list.setPlaceholder(emptyState());
        VBox.setVgrow(list, Priority.ALWAYS);

        countLabel.getStyleClass().add("muted");
        countLabel.getStyleClass().add("recent-count");

        getChildren().addAll(header, list, countLabel);
    }

    /** 用最新的仓库记录重建列表；过滤文字保持不变。 */
    void setRecords(List<RepositoryRecord> records) {
        this.records = List.copyOf(records);
        refresh();
    }

    private void refresh() {
        RecentRepos.Listing listing =
                RecentRepos.visible(records, RecentRepos.DEFAULT_MAX_RECENT, filterField.getText());
        list.setItems(FXCollections.observableArrayList(listing.visible()));
        String text = "已显示 " + listing.nonPinnedShown() + " / " + listing.maxRecent() + " 条";
        if (listing.nonPinnedTotal() > listing.nonPinnedShown()) {
            text += "（共 " + listing.nonPinnedTotal() + " 条未置顶）";
        }
        countLabel.setText(text);
    }

    private static Label emptyState() {
        Label label = new Label("还没有打开过仓库，可以把文件夹拖到左侧");
        label.getStyleClass().add("muted");
        label.setWrapText(true);
        label.setMaxWidth(320);
        return label;
    }

    /** 两行显示：名称 + 路径；右侧是最近打开时间与上次的提交数。 */
    private final class RecentRepoCell extends ListCell<RepositoryRecord> {

        private final Label name = new Label();
        private final Label path = new Label();
        private final Label openedAt = new Label();
        private final Label commitCount = new Label();
        private final VBox left = new VBox(2, name, path);
        private final VBox right = new VBox(2, openedAt, commitCount);
        private final HBox row;

        RecentRepoCell() {
            name.getStyleClass().add("recent-name");
            path.getStyleClass().addAll("muted", "recent-path");
            openedAt.getStyleClass().add("recent-meta");
            commitCount.getStyleClass().addAll("muted", "recent-meta");
            right.setAlignment(Pos.CENTER_RIGHT);
            Pane spacer = new Pane();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            HBox.setHgrow(left, Priority.ALWAYS);
            row = new HBox(12, left, spacer, right);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add("recent-row");
            setOnMouseClicked(event -> {
                if (event.getClickCount() == 2 && !isEmpty()) {
                    onOpen.accept(getItem());
                }
            });
        }

        @Override
        protected void updateItem(RepositoryRecord record, boolean empty) {
            super.updateItem(record, empty);
            if (empty || record == null) {
                setGraphic(null);
                return;
            }
            name.setText(record.pinned() ? "★ " + record.displayName() : record.displayName());
            path.setText(record.path());
            openedAt.setText(OPENED_AT.format(record.lastOpenedAt()));
            commitCount.setText(record.lastCommitCount() + " 次提交");
            setGraphic(row);
        }
    }
}
