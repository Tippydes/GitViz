package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.PersistenceNotice;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.service.ErrorAction;
import edu.pbl.gitviz.service.ErrorInfo;
import edu.pbl.gitviz.service.ErrorType;
import edu.pbl.gitviz.service.OpenFailure;
import edu.pbl.gitviz.service.PersistenceNoticeBoard;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitEnvironment;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.event.Event;
import javafx.scene.Scene;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import javafx.stage.DirectoryChooser;
import javafx.stage.Stage;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * 主窗口（§2.1）：单窗口应用，根视图在欢迎页（P1）和工作区之间切换。
 *
 * <p>所有打开仓库的入口（三种打开方式、最近列表、切换、刷新）最后都走到 {@link #load(Path, boolean)}，
 * 由 {@link edu.pbl.gitviz.service.RepositoryLoader} 统一校验（T02 → T03 / T04 / T05）。
 * 加载期间显示 P2 加载进度对话框，随时可以取消（T06）；失败和取消都不会替换当前页面与会话（§2.3.1 规则 3）。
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
    /**
     * 加载期间盖在内容上的透明层：P2 要 300 毫秒后才出现，这之前主窗口也不能接受操作（§2.1），
     * 否则用户能在 P2 弹出前用 Ctrl+O 打开目录选择器、或拨动工作区的仓库下拉框。
     */
    private final Pane inputBlocker = new Pane();
    private final WelcomeView welcomeView;
    private final WorkspaceView workspaceView;
    private final PersistenceNoticeBoard noticeBoard;
    private final Consumer<PersistenceNotice> noticeListener;
    /** 加载开始 300 毫秒后才显示 P2（§2.2.6(a)）。 */
    private final LoadDialogDelay dialogDelay = new LoadDialogDelay(LoadDialogDelay.DEFAULT_DELAY, Platform::runLater);

    private RepositorySession session;
    private LoadingDialog loadingDialog;
    private LoadAttempt inFlight;
    /** 上次浏览的目录，作为目录选择器的初始位置；持久化到 settings 是 #18 的事。 */
    private Path lastBrowsedDirectory;

    public MainWindow(Stage stage, AppContext context) {
        this.stage = Objects.requireNonNull(stage, "stage");
        this.context = Objects.requireNonNull(context, "context");
        this.welcomeView = new WelcomeView(this::openRepository, this::chooseFolder, this::openRecent,
                context.persistence().dataDirectory(), this::openDataDirectory,
                context.registry()::recentRepositories);
        this.workspaceView = new WorkspaceView(
                context.timeDisplayProperty(), context.diffService(), context.backgroundExecutor(),
                this::goHome, this::refresh, this::switchRepository, this::openOther);
        this.noticeBoard = new PersistenceNoticeBoard(java.util.List.of());
        this.noticeListener = notice -> Platform.runLater(() -> addPersistenceNotice(notice));
        // 先注册监听再读取启动期通知，避免两条路径之间错失运行期通知（PersistenceNoticeBoard 自带去重）
        context.persistence().addNoticeListener(noticeListener);
        for (PersistenceNotice notice : context.persistence().notices()) {
            noticeBoard.add(notice);
        }
        welcomeView.refreshRecent();
        refreshNotices();

        // P2 是模态对话框，但它要 300 毫秒后才出现；这段窗口里用透明层接管鼠标，用过滤器吃掉键盘，
        // 让"加载一开始主窗口就不响应"成为连续的行为，而不是 300 毫秒后才成立（§2.1）
        inputBlocker.setPickOnBounds(true);
        inputBlocker.setVisible(false);
        inputBlocker.addEventFilter(MouseEvent.ANY, Event::consume);

        StackPane root = new StackPane(content, inputBlocker);
        Scene scene = new Scene(root, DEFAULT_WIDTH, DEFAULT_HEIGHT);
        // 键盘过滤器挂在 Scene 而不是 root：场景级快捷键（Ctrl+1、Esc、Alt+↑/↓）由 Scene 处理，
        // 焦点为空时事件可能不经过 root，挂在这里才能连同 accelerators 一起拦住
        scene.addEventFilter(KeyEvent.ANY, event -> {
            if (inputBlocker.isVisible()) {
                event.consume();
            }
        });
        scene.getStylesheets().add(Objects.requireNonNull(
                MainWindow.class.getResource("gitviz.css"), "gitviz.css").toExternalForm());
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.F5), this::refresh);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.DIGIT1, KeyCombination.SHORTCUT_DOWN),
                workspaceView::showHistory);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.O, KeyCombination.SHORTCUT_DOWN),
                this::chooseFolder);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.F, KeyCombination.SHORTCUT_DOWN),
                this::focusFilter);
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
            context.persistence().removeNoticeListener(noticeListener);
            abortLoading();
            workspaceView.clear();
        });
        showWelcome();
        detectGitEnvironment();
    }

    /** T01：启动时获取单实例锁失败，提示“程序已在运行”后退出。 */
    public static void showAlreadyRunning(Path dataDirectory) {
        MessageDialog.showAlreadyRunning(dataDirectory);
    }

    public void show() {
        stage.show();
        welcomeView.focusPathField();
    }

    private void addPersistenceNotice(PersistenceNotice notice) {
        noticeBoard.add(notice);
        refreshNotices();
    }

    private void dismissPersistenceNotice(PersistenceNotice notice) {
        if (noticeBoard.dismiss(notice)) {
            refreshNotices();
        }
    }

    private void dismissAllDismissibleNotices() {
        if (noticeBoard.dismissAllDismissible()) {
            refreshNotices();
        }
    }

    private void refreshNotices() {
        welcomeView.setPersistenceNotices(noticeBoard.active(), this::openDataDirectory, this::dismissPersistenceNotice);
        workspaceView.setPersistenceNotice(noticeBoard.statusSummary(), this::openDataDirectory,
                this::dismissAllDismissibleNotices);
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
            showOpenFailure(null, ErrorInfo.invalidPath(pathText), true);
            return;
        }
        welcomeView.setPathText(path.toString());
        load(path, true);
    }

    /** P1 双击最近仓库（T02）：与输入路径走同一个入口。 */
    void openRecent(RepositoryRecord record) {
        welcomeView.setPathText(record.path());
        load(record.repoPath(), true);
    }

    /** "选择文件夹…"或 Ctrl+O：弹出系统目录选择器（初始位置是上次浏览的目录）。 */
    void chooseFolder() {
        if (inFlight != null) {
            // 加载期间不打开第二个模态窗口（§2.1）；键盘与鼠标已分别由 Scene 过滤器、输入遮罩拦住，
            // 这里再兜一层：无论从哪个入口进来都不会在加载中途弹目录选择器
            return;
        }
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
        abortLoading();
        session = null;
        workspaceView.clear();
        welcomeView.refreshRecent();
        showWelcome();
    }

    /** P1 底部数据目录或恢复提示：在文件管理器中打开。启动外部进程不放在 JavaFX 应用线程上。 */
    void openDataDirectory() {
        Path directory = context.persistence().dataDirectory();
        context.runInBackground(new Task<Void>() {
            @Override
            protected Void call() {
                FileManager.open(directory);
                return null;
            }
        });
    }

    /**
     * 打开（或刷新）仓库的唯一入口（T02、T21、T22）。成功才替换页面与会话；失败、取消都留在原处
     * （§2.3.1 规则 3）。
     *
     * <p>P2 要等 300 毫秒才显示（§2.2.6(a)）：小仓库打开得快，对话框不该一闪而过。
     *
     * @param countsAsOpen 本次是否算一次"打开"：刷新（T22）不增加仓库记录的打开次数
     */
    private void load(Path path, boolean countsAsOpen) {
        if (inFlight != null) {
            return;
        }
        CancellationToken token = new CancellationToken();
        LoadTask task = new LoadTask(context.repositoryLoader(), path, token, countsAsOpen);
        inFlight = new LoadAttempt(token, task);
        // 从这一刻起主窗口不再响应操作，直到成功、失败或取消（P2 稍后才出现）
        inputBlocker.setVisible(true);

        task.setOnSucceeded(event -> {
            if (!isCurrent(task)) {
                return;
            }
            if (inFlight.token.isCancelled()) {
                // 后台刚好返回、取消事件还没派发时点了"取消"：取消优先，成功结果直接丢弃，
                // 不写 repositories.json、不切换页面（T06、§2.3.1 规则 3）
                abortLoading();
                return;
            }
            finishLoading();
            RepositorySession loaded = task.getValue();
            // 写 repositories.json 是"打开仓库"的最后一步（§2.3.2 ③）：只有成功打开才会走到这里。
            // 在 JavaFX 应用线程序列化快照，写线程只处理字符串。
            context.registry().recordOpened(loaded.record());
            showWorkspace(loaded, countsAsOpen);
        });
        task.setOnCancelled(event -> {
            if (!isCurrent(task)) {
                return;
            }
            abortLoading();
        });
        task.setOnFailed(event -> onLoadFailed(path, task, countsAsOpen));
        dialogDelay.schedule(() -> showLoadingDialog(path, task));
        context.runInBackground(task);
    }

    /** T04：先关闭 P2，再显示 P9。用户取消不算失败，不弹 P9（§2.3.2"取消"）。 */
    private void onLoadFailed(Path path, LoadTask task, boolean countsAsOpen) {
        if (!isCurrent(task)) {
            return;
        }
        Throwable error = task.getException();
        boolean cancelled = inFlight.token.isCancelled()
                || (error instanceof OpenFailure failure && failure.isCancellation());
        if (cancelled) {
            abortLoading();
            return;
        }
        finishLoading();
        // 切换失败时回到原工作区：会话不变，下拉框也要复位到当前仓库（§2.3.1 规则 3）
        workspaceView.restoreSelection();
        onOpenFailed(path, error, countsAsOpen);
    }

    /** 显示 P2（延迟结束、加载仍在进行时）。 */
    private void showLoadingDialog(Path path, LoadTask task) {
        if (!isCurrent(task) || task.isDone()) {
            return;
        }
        loadingDialog = LoadingDialog.show(stage, path, task, () -> cancelLoad(task));
    }

    /**
     * P2 里点了"取消"、按了 Esc 或关了窗口（T06）：终止 git 子进程，结果不再影响界面。
     *
     * <p>本 ticket 不写任何文件（缓存与仓库记录由 #13 加入），所以没有残留的临时文件要清理；
     * 取消只做两件事：结束进程、丢弃结果，然后回到发起页面。
     */
    private void cancelLoad(LoadTask task) {
        if (!isCurrent(task)) {
            return;
        }
        abortLoading();
    }

    /** T04 / T05：显示 P9，按用户选择决定下一步。 */
    private void onOpenFailed(Path path, Throwable error, boolean countsAsOpen) {
        ErrorInfo info = error instanceof OpenFailure failure ? failure.info() : ErrorInfo.from(error, path);
        if (info.type() == ErrorType.GIT_MISSING || info.type() == ErrorType.GIT_TOO_OLD) {
            // Git 环境可能刚被改动（用户装了 Git），重新检测以刷新胶囊
            detectGitEnvironment();
        }
        showOpenFailure(path, info, countsAsOpen);
    }

    /**
     * P9 关闭后按用户的选择继续（T04 / T05）。界面此时保持原样：失败发生在工作区时，工作区仍然显示
     * 原来的会话（§2.3.1 规则 3），用户在选择器里点取消就应该停在原处，而不是被送回首页。
     */
    private void showOpenFailure(Path retryPath, ErrorInfo info, boolean countsAsOpen) {
        Optional<ErrorAction> chosen = MessageDialog.showError(stage, info);
        switch (chosen.orElse(ErrorAction.CLOSE)) {
            case RESELECT ->
                    // T05：直接弹出目录选择器；选中的目录会在加载成功后替换当前视图或会话
                    chooseFolder();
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
     * 取消一次加载并回到发起前的状态（T06、§2.3.1 规则 3）：结束 git 子进程、丢弃结果、复位下拉框、
     * 关闭 P2、解除输入阻塞。P2 的取消、回首页、关窗口都走这里，避免清理时机分叉；
     * 非取消的失败走 {@link #onLoadFailed}，同样以 {@link #finishLoading()} 收尾。
     *
     * <p>顺序是关键：先 {@link #finishLoading()} 让这次请求不再"当前"，之后 Task 无论派发
     * {@code onCancelled} 还是已经排队的 {@code onSucceeded}，都会被 {@link #isCurrent} 挡掉——
     * 后台刚返回、取消事件还没派发时点"取消"，成功结果也不会再写 repositories.json 或切换页面。
     */
    private void abortLoading() {
        LoadAttempt attempt = inFlight;
        if (attempt == null) {
            return;
        }
        finishLoading();
        attempt.token.cancel();
        attempt.task.cancel();
        workspaceView.restoreSelection();
    }

    /** 只有仍然是当前请求的结果才能更新界面；被取消的请求，结果直接丢弃。 */
    private boolean isCurrent(Task<?> task) {
        return inFlight != null && inFlight.task == task;
    }

    /** 结束一次加载：取消还没到点的 P2、关闭已显示的 P2、解除输入阻塞。成功、失败、取消都经过这里。 */
    private void finishLoading() {
        dialogDelay.cancel();
        if (loadingDialog != null) {
            LoadingDialog dialog = loadingDialog;
            loadingDialog = null;
            dialog.close();
        }
        inFlight = null;
        inputBlocker.setVisible(false);
    }

    private void showWelcome() {
        content.getChildren().setAll(welcomeView);
        stage.setTitle(BASE_TITLE);
        welcomeView.focusPathField();
    }

    /** Ctrl+F：把光标移到 P3 筛选栏的关键词框；P5 打开时由工作区自己忽略（§2.3.5 表 5）。 */
    private void focusFilter() {
        if (session != null) {
            workspaceView.focusKeyword();
        }
    }

    /**
     * @param resetFilters true 表示这是一次新的打开（筛选条件回到"全部"）；false 表示 F5 刷新或
     *                     下拉框重新选中同一个仓库，条件保留（T22）
     */
    private void showWorkspace(RepositorySession newSession, boolean resetFilters) {
        session = newSession;
        // 下次打开目录选择器时从这里开始：仓库根目录比用户输入的那一层更有用
        lastBrowsedDirectory = newSession.repoRoot();
        workspaceView.setSession(newSession, context.registry().recentRepositories(), resetFilters);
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

    /** 一次正在进行的打开仓库请求。取消后，它的结果不再影响界面。 */
    private static final class LoadAttempt {

        private final CancellationToken token;
        private final LoadTask task;

        LoadAttempt(CancellationToken token, LoadTask task) {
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
