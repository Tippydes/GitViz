package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.AppSettings;
import edu.pbl.gitviz.model.DateTimeFormats;
import edu.pbl.gitviz.model.StyleMode;
import edu.pbl.gitviz.model.Theme;
import edu.pbl.gitviz.model.ThemePalette;
import edu.pbl.gitviz.model.TimeZoneMode;
import edu.pbl.gitviz.service.CacheClearResult;
import edu.pbl.gitviz.service.CacheUsage;
import edu.pbl.gitviz.service.PersistenceService;
import edu.pbl.gitviz.service.RepositoryRegistry;
import edu.pbl.gitviz.service.git.GitEnvironment;
import edu.pbl.gitviz.service.git.GitException;
import edu.pbl.gitviz.service.git.GitService;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.concurrent.Task;
import javafx.event.ActionEvent;
import javafx.geometry.HPos;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Control;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Window;
import javafx.util.Duration;
import javafx.util.StringConverter;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * P8 设置对话框（§2.2.7(a)）：四个分组——常规、Git 环境、差异显示、缓存与数据。
 *
 * <p>对话框只改<b>副本</b>：{@link AppSettings} 不可变，除外观四项（主题、视觉风格、主题色板、界面字号）
 * 通过 {@link Appearance} 即时预览外，其余控件里的值在点"保存"之前不影响界面（T18）。
 * 点"取消"或关闭窗口时由 {@link MainWindow} 还原预览前的外观。点"保存"时逐项校验，任何一项不合法就红框提示
 * 并禁用保存（T19）；"恢复默认"只重置控件，仍需保存。"立即清除全部缓存"是唯一例外：
 * P9 确认后马上执行，不等待保存（§2.2.7 ④）。
 */
final class SettingsDialog {

    /** 打开时聚焦的分组：P1 的 Git 胶囊与 P9 的"打开设置"直接进入"Git 环境"。 */
    enum Section {
        GENERAL, GIT
    }

    private final Dialog<AppSettings> dialog = new Dialog<>();
    private final AppSettings current;
    private final Consumer<AppSettings> previewListener;

    private final ComboBox<Theme> themeBox = new ComboBox<>();
    private final ComboBox<StyleMode> styleBox = new ComboBox<>();
    private final ComboBox<ThemePalette> paletteBox = new ComboBox<>();
    private final Spinner<Integer> fontSpinner = new Spinner<>();
    private final ComboBox<String> patternBox = new ComboBox<>();
    private final ComboBox<TimeZoneMode> zoneBox = new ComboBox<>();
    private final Spinner<Integer> recentSpinner = new Spinner<>();
    private final TextField gitField = new TextField();
    private final Label gitHint = new Label();
    private final Label fontHint = new Label();
    private final Label recentHint = new Label();
    private final Label detectResult = new Label();
    private final Button detectButton = new Button("检测");

    // 差异显示（§2.2.7 ③）
    private final Spinner<Integer> diffFontSpinner = new Spinner<>();
    private final Spinner<Integer> contextLinesSpinner = new Spinner<>();
    private final CheckBox ignoreWhitespaceCheck = new CheckBox("默认忽略空白变化");
    private final Spinner<Integer> largeDiffSpinner = new Spinner<>();
    private final Label diffFontHint = new Label();
    private final Label contextLinesHint = new Label();
    private final Label largeDiffHint = new Label();

    // 缓存与数据（§2.2.7 ④）
    private final CheckBox cacheEnabledCheck = new CheckBox("启用分析缓存");
    private final Label cacheUsageLabel = new Label();
    private final Label cacheStatusLabel = new Label();
    private final Button clearCacheButton = new Button("立即清除全部缓存…");
    private final Hyperlink openDataDirectoryLink = new Hyperlink("打开数据目录");

    private final RepositoryRegistry registry;
    private final PersistenceService persistence;
    private final Executor background;
    private Button saveButton;

    /** 最后一次统计到的占用，清除确认框里要说明"将删除多少"。 */
    private CacheUsage lastUsage = new CacheUsage(0, 0);
    /** 对话框关闭后丢弃仍在路上的后台回调，避免往已销毁的控件写文字。 */
    private boolean closed;
    /** 程序化装载控件值时置位，避免把初始值触发成用户预览。 */
    private boolean suppressPreview;

