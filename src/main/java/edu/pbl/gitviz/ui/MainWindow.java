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
import java.util.function.Consumer;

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
    private final PersistenceNoticeBoard noticeBoard;
    private final Consumer<PersistenceNotice> noticeListener;

    private RepositorySession session;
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
        this.busyOverlay = createBusyOverlay();
        welcomeView.refreshRecent();
        refreshNotices();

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
            context.persistence().removeNoticeListener(noticeListener);
            cancelLoading();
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
    private static final class LoadAttempt {

        private final CancellationToken token;
        private final Task<RepositorySession> task;

        LoadAttempt(CancellationToken token, Task<RepositorySession> task) {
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
