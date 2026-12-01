package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.service.ErrorAction;
import edu.pbl.gitviz.service.ErrorInfo;
import edu.pbl.gitviz.service.ErrorType;
import edu.pbl.gitviz.service.OpenFailure;
import edu.pbl.gitviz.service.RepositoryLocation;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitEnvironment;
import javafx.concurrent.Task;
import javafx.event.Event;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Stage;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 主窗口（§2.1）：单窗口应用，根视图在欢迎页（P1）和工作区之间切换。
 *
 * <p>所有打开仓库的入口（三种打开方式、最近列表、切换、刷新）最后都走到 {@link #load(Path, boolean)}，
 * 由 {@link edu.pbl.gitviz.service.RepositoryLoader} 统一校验（T02 → T03 / T04 / T05）。
 */
public final class MainWindow {

    static final double DEFAULT_WIDTH = 1280;
    static final double DEFAULT_HEIGHT = 800;
    static final double MIN_WIDTH = 960;
    static final double MIN_HEIGHT = 640;

    private static final String BASE_TITLE = "Git 提交历史可视化与仓库分析工具";

    private final Stage stage;
    private final AppContext context;
    private final StackPane content = new StackPane();
    private final StackPane busyOverlay;
    private final Label busyMessage = new Label();
    private final WelcomeView welcomeView;
    private final WorkspaceView workspaceView;

    private RepositorySession session;
    private LoadAttempt inFlight;
    /** 上次浏览的目录，作为目录选择器的初始位置；持久化到 settings 是 #18 的事。 */
    private Path lastBrowsedDirectory;

    public MainWindow(Stage stage, AppContext context) {
        this.stage = Objects.requireNonNull(stage, "stage");
        this.context = Objects.requireNonNull(context, "context");
        this.welcomeView = new WelcomeView(this::openRepository, this::chooseFolder, recentActions(),
                context.registry().dataDirectory(), this::openDataDirectory,
                context.registry()::recentRepositories);
        this.workspaceView = new WorkspaceView(
                context.timeDisplayProperty(), context.diffService(), context.backgroundExecutor(),
                this::goHome, this::refresh, this::switchRepository, this::openOther);
        this.busyOverlay = createBusyOverlay();
        welcomeView.refreshRecent();
        checkRecentPaths();

        StackPane root = new StackPane(content, busyOverlay);
        // 读取期间窗口是模态的（§2.1）：鼠标点不到下面的界面，键盘也不行（包括 Tab 切到工具栏按钮后按回车）
        root.addEventFilter(KeyEvent.ANY, event -> {
            if (busyOverlay.isVisible()) {
                event.consume();
            }
        });
        busyOverlay.addEventFilter(MouseEvent.ANY, Event::consume);
        Scene scene = new Scene(root, DEFAULT_WIDTH, DEFAULT_HEIGHT);
        scene.getStylesheets().add(Objects.requireNonNull(
                MainWindow.class.getResource("gitviz.css"), "gitviz.css").toExternalForm());
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.F5), this::refresh);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.DIGIT1, KeyCombination.SHORTCUT_DOWN),
                workspaceView::showHistory);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.O, KeyCombination.SHORTCUT_DOWN),
                this::chooseFolder);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.ESCAPE), () -> {
            if (session != null) {
                workspaceView.detailBack();
            }
        });
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.UP, KeyCombination.ALT_DOWN), () -> {
            if (session != null) {
                workspaceView.detailPrevious();
            }
        });
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.DOWN, KeyCombination.ALT_DOWN), () -> {
            if (session != null) {
                workspaceView.detailNext();
            }
        });

        stage.setScene(scene);
        stage.setMinWidth(MIN_WIDTH);
        stage.setMinHeight(MIN_HEIGHT);
        stage.setOnHidden(event -> {
            cancelLoading();
            workspaceView.clear();
        });
        showWelcome();
        detectGitEnvironment();
    }

    public void show() {
        stage.show();
        welcomeView.focusPathField();
    }

    /** P1 的三种打开方式都走这里（T02）：路径交给校验链，成功才进入工作区。 */
    void openRepository(String pathText) {
        if (pathText == null || pathText.isBlank()) {
            return;
        }
        Path path;
        try {
            path = Path.of(stripQuotes(pathText.strip()));
        } catch (InvalidPathException e) {
            showOpenFailure(null, null, ErrorInfo.invalidPath(pathText), true);
            return;
        }
        welcomeView.setPathText(path.toString());
        load(path, true);
    }

    /** P1 双击最近仓库（T02）：与输入路径走同一个入口。 */
    void openRecent(RepositoryRecord record) {
        welcomeView.setPathText(record.path());
        Path path;
        try {
            path = record.repoPath();
        } catch (InvalidPathException e) {
            // 记录被手工改坏：走和输入路径一样的 P9，不能把异常抛到 FX 事件处理器里（§3.7）。
            // 这条记录还在列表里，所以同样要给出"重新定位…"（§2.2.6 表 3 第一行）
            showOpenFailure(null, record, ErrorInfo.invalidPath(record.path()).withRelocateAction(), true);
            return;
        }
        load(path, true);
    }

    /**
     * 后台检查最近列表里哪些路径已失效（§2.2.1 ③）：失效记录可能指向断开的网络盘，
     * 同步 stat 会卡住 JavaFX 应用线程，所以只在后台做，界面拿到结果后只读。
     */
    private void checkRecentPaths() {
        Task<Set<String>> task = new Task<>() {
            @Override
            protected Set<String> call() {
                return context.registry().findMissingRepoIds();
            }
        };
        task.setOnSucceeded(event -> welcomeView.setMissingRepos(task.getValue()));
        // 失败时保留上一次的结果：失效标记只是提示，不值得为此弹窗
        context.runInBackground(task);
    }

    /** 最近仓库列表上的操作；界面只发指令，窗口与服务层的协作都在这里（§2.2.1 ④）。 */
    private RecentRepoActions recentActions() {
        return new RecentRepoActions() {
            @Override
            public void open(RepositoryRecord record) {
                openRecent(record);
            }

            @Override
            public void setPinned(RepositoryRecord record, boolean pinned) {
                pinRecent(record, pinned);
            }

            @Override
            public void rename(RepositoryRecord record) {
                renameRecent(record);
            }

            @Override
            public void relocate(RepositoryRecord record) {
                relocateRecent(record);
            }
        };
    }

    /** 置顶 / 取消置顶：立即写盘，然后重取列表——置顶的记录会移到最前（§3.6 ⑥）。 */
    private void pinRecent(RepositoryRecord record, boolean pinned) {
        context.registry().setPinned(record, pinned);
        welcomeView.refreshRecent();
    }

    /**
     * 重命名（§2.2.1 ④）：只改显示名称，磁盘上的文件夹不受影响。
     * 1～50 字的规则由输入框实时校验，服务层再兜底一次。
     */
    private void renameRecent(RepositoryRecord record) {
        MessageDialog.promptText(stage, "重命名仓库",
                        "显示名称（1～50 字）。只改变本程序中的显示，不会重命名磁盘上的文件夹。",
                        record.displayName(), RepositoryRecord::displayNameProblem)
                .ifPresent(name -> {
                    try {
                        context.registry().rename(record, name);
                        welcomeView.refreshRecent();
                    } catch (IllegalArgumentException e) {
                        MessageDialog.inform(stage, "无法重命名", e.getMessage());
                    }
                });
    }

    /**
     * 重新定位（§2.2.1 ④）：选新位置 → 后台校验并取根提交 → 一致只改路径，不一致由用户确认。
     * 校验链与打开仓库相同，所以失败时能直接复用同一套 P9 文案。
     */
    private void relocateRecent(RepositoryRecord record) {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("选择仓库现在的位置");
        Path initial = existingParent(record);
        if (initial != null) {
            chooser.setInitialDirectory(initial.toFile());
        }
        File selected = chooser.showDialog(stage);
        if (selected != null) {
            inspectForRelocation(record, selected.toPath().toAbsolutePath().normalize());
        }
    }

    /**
     * 在后台确认新位置是 Git 仓库并取得根提交。
     *
     * <p>{@code inspect} 要读完整提交日志，大仓库下与打开仓库一样慢，所以这里和 {@link #load} 共用同一套
     * 保护：读取期间显示遮罩挡住重复点击与切换，结果只接受仍是最新的那一次，回首页/关窗时
     * {@link #cancelLoading()} 会取消 token、结束 git 子进程（§2.1、#6 三轮审查）。
     */
    private void inspectForRelocation(RepositoryRecord record, Path chosen) {
        if (inFlight != null) {
            return;
        }
        CancellationToken token = new CancellationToken();
        Task<RepositoryLocation> task = new Task<>() {
            @Override
            protected RepositoryLocation call() throws Exception {
                return context.repositoryLoader().inspect(chosen, token);
            }
        };
        task.setOnSucceeded(event -> {
            if (!isCurrent(task)) {
                return;
            }
            finishLoading();
            applyRelocation(record, task.getValue());
        });
        task.setOnFailed(event -> {
            if (!isCurrent(task)) {
                return;
            }
            finishLoading();
            onRelocationFailed(record, chosen, task.getException());
        });
        inFlight = new LoadAttempt(token, task);
        busyMessage.setText("正在确认新位置…");
        busyOverlay.setVisible(true);
        context.runInBackground(task);
    }

    /**
     * 根提交一致：只更新 path，repoId 不变，书签、筛选方案与缓存随之保留；不一致时先请用户确认。
     * 同一个文件夹不能同时属于两条记录，否则最近列表里会出现两条指向同一位置的条目。
     */
    private void applyRelocation(RepositoryRecord record, RepositoryLocation location) {
        // 读取期间可能已经置顶或改名：以最新记录为准，避免把旧快照写回去
        RepositoryRecord current = context.registry().findById(record.repoId()).orElse(record);
        Optional<RepositoryRecord> occupied = context.registry().findByPath(location.root());
        if (occupied.isPresent() && !occupied.get().repoId().equals(current.repoId())) {
            MessageDialog.inform(stage, "这个位置已经是另一个仓库",
                    "“" + occupied.get().displayName() + "”在最近列表中已经指向：\n" + location.root()
                            + "\n\n同一个位置只能有一条记录。请先在列表中处理原来那条记录，或换一个位置。");
            return;
        }
        if (!location.matchesRecord(current) && !confirmDifferentRoot(current, location)) {
            return;
        }
        try {
            context.registry().relocate(current, location.root(), location.rootCommitHash(),
                    location.commitCount());
        } catch (IllegalArgumentException e) {
            // 服务层会再挡一次重复路径（§3.4.3）：上面的检查之后、写盘之前仍可能被别处占用
            MessageDialog.inform(stage, "无法重新定位", e.getMessage());
            return;
        }
        welcomeView.refreshRecent();
        checkRecentPaths();
    }

    /** 根提交不一致：P9 提醒“这可能不是同一个仓库”，默认按钮是“取消”（§2.2.6(c)）。 */
    private boolean confirmDifferentRoot(RepositoryRecord record, RepositoryLocation location) {
        return MessageDialog.confirm(stage, "这可能不是同一个仓库",
                "新位置是 Git 仓库，但根提交与记录中的不一致：\n\n"
                        + "记录中的根提交：" + describeRoot(record.rootCommitHash()) + "\n"
                        + "新位置的根提交：" + describeRoot(location.rootCommitHash()) + "\n\n"
                        + "这可能只是另一个仓库，也可能原仓库的历史被完全改写过。"
                        + "如果两边都是空仓库（没有根提交），就无法用历史判断是不是同一个位置。\n\n"
                        + "继续使用会把这条记录指到新位置，书签、筛选方案和缓存仍然保留。",
                "仍然使用这个位置");
    }

    private static String describeRoot(String hash) {
        if (hash == null) {
            return "（没有，是空仓库）";
        }
        return hash.length() > 8 ? hash.substring(0, 8) : hash;
    }

    /** 重新定位失败：与打开失败共用 P9；“重新选择…”再选一次，“重试”用同一个位置再读。 */
    private void onRelocationFailed(RepositoryRecord record, Path chosen, Throwable error) {
        ErrorInfo info = error instanceof OpenFailure failure ? failure.info() : ErrorInfo.from(error, chosen);
        switch (MessageDialog.showError(stage, info).orElse(ErrorAction.CLOSE)) {
            case RESELECT -> relocateRecent(record);
            case RETRY -> inspectForRelocation(record, chosen);
            default -> {
                // 关闭：保持原记录不变
            }
        }
    }

    /**
     * 目录选择器的初始位置：记录路径的父目录（记录本身可能已被移动，路径甚至可能被改坏）；都不可用时为空。
     *
     * <p>这里保留一次 stat：它是用户点击“重新定位…”之后的一次性操作，不在列表渲染路径上；
     * 真正需要避免的是滚动时反复同步检查（见 {@link #checkRecentPaths()}）。
     */
    private static Path existingParent(RepositoryRecord record) {
        try {
            Path parent = record.repoPath().getParent();
            return parent != null && Files.isDirectory(parent) ? parent : null;
        } catch (InvalidPathException e) {
            // 路径无法解析：不设初始目录，让用户自己选
            return null;
        }
    }

    /** "选择文件夹…"或 Ctrl+O：弹出系统目录选择器（初始位置是上次浏览的目录）。 */
    void chooseFolder() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("选择 Git 仓库文件夹");
        Path initial = initialDirectory();
        if (initial != null) {
            chooser.setInitialDirectory(initial.toFile());
        }
        File selected = chooser.showDialog(stage);
        if (selected == null) {
            return;
        }
        lastBrowsedDirectory = selected.toPath();
        openRepository(selected.getAbsolutePath());
    }

    /** 工具栏下拉框选中其他仓库（T21）：成功后替换当前会话。选中的就是当前仓库时按刷新处理。 */
    void switchRepository(Path repoPath) {
        boolean sameRepository = session != null
                && context.registry().isSameRepository(repoPath, session.repoRoot());
        load(repoPath, !sameRepository);
    }

    /** 下拉框最后一项"打开其他…"：回到 P1 重新选择。 */
    void openOther() {
        goHome();
    }

    /** 工具栏"刷新"或 F5（T22）：重新读取当前仓库，提交数随之更新；失败时保留原会话。 */
    void refresh() {
        if (session != null) {
            load(session.repoRoot(), false);
        }
    }

    /** 工具栏"首页"（T20）：回到 P1 并释放会话。 */
    void goHome() {
        cancelLoading();
        session = null;
        workspaceView.clear();
        welcomeView.refreshRecent();
        checkRecentPaths();
        showWelcome();
    }

    /** P1 底部数据目录：在文件管理器中打开。启动外部进程不放在 JavaFX 应用线程上。 */
    void openDataDirectory() {
        Path directory = context.registry().dataDirectory();
        context.runInBackground(new Task<Void>() {
            @Override
            protected Void call() {
                FileManager.open(directory);
                return null;
            }
        });
    }

    private void load(Path path, boolean countsAsOpen) {
        if (inFlight != null) {
            return;
        }
        CancellationToken token = new CancellationToken();
        Task<RepositorySession> task = new Task<>() {
            @Override
            protected RepositorySession call() throws Exception {
                return countsAsOpen
                        ? context.repositoryLoader().load(path, token)
                        : context.repositoryLoader().loadForRefresh(path, token);
            }
        };
        task.setOnSucceeded(event -> {
            if (!isCurrent(task)) {
                return;
            }
            finishLoading();
            RepositorySession loaded = task.getValue();
            // 写 repositories.json 是"打开仓库"的最后一步（§2.3.2 ③）：只有成功打开才会走到这里。
            // 在 JavaFX 应用线程序列化快照，写线程只处理字符串。
            context.registry().recordOpened(loaded.record());
            showWorkspace(loaded);
        });
        task.setOnFailed(event -> {
            if (!isCurrent(task)) {
                return;
            }
            finishLoading();
            // 切换失败时回到原工作区：会话不变，下拉框也要复位到当前仓库（§2.3.1 规则(3)）
            workspaceView.restoreSelection();
            onOpenFailed(path, task.getException(), countsAsOpen);
        });
        inFlight = new LoadAttempt(token, task);
        busyMessage.setText("正在读取提交历史…");
        busyOverlay.setVisible(true);
        context.runInBackground(task);
    }

    /** T04 / T05：显示 P9，按用户选择决定下一步。 */
    private void onOpenFailed(Path path, Throwable error, boolean countsAsOpen) {
        ErrorInfo info = error instanceof OpenFailure failure ? failure.info() : ErrorInfo.from(error, path);
        // 路径来自最近仓库记录时，P9 除了“重新选择…”再给“重新定位…”（表 3 第一行）
        if (path != null
                && context.registry().findByPath(path.toAbsolutePath().normalize()).isPresent()) {
            info = info.withRelocateAction();
        }
        if (info.type() == ErrorType.GIT_MISSING || info.type() == ErrorType.GIT_TOO_OLD) {
            // Git 环境可能刚被改动（用户装了 Git），重新检测以刷新胶囊
            detectGitEnvironment();
        }
        showOpenFailure(path, null, info, countsAsOpen);
    }

    /**
     * P9 关闭后按用户的选择继续（T04 / T05）。界面此时保持原样：失败发生在工作区时，工作区仍然显示
     * 原来的会话（§2.3.1 规则 3），用户在选择器里点取消就应该停在原处，而不是被送回首页。
     *
     * @param retryPath 可以重试的路径；路径本身就解析不出来时为 null
     * @param source    这次失败来自哪条最近仓库记录（路径损坏时 {@code retryPath} 反查不到它）
     */
    private void showOpenFailure(Path retryPath, RepositoryRecord source, ErrorInfo info, boolean countsAsOpen) {
        Optional<ErrorAction> chosen = MessageDialog.showError(stage, info);
        switch (chosen.orElse(ErrorAction.CLOSE)) {
            case RESELECT ->
                    // T05：直接弹出目录选择器；选中的目录会在加载成功后替换当前视图或会话
                    chooseFolder();
            case RELOCATE -> {
                RepositoryRecord record = source != null ? source : recordFor(retryPath);
                if (record != null) {
                    relocateRecent(record);
                }
            }
            case RETRY -> {
                if (retryPath != null) {
                    load(retryPath, countsAsOpen);
                }
            }
            default -> {
                // 关闭，以及尚未接上的"打开设置"（#18）：什么都不做
            }
        }
    }

    /** 由路径反查最近仓库记录；路径为 null、解析失败或不在列表中时返回 null。 */
    private RepositoryRecord recordFor(Path path) {
        if (path == null) {
            return null;
        }
        try {
            return context.registry().findByPath(path.toAbsolutePath().normalize()).orElse(null);
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /** 启动后在后台检测 Git 环境，结果显示在 P1 右上角的胶囊上（§2.2.1①）。 */
    private void detectGitEnvironment() {
        welcomeView.setGitChecking();
        Task<GitEnvironment> task = new Task<>() {
            @Override
            protected GitEnvironment call() throws Exception {
                return context.gitService().environment();
            }
        };
        task.setOnSucceeded(event -> {
            GitEnvironment environment = task.getValue();
            if (environment.isSupported()) {
                welcomeView.setGitReady(environment.version());
            } else {
                welcomeView.setGitTooOld(environment.version());
            }
        });
        task.setOnFailed(event -> welcomeView.setGitMissing());
        context.runInBackground(task);
    }

    /**
     * 取消正在进行的读取：结束 git 子进程，并让它的结果不再影响界面。没有进行中的读取时什么也不做。
     * 回首页、关闭窗口时调用。
     */
    private void cancelLoading() {
        LoadAttempt attempt = inFlight;
        if (attempt == null) {
            return;
        }
        finishLoading();
        attempt.token.cancel();
        attempt.task.cancel();
    }

    /** 只有仍然是当前请求的结果才能更新界面；被取消的请求，结果直接丢弃。 */
    private boolean isCurrent(Task<?> task) {
        return inFlight != null && inFlight.task == task;
    }

    private void finishLoading() {
        inFlight = null;
        busyOverlay.setVisible(false);
    }

    private void showWelcome() {
        content.getChildren().setAll(welcomeView);
        stage.setTitle(BASE_TITLE);
        welcomeView.focusPathField();
    }

    private void showWorkspace(RepositorySession newSession) {
        session = newSession;
        // 下次打开目录选择器时从这里开始：仓库根目录比用户输入的那一层更有用
        lastBrowsedDirectory = newSession.repoRoot();
        workspaceView.setSession(newSession, context.registry().recentRepositories());
        content.getChildren().setAll(workspaceView);
        String name = newSession.hasCommits() ? newSession.displayName() : newSession.displayName() + "（空仓库）";
        stage.setTitle(BASE_TITLE + " — " + name);
    }

    /** 目录选择器的初始位置：上次浏览的目录；它已不存在时回到用户主目录。 */
    private Path initialDirectory() {
        if (lastBrowsedDirectory != null && Files.isDirectory(lastBrowsedDirectory)) {
            return lastBrowsedDirectory;
        }
        Path home = Path.of(System.getProperty("user.home", "."));
        return Files.isDirectory(home) ? home : null;
    }

    /** 读取期间盖在界面上，阻止重复操作。进度对话框（P2）由 #3 实现。 */
    private StackPane createBusyOverlay() {
        ProgressIndicator indicator = new ProgressIndicator();
        indicator.setMaxSize(48, 48);
        VBox box = new VBox(12, indicator, busyMessage);
        box.setAlignment(Pos.CENTER);
        StackPane overlay = new StackPane(box);
        overlay.getStyleClass().add("busy-overlay");
        overlay.setVisible(false);
        return overlay;
    }

    /** 一次正在进行的打开仓库请求。取消后，它的结果不再影响界面。 */
    /** 一次后台读取（打开仓库或重新定位时的校验）：取消用的 token 与任务本身。 */
    private static final class LoadAttempt {

        private final CancellationToken token;
        /** 打开仓库得到会话，重新定位只得到位置，所以这里不限定返回类型。 */
        private final Task<?> task;

        LoadAttempt(CancellationToken token, Task<?> task) {
            this.token = token;
            this.task = task;
        }
    }

    /** Windows 资源管理器"复制为路径"会带上双引号。 */
    private static String stripQuotes(String text) {
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            return text.substring(1, text.length() - 1);
        }
        return text;
    }
}