    /** git 路径的文件系统校验状态；只有语法检查在 FX 线程上做（见 {@link #gitPathProblem()}）。 */
    private enum GitPathState {
        /** 留空：从 PATH 查找，不需要检查。 */
        BLANK,
        /** 后台正在检查。 */
        CHECKING,
        /** 已确认是可执行文件。 */
        VALID,
        /** 检查失败，原因在 {@link #gitPathIssue}。 */
        INVALID
    }

    private final ObjectProperty<GitPathState> gitPathState = new SimpleObjectProperty<>(GitPathState.BLANK);
    private final StringProperty gitPathIssue = new SimpleStringProperty();
    /** 打字时不要每敲一个字就去碰磁盘：停手一小会儿再检查。 */
    private final PauseTransition gitCheckDebounce = new PauseTransition(Duration.millis(250));
    /** 每发起一次检查就加一，用来丢弃过时的结果。 */
    private int gitCheckGeneration;
    /** 每发起一次版本检测（或重置/关窗）就加一，避免旧结果覆写已清空的提示。 */
    private int detectGeneration;

    private SettingsDialog(AppSettings current, RepositoryRegistry registry, PersistenceService persistence,
                           Executor background, Consumer<AppSettings> previewListener) {
        this.current = Objects.requireNonNull(current, "current");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.persistence = Objects.requireNonNull(persistence, "persistence");
        this.background = Objects.requireNonNull(background, "background");
        this.previewListener = Objects.requireNonNull(previewListener, "previewListener");
    }

    /**
     * 打开对话框并等待用户选择。
     *
     * @return 用户点"保存"且校验通过时为新设置；取消、关闭或按 Esc 时为空
     */
    static Optional<AppSettings> show(Window owner, AppSettings current, Section section,
                                      RepositoryRegistry registry, PersistenceService persistence,
                                      Executor background, Consumer<AppSettings> previewListener) {
        return new SettingsDialog(current, registry, persistence, background, previewListener)
                .open(owner, section);
    }

    private Optional<AppSettings> open(Window owner, Section section) {
        dialog.initOwner(owner);
        dialog.initModality(Modality.APPLICATION_MODAL);
        dialog.setTitle("设置");
        dialog.setResizable(true);

        DialogPane pane = dialog.getDialogPane();
        pane.setPrefWidth(640);
        Appearance.style(pane);
        pane.setContent(buildContent());

        ButtonType reset = new ButtonType("恢复默认", ButtonData.OTHER);
        ButtonType cancel = new ButtonType("取消", ButtonData.CANCEL_CLOSE);
        ButtonType save = new ButtonType("保存", ButtonData.OK_DONE);
        pane.getButtonTypes().addAll(reset, cancel, save);
        saveButton = (Button) pane.lookupButton(save);
        saveButton.setDefaultButton(true);
        saveButton.disableProperty().bind(
                javafx.beans.binding.Bindings.createBooleanBinding(this::hasProblem,
                        gitField.textProperty(),
                        fontSpinner.getEditor().textProperty(),
                        recentSpinner.getEditor().textProperty(),
                        diffFontSpinner.getEditor().textProperty(),
                        contextLinesSpinner.getEditor().textProperty(),
                        largeDiffSpinner.getEditor().textProperty(),
                        gitPathState,
                        gitPathIssue));

        // "恢复默认"不能关掉对话框：在按钮自己的处理器之前吃掉事件
        Button resetButton = (Button) pane.lookupButton(reset);
        resetButton.addEventFilter(ActionEvent.ACTION, event -> {
            restoreDefaults();
            event.consume();
        });

        dialog.setResultConverter(type -> type == save ? buildSettings() : null);

        // 输入一变就更新红框与提示；保存按钮的可用性由上面的绑定控制
        for (Spinner<Integer> spinner : List.of(
                fontSpinner, recentSpinner, diffFontSpinner, contextLinesSpinner, largeDiffSpinner)) {
            spinner.getEditor().textProperty().addListener((observable, previous, value) -> {
                refreshValidity();
                if (spinner == fontSpinner) {
                    previewAppearance();
                }
            });
        }
        themeBox.valueProperty().addListener((observable, previous, value) -> previewAppearance());
        styleBox.valueProperty().addListener((observable, previous, value) -> previewAppearance());
        paletteBox.valueProperty().addListener((observable, previous, value) -> previewAppearance());
        gitField.textProperty().addListener((observable, previous, value) -> scheduleGitPathCheck());

        loadValues(current);
        refreshValidity();
        // 打开对话框时统计一次缓存占用（§2.2.7 ④）：大目录不能卡住界面，放后台算
        refreshCacheUsage();
        if (section == Section.GIT) {
            Platform.runLater(gitField::requestFocus);
        }
        Optional<AppSettings> result = dialog.showAndWait();
        // 关掉对话框后不要再让排队的检查跑起来，也丢弃尚未返回的异步回调
        closed = true;
        gitCheckDebounce.stop();
        gitCheckGeneration++;
        detectGeneration++;
        return result;
    }

