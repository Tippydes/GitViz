package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.service.RecentRepos;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * P1 欢迎页（§2.2.1）。
 *
 * <p>本 ticket 实现：路径输入框与"打开"按钮、右侧的最近仓库列表、底部版本与数据目录。
 * Git 环境状态、拖放与目录选择器由 #2、#6 加入。
 */
public final class WelcomeView extends BorderPane {

    private final TextField pathField = new TextField();
    private final RecentReposView recentRepos;

    /**
     * @param onOpen             用路径打开仓库
     * @param onOpenRecent       双击最近仓库打开
     * @param dataDirectory      数据目录，显示在页面底部
     * @param onOpenDataDirectory 点击数据目录时执行（由调用方放到后台线程）
     * @param recentListing      按过滤词取最近仓库列表；规则由服务层计算
     */
    public WelcomeView(Consumer<String> onOpen, Consumer<RepositoryRecord> onOpenRecent, Path dataDirectory,
                       Runnable onOpenDataDirectory, Function<String, RecentRepos.Listing> recentListing) {
        Objects.requireNonNull(onOpen, "onOpen");
        getStyleClass().add("welcome-view");
        recentRepos = new RecentReposView(Objects.requireNonNull(onOpenRecent, "onOpenRecent"), recentListing);

        Label title = new Label("Git 提交历史可视化与仓库分析工具");
        title.getStyleClass().add("welcome-title");
        Label subtitle = new Label("选择一个本地 Git 仓库，查看它的提交历史");
        subtitle.getStyleClass().add("welcome-subtitle");

        Label pathLabel = new Label("仓库路径");
        pathLabel.getStyleClass().add("field-label");
        pathField.setPromptText("输入或粘贴仓库根目录的路径，例如 D:\\pbl\\git-visualizer");
        HBox.setHgrow(pathField, Priority.ALWAYS);

        Button openButton = new Button("打开");
        openButton.disableProperty().bind(Bindings.createBooleanBinding(
                () -> pathField.getText() == null || pathField.getText().isBlank(), pathField.textProperty()));
        // 回车（TextField 的 onAction）和"打开"按钮走同一个入口；不用 defaultButton，避免同一次回车触发两次
        Runnable submit = () -> {
            if (!pathField.getText().isBlank()) {
                onOpen.accept(pathField.getText());
            }
        };
        pathField.setOnAction(event -> submit.run());
        openButton.setOnAction(event -> submit.run());

        HBox inputRow = new HBox(8, pathField, openButton);
        inputRow.setAlignment(Pos.CENTER_LEFT);

        VBox card = new VBox(8, pathLabel, inputRow);
        card.getStyleClass().add("welcome-card");
        card.setMaxWidth(Double.MAX_VALUE);

        VBox openColumn = new VBox(24, new VBox(6, title, subtitle), card);
        openColumn.setAlignment(Pos.TOP_LEFT);
        openColumn.setMinWidth(360);
        HBox.setHgrow(openColumn, Priority.ALWAYS);

        VBox recentPanel = recentRepos;
        recentPanel.setMinWidth(320);
        recentPanel.setPrefWidth(420);
        HBox.setHgrow(recentPanel, Priority.ALWAYS);

        HBox columns = new HBox(28, openColumn, recentPanel);
        columns.setAlignment(Pos.TOP_LEFT);

        setCenter(columns);
        setBottom(createFooter(dataDirectory, onOpenDataDirectory));
    }

    /** 按当前过滤词刷新右侧列表；回到 P1 或打开仓库成功后调用。 */
    public void refreshRecent() {
        recentRepos.refresh();
    }

    public void focusPathField() {
        Platform.runLater(pathField::requestFocus);
    }

    /** 底部：程序版本与数据目录位置（§2.2.1 ⑤）。 */
    private HBox createFooter(Path dataDirectory, Runnable onOpenDataDirectory) {
        Label version = new Label("版本 " + AppInfo.VERSION);
        version.getStyleClass().add("muted");

        Label separator = new Label("·");
        separator.getStyleClass().add("muted");

        Label dataLabel = new Label("数据目录");
        dataLabel.getStyleClass().add("muted");

        Hyperlink dataLink = new Hyperlink(dataDirectory.toString());
        dataLink.getStyleClass().add("footer-link");
        dataLink.setOnAction(event -> onOpenDataDirectory.run());

        HBox footer = new HBox(8, version, separator, dataLabel, dataLink);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.getStyleClass().add("welcome-footer");
        return footer;
    }
}
