package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.AppSettings;
import edu.pbl.gitviz.model.DateTimeFormats;
import edu.pbl.gitviz.model.Theme;
import edu.pbl.gitviz.model.TimeZoneMode;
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
import javafx.scene.control.ComboBox;
import javafx.scene.control.Control;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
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
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executor;

/**
 * P8 设置对话框（§2.2.7(a)）：本 ticket 只有"常规"与"Git 环境"两个分组，
 * "差异显示"与"缓存与数据"留给 #19。
 *
 * <p>对话框只改<b>副本</b>：{@link AppSettings} 不可变，控件里的值在点"保存"之前不影响界面（T18）。
 * 点"保存"时逐项校验，任何一项不合法就红框提示并禁用保存（T19）；"恢复默认"只重置控件，仍需保存。
 */
final class SettingsDialog {

    /** 打开时聚焦的分组：P1 的 Git 胶囊与 P9 的"打开设置"直接进入"Git 环境"。 */
    enum Section {
        GENERAL, GIT
    }

    private final Dialog<AppSettings> dialog = new Dialog<>();
    private final AppSettings current;

    private final ComboBox<Theme> themeBox = new ComboBox<>();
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

    private final Executor background;
    private Button saveButton;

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

    private SettingsDialog(AppSettings current, Executor background) {
        this.current = Objects.requireNonNull(current, "current");
        this.background = Objects.requireNonNull(background, "background");
    }

    /**
     * 打开对话框并等待用户选择。
     *
     * @return 用户点"保存"且校验通过时为新设置；取消、关闭或按 Esc 时为空
     */
    static Optional<AppSettings> show(Window owner, AppSettings current, Section section, Executor background) {
        return new SettingsDialog(current, background).open(owner, section);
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
        fontSpinner.getEditor().textProperty().addListener((observable, previous, value) -> refreshValidity());
        recentSpinner.getEditor().textProperty().addListener((observable, previous, value) -> refreshValidity());
        gitField.textProperty().addListener((observable, previous, value) -> scheduleGitPathCheck());

        loadValues(current);
        refreshValidity();
        if (section == Section.GIT) {
            Platform.runLater(gitField::requestFocus);
        }
        Optional<AppSettings> result = dialog.showAndWait();
        // 关掉对话框后不要再让排队的检查跑起来，也丢弃尚未返回的异步回调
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

        VBox content = new VBox(12, general, git);
        content.setPadding(new Insets(4, 0, 0, 0));
        return content;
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

        fontSpinner.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory(
                AppSettings.MIN_FONT_SIZE, AppSettings.MAX_FONT_SIZE, AppSettings.DEFAULT_FONT_SIZE));
        fontSpinner.setEditable(true);
        fontSpinner.setMaxWidth(110);
        // 提示设在 Spinner 上：它的编辑器把 tooltip 绑定到了 Spinner 的同名属性，
        // 对编辑器调用 setTooltip 会抛 "A bound value cannot be set"
        fontSpinner.setTooltip(new Tooltip("可直接输入 " + AppSettings.MIN_FONT_SIZE
                + "～" + AppSettings.MAX_FONT_SIZE + " 之间的整数"));
        fontHint.getStyleClass().add("form-hint");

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

        recentSpinner.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory(
                AppSettings.MIN_RECENT_REPOS, AppSettings.MAX_RECENT_REPOS, AppSettings.DEFAULT_RECENT_REPOS));
        recentSpinner.setEditable(true);
        recentSpinner.setMaxWidth(110);
        recentHint.getStyleClass().add("form-hint");

        GridPane grid = grid();
        addRow(grid, 0, "主题", themeBox, hint("浅色 / 跟随系统 / 深色"));
        addRow(grid, 1, "界面字号", fontSpinner, fontHint);
        addRow(grid, 2, "时间格式", patternBox, hint("只能从预设列表中选择"));
        addRow(grid, 3, "时间显示方式", zoneBox, hint("提交者时区（与 git log 输出一致）/ 本机时区（按当前电脑换算）"));
        addRow(grid, 4, "最近仓库数", recentSpinner, recentHint);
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
        themeBox.getSelectionModel().select(settings.theme());
        fontSpinner.getValueFactory().setValue(settings.uiFontSize());
        fontSpinner.getEditor().setText(Integer.toString(settings.uiFontSize()));
        patternBox.getSelectionModel().select(settings.dateTimePattern());
        if (patternBox.getSelectionModel().isEmpty()) {
            patternBox.getSelectionModel().select(DateTimeFormats.DEFAULT);
        }
        zoneBox.getSelectionModel().select(settings.timeZoneMode());
        recentSpinner.getValueFactory().setValue(settings.maxRecentRepos());
        recentSpinner.getEditor().setText(Integer.toString(settings.maxRecentRepos()));
        gitField.setText(settings.gitExecutable() == null ? "" : settings.gitExecutable());
        detectGeneration++;
        detectButton.setDisable(false);
        detectResult.setText("");
    }

    /** "恢复默认"：只重置这个对话框里的值，仍需点"保存"才生效（§2.2.7 ⑤）。 */
    private void restoreDefaults() {
        AppSettings defaults = current.withGeneralDefaults();
        loadValues(defaults);
        refreshValidity();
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

    private boolean hasProblem() {
        return fontSizeProblem() != null || recentProblem() != null
                || gitPathState.get() == GitPathState.CHECKING
                || gitPathProblem() != null;
    }

    /** 逐项显示红框与提示；保存按钮的可用性由绑定单独控制。 */
    private void refreshValidity() {
        showProblem(fontSpinner, fontHint, fontSizeProblem(), "12～20");
        showProblem(recentSpinner, recentHint, recentProblem(), "1～30");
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
                Integer.parseInt(fontSpinner.getEditor().getText().strip()),
                patternBox.getValue(),
                zoneBox.getValue(),
                Integer.parseInt(recentSpinner.getEditor().getText().strip()),
                current.diffFontSize(),
                current.diffContextLines(),
                current.ignoreWhitespace(),
                current.largeDiffThreshold(),
                current.cacheEnabled(),
                current.lastBrowseDir(),
                current.window());
    }
}