    private Node buildContent() {
        TitledPane general = new TitledPane("常规", buildGeneralGrid());
        general.setCollapsible(false);
        TitledPane git = new TitledPane("Git 环境", buildGitGrid());
        git.setCollapsible(false);
        TitledPane diff = new TitledPane("差异显示", buildDiffGrid());
        diff.setCollapsible(false);
        TitledPane cache = new TitledPane("缓存与数据", buildCacheGrid());
        cache.setCollapsible(false);

        VBox content = new VBox(12, general, git, diff, cache);
        content.setPadding(new Insets(4, 0, 0, 0));
        // 四组在小屏上会超出对话框高度：放进滚动区，保证底部的保存按钮始终能点到
        ScrollPane scroll = new ScrollPane(content);
        scroll.getStyleClass().add("settings-scroll");
        scroll.setFitToWidth(true);
        scroll.setPrefViewportHeight(560);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        return scroll;
    }

    private GridPane buildGeneralGrid() {
        themeBox.getItems().setAll(Theme.values());
        themeBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(Theme theme) {
                return theme == null ? "" : theme.label();
            }

            @Override
            public Theme fromString(String text) {
                return null;
            }
        });
        themeBox.setMaxWidth(Double.MAX_VALUE);

        styleBox.getItems().setAll(StyleMode.values());
        styleBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(StyleMode mode) {
                return mode == null ? "" : mode.label();
            }

            @Override
            public StyleMode fromString(String text) {
                return null;
            }
        });
        styleBox.setMaxWidth(Double.MAX_VALUE);

        paletteBox.getItems().setAll(ThemePalette.values());
        paletteBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(ThemePalette palette) {
                return palette == null ? "" : palette.label();
            }

            @Override
            public ThemePalette fromString(String text) {
                return null;
            }
        });
        paletteBox.setMaxWidth(Double.MAX_VALUE);

        configureIntSpinner(fontSpinner, fontHint,
                AppSettings.MIN_FONT_SIZE, AppSettings.MAX_FONT_SIZE, AppSettings.DEFAULT_FONT_SIZE, 1, 110,
                "可直接输入 " + AppSettings.MIN_FONT_SIZE + "～" + AppSettings.MAX_FONT_SIZE + " 之间的整数");

        patternBox.getItems().setAll(DateTimeFormats.PRESETS);
        patternBox.setMaxWidth(Double.MAX_VALUE);

        zoneBox.getItems().setAll(TimeZoneMode.values());
        zoneBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(TimeZoneMode mode) {
                return mode == null ? "" : (mode == TimeZoneMode.COMMIT ? "提交者时区" : "本机时区");
            }

            @Override
            public TimeZoneMode fromString(String text) {
                return null;
            }
        });
        zoneBox.setMaxWidth(Double.MAX_VALUE);

        configureIntSpinner(recentSpinner, recentHint,
                AppSettings.MIN_RECENT_REPOS, AppSettings.MAX_RECENT_REPOS, AppSettings.DEFAULT_RECENT_REPOS, 1, 110,
                null);

        GridPane grid = grid();
        addRow(grid, 0, "主题", themeBox, hint("浅色 / 跟随系统 / 深色"));
        addRow(grid, 1, "视觉风格", styleBox, hint("M3 标准 / 高表现力：高表现力放大圆角，主按钮与筛选胶囊采用全圆角"));
        addRow(grid, 2, "主题色板", paletteBox, hint("四套预设只换主色，新增绿 / 删除红 / 警告琥珀保持不变"));
        addRow(grid, 3, "界面字号", fontSpinner, fontHint);
        addRow(grid, 4, "时间格式", patternBox, hint("只能从预设列表中选择"));
        addRow(grid, 5, "时间显示方式", zoneBox, hint("提交者时区（与 git log 输出一致）/ 本机时区（按当前电脑换算）"));
        addRow(grid, 6, "最近仓库数", recentSpinner, recentHint);
        return grid;
    }

    private GridPane buildGitGrid() {
        gitField.setPromptText("留空表示从系统 PATH 查找 git");
        HBox.setHgrow(gitField, Priority.ALWAYS);

        Button browse = new Button("浏览…");
        browse.setOnAction(event -> chooseExecutable());

        detectButton.setTooltip(new Tooltip("用上面指定的程序执行 git --version"));
        detectButton.setOnAction(event -> detectGit());

        HBox fieldRow = new HBox(8, gitField, browse);
        fieldRow.setAlignment(Pos.CENTER_LEFT);

        HBox detectRow = new HBox(8, detectButton, detectResult);
        detectRow.setAlignment(Pos.CENTER_LEFT);
        detectResult.getStyleClass().add("form-hint");
        detectResult.setWrapText(true);

        gitHint.getStyleClass().add("form-hint");

        GridPane grid = grid();
        addRow(grid, 0, "可执行文件", fieldRow, gitHint);
        addRow(grid, 1, "版本检测", detectRow, hint("保存前可以先确认这个程序是不是 Git"));
        return grid;
    }

    /** 差异显示（§2.2.7 ③）：这四项作为 P5 的初始值，在 P5 中临时改动不改写这里。 */
    private GridPane buildDiffGrid() {
        configureIntSpinner(diffFontSpinner, diffFontHint,
                AppSettings.MIN_DIFF_FONT_SIZE, AppSettings.MAX_DIFF_FONT_SIZE, AppSettings.DEFAULT_DIFF_FONT_SIZE,
                1, 110, "可直接输入 " + AppSettings.MIN_DIFF_FONT_SIZE + "～"
                        + AppSettings.MAX_DIFF_FONT_SIZE + " 之间的整数；实际字号随界面字号等比缩放");
        configureIntSpinner(contextLinesSpinner, contextLinesHint,
                AppSettings.MIN_DIFF_CONTEXT_LINES, AppSettings.MAX_DIFF_CONTEXT_LINES,
                AppSettings.DEFAULT_DIFF_CONTEXT_LINES, 1, 110, null);

        ignoreWhitespaceCheck.setTooltip(new Tooltip("对应 git 的 -w：忽略空格和缩进的变化，只看实际内容改动"));

        configureIntSpinner(largeDiffSpinner, largeDiffHint,
                AppSettings.MIN_LARGE_DIFF, AppSettings.MAX_LARGE_DIFF, AppSettings.DEFAULT_LARGE_DIFF,
                1000, 150, "超过这个行数的差异先折叠，点击后再展开，避免界面卡顿");

        GridPane grid = grid();
        addRow(grid, 0, "差异字号", diffFontSpinner, diffFontHint);
        addRow(grid, 1, "上下文行数", contextLinesSpinner, contextLinesHint);
        addRow(grid, 2, "忽略空白", ignoreWhitespaceCheck, hint("默认勾选后，P5 打开时即忽略空白变化"));
        addRow(grid, 3, "大差异阈值", largeDiffSpinner, largeDiffHint);
        return grid;
    }

    private static void configureIntSpinner(Spinner<Integer> spinner, Label hint, int min, int max, int initial,
                                            int step, double maxWidth, String tooltipText) {
        spinner.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory(min, max, initial, step));
        spinner.setEditable(true);
        spinner.setMaxWidth(maxWidth);
        if (tooltipText != null) {
            // 提示设在 Spinner 上：它的编辑器把 tooltip 绑定到了 Spinner 的同名属性，
            // 对编辑器调用 setTooltip 会抛 "A bound value cannot be set"
            spinner.setTooltip(new Tooltip(tooltipText));
        }
        hint.getStyleClass().add("form-hint");
    }

    /** 缓存与数据（§2.2.7 ④）：开关随"保存"生效；"立即清除"确认后马上执行。 */
    private GridPane buildCacheGrid() {
        cacheEnabledCheck.setTooltip(new Tooltip("关闭后打开仓库既不读也不写缓存，已有缓存文件保留"));

        cacheUsageLabel.setText("正在统计…");
        cacheStatusLabel.getStyleClass().add("form-hint");
        cacheStatusLabel.setWrapText(true);
        cacheStatusLabel.setText("确认后立即删除，不必点保存");

        clearCacheButton.setTooltip(new Tooltip("确认后立即删除所有仓库的分析缓存，不需要再点保存"));
        clearCacheButton.setOnAction(event -> clearAllCaches());

        openDataDirectoryLink.getStyleClass().add("footer-link");
        openDataDirectoryLink.setTooltip(new Tooltip(persistence.dataDirectory().toString()));
        openDataDirectoryLink.setOnAction(event -> openDataDirectory());

        Label directoryText = hint(persistence.dataDirectory().toString());
        // 路径可能很长：限制宽度让它换行，否则会把整个对话框撑开
        directoryText.setMaxWidth(240);

        GridPane grid = grid();
        addRow(grid, 0, "分析缓存", cacheEnabledCheck, hint("关闭后打开仓库既不读也不写缓存，已有文件保留"));
        addRow(grid, 1, "当前占用", cacheUsageLabel, hint("打开对话框时统计 cache 目录得到"));
        addRow(grid, 2, "清除缓存", clearCacheButton, cacheStatusLabel);
        addRow(grid, 3, "数据目录", openDataDirectoryLink, directoryText);
        return grid;
    }

    /** 统计缓存占用（#19）：遍历 cache 目录，必须在后台线程做；关窗后丢弃回调。 */
    private void refreshCacheUsage() {
        cacheUsageLabel.setText("正在统计…");
        clearCacheButton.setDisable(true);
        Task<CacheUsage> task = new Task<>() {
            @Override
            protected CacheUsage call() {
                return registry.cacheUsage();
            }
        };
        task.setOnSucceeded(event -> {
            if (closed) {
                return;
            }
            lastUsage = task.getValue();
            cacheUsageLabel.setText(lastUsage.describe());
            clearCacheButton.setDisable(persistence.isReadOnly());
            if (persistence.isReadOnly()) {
                cacheStatusLabel.setText("只读模式下不能删除缓存");
            }
        });
        task.setOnFailed(event -> {
            if (closed) {
                return;
            }
            cacheUsageLabel.setText("无法统计");
            clearCacheButton.setDisable(persistence.isReadOnly());
            cacheStatusLabel.setText(persistence.isReadOnly()
                    ? "只读模式下不能删除缓存"
                    : "缓存占用统计失败，不影响其他设置");
        });
        background.execute(task);
    }

    /** "立即清除全部缓存"：P9 确认后执行，不等待"保存"（§2.2.7 ④）。 */
    private void clearAllCaches() {
        if (persistence.isReadOnly()) {
            return;
        }
        String message = "将删除所有仓库的分析缓存（" + lastUsage.describe() + "）。\n\n"
                + "缓存只是打开仓库时的加速文件：删除后下次打开仓库要重新读取全部提交，"
                + "书签、笔记、筛选方案与设置都不受影响。";
        // 以设置对话框为 owner：确认框叠在它上面，关闭后回到设置页，而不是回到主窗口
        Window owner = dialog.getDialogPane().getScene().getWindow();
        if (!MessageDialog.confirm(owner, "清除全部缓存", message, "立即清除")) {
            return;
        }
        cacheStatusLabel.setText("正在清除…");
        clearCacheButton.setDisable(true);
        Task<CacheClearResult> task = new Task<>() {
            @Override
            protected CacheClearResult call() {
                return registry.clearAllCaches();
            }
        };
        task.setOnSucceeded(event -> {
            if (closed) {
                return;
            }
            CacheClearResult result = task.getValue();
            cacheStatusLabel.setText(result.skipped()
                    ? "未能清除：当前为只读模式，或程序正在退出"
                    : "已清除 " + result.repos() + " 个仓库的缓存（释放 "
                            + CacheUsage.formatBytes(result.bytes()) + "）");
            refreshCacheUsage();
        });
        task.setOnFailed(event -> {
            if (closed) {
                return;
            }
            cacheStatusLabel.setText("清除失败，缓存会在下次打开仓库时重新构建");
            refreshCacheUsage();
        });
        background.execute(task);
    }

    /** 在系统文件管理器中打开数据目录；启动进程可能阻塞，放后台（与 P1 底部的链接一致）。 */
    private void openDataDirectory() {
        FileManager.openInBackground(background, persistence.dataDirectory());
    }

    private static GridPane grid() {
        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(10);
        grid.setPadding(new Insets(12, 8, 12, 8));
        ColumnConstraints labelColumn = new ColumnConstraints();
        labelColumn.setMinWidth(96);
        labelColumn.setHalignment(HPos.RIGHT);
        ColumnConstraints controlColumn = new ColumnConstraints();
        controlColumn.setHgrow(Priority.ALWAYS);
        controlColumn.setFillWidth(true);
        ColumnConstraints hintColumn = new ColumnConstraints();
        hintColumn.setMinWidth(150);
        grid.getColumnConstraints().addAll(labelColumn, controlColumn, hintColumn);
        return grid;
    }

    private static void addRow(GridPane grid, int row, String label, Node control, Node hint) {
        Label name = new Label(label);
        grid.add(name, 0, row);
        grid.add(control, 1, row);
        if (hint != null) {
            grid.add(hint, 2, row);
        }
    }

    private static Label hint(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("form-hint");
        label.setWrapText(true);
        return label;
    }

    private void loadValues(AppSettings settings) {
        suppressPreview = true;
        try {
            themeBox.getSelectionModel().select(settings.theme());
            styleBox.getSelectionModel().select(settings.styleMode());
            paletteBox.getSelectionModel().select(settings.themePalette());
            setIntSpinnerValue(fontSpinner, settings.uiFontSize());
            loadNonAppearanceValues(settings);
        } finally {
            suppressPreview = false;
        }
    }

    private void loadNonAppearanceValues(AppSettings settings) {
        patternBox.getSelectionModel().select(settings.dateTimePattern());
        if (patternBox.getSelectionModel().isEmpty()) {
            patternBox.getSelectionModel().select(DateTimeFormats.DEFAULT);
        }
        zoneBox.getSelectionModel().select(settings.timeZoneMode());
        setIntSpinnerValue(recentSpinner, settings.maxRecentRepos());
        setIntSpinnerValue(diffFontSpinner, settings.diffFontSize());
        setIntSpinnerValue(contextLinesSpinner, settings.diffContextLines());
        ignoreWhitespaceCheck.setSelected(settings.ignoreWhitespace());
        setIntSpinnerValue(largeDiffSpinner, settings.largeDiffThreshold());
        cacheEnabledCheck.setSelected(settings.cacheEnabled());
        gitField.setText(settings.gitExecutable() == null ? "" : settings.gitExecutable());
        detectGeneration++;
        detectButton.setDisable(false);
        detectResult.setText("");
    }

    private static void setIntSpinnerValue(Spinner<Integer> spinner, int value) {
        spinner.getValueFactory().setValue(value);
        spinner.getEditor().setText(Integer.toString(value));
    }

    /** "恢复默认"：只重置这个对话框里的值，仍需点"保存"才生效（§2.2.7 ⑤）。 */
    private void restoreDefaults() {
        AppSettings defaults = current.withGeneralDefaults();
        loadValues(defaults);
        refreshValidity();
        previewAppearance();
    }

    /**
     * 外观四项的即时预览（§2.2.7 ①）：把控件里的主题 / 风格 / 色板 / 字号拼成候选设置交给主窗口，
     * 主窗口更新根节点样式类；对话框自身是独立场景，随后跟着重挂同一组类。
     * 字号输入非法时沿用当前字号，只预览其他已选外观项。
     */
    private void previewAppearance() {
        if (suppressPreview || closed) {
            return;
        }
        Theme theme = themeBox.getValue();
        StyleMode styleMode = styleBox.getValue();
        ThemePalette palette = paletteBox.getValue();
        if (theme == null || styleMode == null || palette == null) {
            return;
        }
        int previewFont = fontSizeProblem() == null
                ? Integer.parseInt(fontSpinner.getEditor().getText().strip())
                : current.uiFontSize();
        previewListener.accept(current.withAppearance(theme, styleMode, palette, previewFont));
        Appearance.apply(dialog.getDialogPane());
    }

    private void chooseExecutable() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("选择 git 可执行文件");
        Path initial = initialDirectory();
        if (initial != null) {
            chooser.setInitialDirectory(initial.toFile());
        }
        File selected = chooser.showOpenDialog(dialog.getOwner());
        if (selected != null) {
            gitField.setText(selected.getAbsolutePath());
        }
    }

    private Path initialDirectory() {
        String text = gitField.getText();
        if (text != null && !text.isBlank()) {
            try {
                Path parent = Path.of(text.strip()).getParent();
                if (parent != null && Files.isDirectory(parent)) {
                    return parent;
                }
            } catch (InvalidPathException e) {
                // 输入不是合法路径：从默认位置开始
            }
        }
        Path home = Path.of(System.getProperty("user.home", "."));
        return Files.isDirectory(home) ? home : null;
    }

    /** 用当前输入（或 PATH）执行 {@code git --version}，结果写在按钮右边（§2.2.7 ②）。 */
    private void detectGit() {
        String problem = gitPathProblem();
        if (problem != null) {
            detectResult.setText(problem);
            return;
        }
        int generation = ++detectGeneration;
        String executable = normalizedExecutable();
        detectButton.setDisable(true);
        detectResult.setText("正在检测…");
        Task<GitEnvironment> task = new Task<>() {
            @Override
            protected GitEnvironment call() throws Exception {
                return GitService.forExecutable(executable).environment();
            }
        };
        task.setOnSucceeded(event -> {
            if (generation != detectGeneration) {
                return;
            }
            detectButton.setDisable(false);
            GitEnvironment environment = task.getValue();
            detectResult.setText(environment.isSupported()
                    ? "检测成功：Git " + environment.version() + "，可以正常使用"
                    : "检测到 Git " + environment.version() + "，但版本过低（需要 2.31 或更高）");
        });
        task.setOnFailed(event -> {
            if (generation != detectGeneration) {
                return;
            }
            detectButton.setDisable(false);
            Throwable error = task.getException();
            String message = error instanceof GitException gitError
                    ? gitError.userMessage() : String.valueOf(error.getMessage());
            detectResult.setText("检测失败：" + message);
        });
        background.execute(task);
    }

    /** 输入框里的路径；留空时返回 null（表示从 PATH 查找）。 */
    private String normalizedExecutable() {
        String text = gitField.getText();
        return text == null || text.isBlank() ? null : text.strip();
    }

    /**
     * 输入变化后安排一次文件系统检查：先做语法与长度检查（§3.4.2 表 9），通过了再排队到后台。
     *
     * <p>以前这段直接在绑定与监听里调 {@code Files.isRegularFile}，用户输入一个断开的 UNC 路径就会
     * 把界面线程卡住；现在 FX 线程上一次磁盘 I/O 都没有（AGENTS.md 线程约束）。
     */
    private void scheduleGitPathCheck() {
        int generation = ++gitCheckGeneration;
        String text = gitField.getText();
        if (text == null || text.isBlank()) {
            gitCheckDebounce.stop();
            setGitPathState(GitPathState.BLANK, null);
            return;
        }
        String syntax = AppSettings.gitExecutableProblem(text);
        if (syntax != null) {
            gitCheckDebounce.stop();
            setGitPathState(GitPathState.INVALID, syntax);
            return;
        }
        setGitPathState(GitPathState.CHECKING, null);
        gitCheckDebounce.stop();
        gitCheckDebounce.setOnFinished(event -> checkGitPath(text, generation));
        gitCheckDebounce.playFromStart();
    }

    /** 在后台确认这个路径指向可执行文件；结果回到 FX 线程后写入状态。 */
    private void checkGitPath(String text, int generation) {
        Path path;
        try {
            path = Path.of(text.strip());
        } catch (InvalidPathException e) {
            acceptGitPath(generation, GitPathState.INVALID, "路径格式不正确");
            return;
        }
        Task<String> task = new Task<>() {
            @Override
            protected String call() {
                if (!Files.isRegularFile(path)) {
                    return "找不到这个文件";
                }
                return Files.isExecutable(path) ? null : "这个文件不可执行";
            }
        };
        task.setOnSucceeded(event -> {
            String issue = task.getValue();
            acceptGitPath(generation, issue == null ? GitPathState.VALID : GitPathState.INVALID, issue);
        });
        task.setOnFailed(event -> acceptGitPath(generation, GitPathState.INVALID, "无法检查这个路径"));
        background.execute(task);
    }

    private void acceptGitPath(int generation, GitPathState state, String issue) {
        if (generation != gitCheckGeneration) {
            // 检查期间用户又改了输入：这次结果对应的是旧文本，丢掉
            return;
        }
        setGitPathState(state, issue);
    }

    private void setGitPathState(GitPathState state, String issue) {
        gitPathState.set(state);
        gitPathIssue.set(issue);
        refreshValidity();
    }

    /**
     * git 路径当前已知的问题。这里只有语法与长度检查，以及后台检查的结果——
     * 读写文件系统的判断在 {@link #checkGitPath(String, int)} 里做。
     */
    private String gitPathProblem() {
        String basic = AppSettings.gitExecutableProblem(gitField.getText());
        if (basic != null) {
            return basic;
        }
        return gitPathState.get() == GitPathState.INVALID ? gitPathIssue.get() : null;
    }

    private String fontSizeProblem() {
        return AppSettings.fontSizeProblem(fontSpinner.getEditor().getText());
    }

    private String recentProblem() {
        return AppSettings.maxRecentProblem(recentSpinner.getEditor().getText());
    }

    private String diffFontProblem() {
        return AppSettings.diffFontSizeProblem(diffFontSpinner.getEditor().getText());
    }

    private String contextLinesProblem() {
        return AppSettings.diffContextLinesProblem(contextLinesSpinner.getEditor().getText());
    }

    private String largeDiffProblem() {
        return AppSettings.largeDiffThresholdProblem(largeDiffSpinner.getEditor().getText());
    }

    private boolean hasProblem() {
        return fontSizeProblem() != null || recentProblem() != null
                || diffFontProblem() != null || contextLinesProblem() != null || largeDiffProblem() != null
                || gitPathState.get() == GitPathState.CHECKING
                || gitPathProblem() != null;
    }

    /** 逐项显示红框与提示；保存按钮的可用性由绑定单独控制。 */
    private void refreshValidity() {
        showProblem(fontSpinner, fontHint, fontSizeProblem(), "12～20");
        showProblem(recentSpinner, recentHint, recentProblem(), "1～30");
        showProblem(diffFontSpinner, diffFontHint, diffFontProblem(),
                AppSettings.MIN_DIFF_FONT_SIZE + "～" + AppSettings.MAX_DIFF_FONT_SIZE + "，随界面字号等比缩放");
        showProblem(contextLinesSpinner, contextLinesHint, contextLinesProblem(),
                AppSettings.MIN_DIFF_CONTEXT_LINES + "～" + AppSettings.MAX_DIFF_CONTEXT_LINES
                        + "，差异块上下各显示几行");
        showProblem(largeDiffSpinner, largeDiffHint, largeDiffProblem(),
                AppSettings.MIN_LARGE_DIFF + "～" + AppSettings.MAX_LARGE_DIFF + " 行，超过时先折叠");
        showProblem(gitField, gitHint, gitPathProblem(), "留空表示从 PATH 查找");
        if (gitPathProblem() == null && gitPathState.get() == GitPathState.CHECKING) {
            // 还在检查，不是错误：只换提示文字，不标红框
            gitHint.setText("正在检查…");
        }
    }

    private static void showProblem(Control control, Label hint, String problem, String normalHint) {
        control.getStyleClass().remove("invalid-field");
        if (problem == null) {
            hint.setText(normalHint);
            hint.getStyleClass().remove("form-hint-error");
            return;
        }
        control.getStyleClass().add("invalid-field");
        hint.setText(problem);
        if (!hint.getStyleClass().contains("form-hint-error")) {
            hint.getStyleClass().add("form-hint-error");
        }
    }

    private AppSettings buildSettings() {
        return new AppSettings(AppSettings.SCHEMA_VERSION,
                normalizedExecutable(),
                themeBox.getValue(),
                styleBox.getValue(),
                paletteBox.getValue(),
                Integer.parseInt(fontSpinner.getEditor().getText().strip()),
                patternBox.getValue(),
                zoneBox.getValue(),
                Integer.parseInt(recentSpinner.getEditor().getText().strip()),
                Integer.parseInt(diffFontSpinner.getEditor().getText().strip()),
                Integer.parseInt(contextLinesSpinner.getEditor().getText().strip()),
                ignoreWhitespaceCheck.isSelected(),
                Integer.parseInt(largeDiffSpinner.getEditor().getText().strip()),
                cacheEnabledCheck.isSelected(),
                current.lastBrowseDir(),
                current.window());
    }
}
