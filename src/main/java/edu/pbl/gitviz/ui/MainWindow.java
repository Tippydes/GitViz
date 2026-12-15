package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.AppSettings;
import edu.pbl.gitviz.model.PersistenceNotice;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.model.Theme;
import edu.pbl.gitviz.model.WindowState;
import edu.pbl.gitviz.service.ErrorAction;
import edu.pbl.gitviz.service.ErrorInfo;
import edu.pbl.gitviz.service.ErrorType;
import edu.pbl.gitviz.service.OpenFailure;
import edu.pbl.gitviz.service.PersistenceNoticeBoard;
import edu.pbl.gitviz.service.RepositoryLocation;
import edu.pbl.gitviz.service.RepositoryRemovalService;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitEnvironment;
import javafx.application.ColorScheme;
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
import javafx.stage.Screen;
import javafx.stage.Stage;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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
    /** 场景根节点：主题样式类与界面字号都加在它上面（{@link Appearance}）。 */
    private final StackPane root = new StackPane();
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
    private CancellationToken stage2Token;
    /** 上次浏览的目录，作为目录选择器的初始位置；退出时写入 settings.json 的 lastBrowseDir。 */
    private Path lastBrowsedDirectory;
    /** 是否已注册系统深浅色偏好监听（ADR-0001）。 */
    private boolean systemDarkRequested;

    public MainWindow(Stage stage, AppContext context) {
        this.stage = Objects.requireNonNull(stage, "stage");
        this.context = Objects.requireNonNull(context, "context");
        this.lastBrowsedDirectory = savedBrowseDirectory();
        this.welcomeView = new WelcomeView(this::openRepository, this::chooseFolder, recentActions(),
                context.persistence().dataDirectory(), this::openDataDirectory,
                filter -> context.registry().recentRepositories(context.settings().maxRecentRepos(), filter),
                this::openGeneralSettings, this::openGitSettings);
        this.workspaceView = new WorkspaceView(
                context.timeDisplayProperty(), context.diffService(), context.bookmarkService(),
                context.filterPresetService(), context.backgroundExecutor(),
                this::goHome, this::refresh, this::switchRepository, this::openOther,
                this::openGeneralSettings);
        this.noticeBoard = new PersistenceNoticeBoard(java.util.List.of());
        this.noticeListener = notice -> Platform.runLater(() -> addPersistenceNotice(notice));
        // 先注册监听再读取启动期通知，避免两条路径之间错失运行期通知（PersistenceNoticeBoard 自带去重）
        context.persistence().addNoticeListener(noticeListener);
        for (PersistenceNotice notice : context.persistence().notices()) {
            noticeBoard.add(notice);
        }
        welcomeView.refreshRecent();
        checkRecentPaths();
        refreshNotices();

        // P2 是模态对话框，但它要 300 毫秒后才出现；这段窗口里用透明层接管鼠标，用过滤器吃掉键盘，
        // 让"加载一开始主窗口就不响应"成为连续的行为，而不是 300 毫秒后才成立（§2.1）
        inputBlocker.setPickOnBounds(true);
        inputBlocker.setVisible(false);
        inputBlocker.addEventFilter(MouseEvent.ANY, Event::consume);

        root.getChildren().addAll(content, inputBlocker);
        Scene scene = new Scene(root, DEFAULT_WIDTH, DEFAULT_HEIGHT);
        AppSettings initialSettings = context.settings();
        Appearance.update(initialSettings.theme(), initialSettings.styleMode(), initialSettings.themePalette(),
                initialSettings.uiFontSize());
        Appearance.apply(root);
        // 差异区初始值来自设置（§2.2.4 ⑤）：启动时注入一次，之后随设置保存更新
        workspaceView.applyDiffSettings(context.settings());
        context.settingsProperty().addListener((observable, previous, current) ->
                onSettingsChanged(previous, current));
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
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.DIGIT1, KeyCombination.SHORTCUT_DOWN), () -> {
            if (session != null) {
                workspaceView.showHistory();
            }
        });
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.DIGIT2, KeyCombination.SHORTCUT_DOWN), () -> {
            if (session != null) {
                workspaceView.showStats();
            }
        });
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.DIGIT3, KeyCombination.SHORTCUT_DOWN), () -> {
            if (session != null) {
                workspaceView.showBookmarks();
            }
        });
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.O, KeyCombination.SHORTCUT_DOWN),
                this::chooseFolder);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.COMMA, KeyCombination.SHORTCUT_DOWN),
                this::openGeneralSettings);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.F, KeyCombination.SHORTCUT_DOWN),
                this::focusFilter);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.D, KeyCombination.SHORTCUT_DOWN), () -> {
            if (session != null) {
                workspaceView.openBookmarkForCurrent();
            }
        });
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
        restoreWindowState();
        stage.setOnHidden(event -> {
            context.persistence().removeNoticeListener(noticeListener);
            abortLoading();
            saveCurrentActiveTab();
            saveWindowState();
            workspaceView.clear();
        });
        showWelcome();
        detectGitEnvironment();
        ensureSystemDarkModeDetected();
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
                // 这次本来就要 stat 每条记录：顺带把真实路径索引刷新好，
                // 之后界面线程的路径比较（切换仓库、重新定位）都能只查内存
                context.registry().refreshRealPathIndex();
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

            @Override
            public void remove(RepositoryRecord record) {
                removeRecent(record);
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
        if (inFlight != null) {
            return;
        }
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
     * 从列表移除（§2.2.1 ④、§2.2.6(c)、T24）：先统计缓存大小与关联的书签/方案数，再用 P9 确认，
     * 最后按所选方式执行。
     *
     * <p>统计要遍历 {@code cache/{repoId}}，放在后台；确认框在界面上弹出，默认按钮是"取消"。
     * 只读模式下什么都不做：这次运行本来就不写盘，也没有权限删别人的缓存目录。
     */
    private void removeRecent(RepositoryRecord record) {
        if (inFlight != null) {
            return;
        }
        if (!context.registry().canPersist()) {
            MessageDialog.inform(stage, "无法移除",
                    "当前处于只读模式：数据目录不可写，或数据文件来自更高版本的程序。"
                            + "本次运行不会修改 repositories.json，因此也不能把仓库从列表中移除。\n\n"
                            + "可以先恢复数据目录的写入权限再重新启动程序。");
            return;
        }
        Task<RepositoryRemovalService.InUse> task = new Task<>() {
            @Override
            protected RepositoryRemovalService.InUse call() {
                return context.removalService().inspect(record);
            }
        };
        task.setOnSucceeded(event -> {
            RepositoryRemovalService.InUse inUse = task.getValue();
            switch (MessageDialog.chooseRemoval(stage, record, inUse)) {
                case KEEP -> runRemoval(record, RepositoryRemovalService.Mode.KEEP_USER_DATA);
                case DELETE -> runRemoval(record, RepositoryRemovalService.Mode.DELETE_USER_DATA);
                case CANCEL -> {
                    // 用户放弃：什么都不写，列表保持原样
                }
            }
        });
        task.setOnFailed(event -> MessageDialog.inform(stage, "无法移除",
                "统计这个仓库的缓存占用时出错，暂时不能移除。可以稍后重试。"));
        context.runInBackground(task);
    }

    /**
     * 执行移除并刷新列表（§3.7）。删除缓存目录与写三个 JSON 都排队在后台，失败时列表不变。
     */
    private void runRemoval(RepositoryRecord record, RepositoryRemovalService.Mode mode) {
        Task<RepositoryRemovalService.Result> task = new Task<>() {
            @Override
            protected RepositoryRemovalService.Result call() {
                return context.removalService().remove(record, mode);
            }
        };
        task.setOnSucceeded(event -> {
            welcomeView.refreshRecent();
            checkRecentPaths();
        });
        task.setOnFailed(event -> MessageDialog.inform(stage, "移除失败",
                "写入数据文件时出错，最近列表没有改变。可以稍后重试；"
                        + "如果反复失败，请检查数据目录的磁盘空间与权限。"));
        context.runInBackground(task);
    }

    /**
     * 在后台确认新位置是 Git 仓库并取得根提交。
     *
     * <p>{@code inspect} 要读完整提交日志，大仓库下与打开仓库一样慢，所以这里和 {@link #load} 共用同一套
     * 保护：读取期间用 {@link #inputBlocker} 挡住重复点击与切换，结果只接受仍是最新的那一次，回首页/关窗时
     * {@link #abortLoading()} 会取消 token、结束 git 子进程（§2.1、#6 三轮审查）。
     */
    private void inspectForRelocation(RepositoryRecord record, Path chosen) {
        if (inFlight != null) {
            return;
        }
        CancellationToken token = new CancellationToken();
        Task<RelocationCheck> task = new Task<>() {
            @Override
            protected RelocationCheck call() throws Exception {
                RepositoryLocation location = context.repositoryLoader().inspect(chosen, token);
                // 占用检查要解析真实路径（磁盘），一并放到后台：界面线程只负责弹窗与写盘
                return new RelocationCheck(location, context.registry().findKnownRecord(location.root()));
            }
        };
        inFlight = new LoadAttempt(token, task);
        inputBlocker.setVisible(true);

        task.setOnSucceeded(event -> {
            if (!isCurrent(task)) {
                return;
            }
            if (inFlight.token.isCancelled()) {
                abortLoading();
                return;
            }
            finishLoading();
            applyRelocation(record, task.getValue());
        });
        task.setOnCancelled(event -> {
            if (!isCurrent(task)) {
                return;
            }
            abortLoading();
        });
        task.setOnFailed(event -> {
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
            onRelocationFailed(record, chosen, error);
        });
        context.runInBackground(task);
    }

    /**
     * 根提交一致：只更新 path，repoId 不变，书签、筛选方案与缓存随之保留；不一致时先请用户确认。
     * 同一个文件夹不能同时属于两条记录，否则最近列表里会出现两条指向同一位置的条目。
     */
    private void applyRelocation(RepositoryRecord record, RelocationCheck check) {
        RepositoryLocation location = check.location();
        // 读取期间可能已经置顶或改名：以最新记录为准，避免把旧快照写回去
        RepositoryRecord current = context.registry().findById(record.repoId()).orElse(record);
        // 占用检查的结果在后台任务里算好（链接写法的老记录也能识破），界面线程不再解析路径
        Optional<RepositoryRecord> occupied = check.occupant();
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

    /**
     * 重新定位的后台检查结果：新位置的信息，以及这个位置是否已经被另一条记录占用。
     *
     * <p>放在一个不可变对象里一起回传，是为了让界面线程拿到结果后直接弹窗 / 写盘，
     * 不再为了“这个位置是不是已有记录”去解析真实路径（§1.2 界面不卡顿）。
     */
    private record RelocationCheck(RepositoryLocation location, Optional<RepositoryRecord> occupant) {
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

    /**
     * 未置顶的记录超过最近仓库数上限时，把最久未打开的按"保留书签与方案"的方式归档并删掉缓存
     * （§3.4.3 末段、§3.6⑤）。归档只隐藏记录，书签与方案原样保留，下次打开同一路径会自动恢复。
     *
     * <p>要删缓存目录，只能在后台做；归档了才需要刷新列表。
     */
    private void archiveExcessInBackground() {
        int maxRecent = context.settings().maxRecentRepos();
        Task<Integer> task = new Task<>() {
            @Override
            protected Integer call() {
                return context.registry().archiveExcess(maxRecent);
            }
        };
        task.setOnSucceeded(event -> {
            if (task.getValue() > 0) {
                welcomeView.refreshRecent();
            }
        });
        // 失败就保持原样：这只是一次空间回收，不值得打断用户，下次打开仓库时还会再算一遍
        context.runInBackground(task);
    }

    /** 工具栏"首页"（T20）：保存当前子页、回到 P1 并释放会话。 */
    void goHome() {
        abortLoading();
        saveCurrentActiveTab();
        session = null;
        workspaceView.clear();
        welcomeView.refreshRecent();
        checkRecentPaths();
        showWelcome();
    }

    /** 设置入口（T18）：任意页面都能打开，默认停在"常规"分组。 */
    private void openGeneralSettings() {
        openSettings(SettingsDialog.Section.GENERAL);
    }

    /** P1 的 Git 胶囊、P9 的"打开设置"直接进入"Git 环境"分组（§2.2.1 ①、§2.2.6 表 3）。 */
    private void openGitSettings() {
        openSettings(SettingsDialog.Section.GIT);
    }

    /**
     * 打开 P8（T18 → T19）。对话框只改副本；点"保存"后由 {@link #onSettingsChanged} 负责写盘与刷新。
     * 加载期间不打开第二个模态窗口（§2.1），与目录选择器保持一致。
     */
    private void openSettings(SettingsDialog.Section section) {
        if (inFlight != null) {
            return;
        }
        Optional<AppSettings> chosen = SettingsDialog.show(stage, context.settings(), section,
                context.registry(), context.persistence(), context.backgroundExecutor(),
                this::previewAppearance);
        if (chosen.isPresent()) {
            context.applySettings(chosen.get());
        } else {
            // 取消、关闭或按 Esc：还原预览期间改过的根节点样式类
            applyAppearance(context.settings());
        }
    }

    /** P8 外观项即时预览（§2.2.7 ①、T18）：只改根节点样式类与字号，不重建场景图。 */
    private void previewAppearance(AppSettings preview) {
        applyAppearance(preview);
    }

    /** 把设置中的外观四项应用到主窗口根节点；保存后与取消预览都走这里。 */
    private void applyAppearance(AppSettings settings) {
        Appearance.update(settings.theme(), settings.styleMode(), settings.themePalette(), settings.uiFontSize());
        Appearance.apply(root);
    }

    /**
     * 设置保存后立即生效（T19）：主题与字号重绘，最近仓库数影响 P1 列表与工作区下拉框，
     * git 路径变化后重新检测并更新胶囊。
     */
    private void onSettingsChanged(AppSettings previous, AppSettings current) {
        applyAppearance(current);
        workspaceView.applyDiffSettings(current);
        // 上限调小时，超出的记录要按"保留"方式归档并删缓存（§3.6⑤），否则列表看着变短、缓存却还占着
        if (previous == null || previous.maxRecentRepos() != current.maxRecentRepos()) {
            archiveExcessInBackground();
        }
        welcomeView.refreshRecent();
        if (session != null) {
            workspaceView.setRecent(context.registry().recentRepositories(current.maxRecentRepos()),
                    session.record().repoId());
        }
        if (!Objects.equals(previous == null ? null : previous.gitExecutable(), current.gitExecutable())) {
            detectGitEnvironment();
        }
        ensureSystemDarkModeDetected();
    }

    /** 启动时按 settings.json 恢复窗口位置、尺寸、最大化与 P3 分隔比例（§3.6 ⑧）。 */
    private void restoreWindowState() {
        WindowState state = context.settings().window();
        stage.setWidth(state.width());
        stage.setHeight(state.height());
        if (state.hasPosition() && isVisibleOnSomeScreen(state)) {
            stage.setX(state.x());
            stage.setY(state.y());
        }
        stage.setMaximized(state.maximized());
        workspaceView.setHistorySplit(state.historySplit());
    }

    /** 坐标可能来自已经拔掉的外接显示器：不在任何屏幕内时保持居中（表 10）。 */
    private static boolean isVisibleOnSomeScreen(WindowState state) {
        return !Screen.getScreensForRectangle(state.x(), state.y(), state.width(), state.height()).isEmpty();
    }

    /** 退出时写窗口状态与上次浏览目录（§3.6 ⑧、T25）。只在关闭时调用一次。 */
    private void saveWindowState() {
        double x = stage.getX();
        double y = stage.getY();
        int width = clamp((int) Math.round(stage.getWidth()), WindowState.MIN_WIDTH, WindowState.MAX_WIDTH);
        int height = clamp((int) Math.round(stage.getHeight()), WindowState.MIN_HEIGHT, WindowState.MAX_HEIGHT);
        // 分隔条能被拖到 0.3 以下：必须先收进范围，否则构造 WindowState 会抛异常，
        // 连带下面那句"保存浏览目录"和 workspaceView.clear() 都执行不到
        double split = WindowState.clampSplit(workspaceView.historySplit());
        Double savedX = Double.isFinite(x) ? x : null;
        Double savedY = Double.isFinite(y) ? y : null;
        WindowState state = new WindowState(savedX, savedY, width, height, stage.isMaximized(), split);
        context.persistSettings(context.settings()
                .withWindow(state)
                .withLastBrowseDir(savedBrowseDirectoryText()));
    }

    /** 退出时要记下的浏览目录；超过表 9 的长度上限就丢掉，不能让关窗流程因为一个路径而中断。 */
    private String savedBrowseDirectoryText() {
        if (lastBrowsedDirectory == null) {
            return null;
        }
        String text = lastBrowsedDirectory.toString();
        return text.length() <= AppSettings.MAX_PATH_LENGTH ? text : null;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    /** settings.json 里的 lastBrowseDir；文件被手工改坏时按未设置处理。 */
    private Path savedBrowseDirectory() {
        String text = context.settings().lastBrowseDir();
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return Path.of(text);
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /**
     * “跟随系统”主题（§2.2.7 ①、ADR-0001）。
     *
     * <p>JavaFX 22 的 {@code Platform.getPreferences()} 直接给出系统深浅色，不需要子进程，
     * 也不会被 Windows 的组策略拦住；同时监听 {@code colorSchemeProperty()}，
     * 用户在系统里切换深浅色时立即跟着变，而不是只在启动时读一次。读不到时按浅色处理。
     */
    private void ensureSystemDarkModeDetected() {
        if (systemDarkRequested) {
            return;
        }
        systemDarkRequested = true;
        Platform.Preferences preferences = Platform.getPreferences();
        if (preferences == null) {
            applySystemColorScheme(null);
            Appearance.apply(root);
            return;
        }
        applySystemColorScheme(preferences.getColorScheme());
        Appearance.apply(root);
        preferences.colorSchemeProperty().addListener((observable, previous, current) -> {
            applySystemColorScheme(current);
            // 用户选的是"浅色""深色"时这个监听不影响结果，重绘也无副作用
            if (context.settings().theme() == Theme.SYSTEM) {
                Appearance.apply(root);
            }
        });
    }

    /** {@code ColorScheme} 只有浅色与深色两种取值；null（平台不支持）按浅色处理。 */
    private static void applySystemColorScheme(ColorScheme scheme) {
        Appearance.setSystemDark(scheme == ColorScheme.DARK);
    }

    /** P1 底部数据目录或恢复提示：在文件管理器中打开。启动外部进程不放在 JavaFX 应用线程上。 */
    void openDataDirectory() {
        FileManager.openInBackground(context.backgroundExecutor(), context.persistence().dataDirectory());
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
        LoadTask task = new LoadTask(context.repositoryLoader(), path, token, countsAsOpen,
                () -> context.registry().findKnownRecord(path));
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
            if (session != null && countsAsOpen) {
                if (session.record().repoId().equals(loaded.record().repoId())) {
                    // 工作区通过 Ctrl+O 重开当前仓库（含子目录）时，保留内存中的当前子页（#12）
                    loaded = loaded.withLastActiveTab(workspaceView.activeTab());
                } else {
                    saveCurrentActiveTab();
                }
            }
            // 写 repositories.json 是"打开仓库"的最后一步（§2.3.2 ③）：只有成功打开才会走到这里。
            // 在 JavaFX 应用线程序列化快照，写线程只处理字符串。
            context.registry().recordOpened(loaded.record());
            archiveExcessInBackground();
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
        onOpenFailed(path, error, countsAsOpen, task.knownRecord());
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

    /**
     * T04 / T05：显示 P9，按用户选择决定下一步。
     *
     * @param knownRecord 后台打开任务预查到的最近仓库记录；用来决定是否给“重新定位…”（表 3 第一行）。
     *                    预查在后台完成，界面线程这里不再解析真实路径（§1.2 界面不卡顿）
     */
    private void onOpenFailed(Path path, Throwable error, boolean countsAsOpen,
                              Optional<RepositoryRecord> knownRecord) {
        ErrorInfo info = error instanceof OpenFailure failure ? failure.info() : ErrorInfo.from(error, path);
        Optional<RepositoryRecord> source = Objects.requireNonNull(knownRecord, "knownRecord");
        if (source.isPresent()) {
            info = info.withRelocateAction();
        }
        if (info.type() == ErrorType.GIT_MISSING || info.type() == ErrorType.GIT_TOO_OLD) {
            // Git 环境可能刚被改动（用户装了 Git），重新检测以刷新胶囊
            detectGitEnvironment();
        }
        showOpenFailure(path, source.orElse(null), info, countsAsOpen);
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
                // 记录来自后台预查（或在别处已经拿到）；拿不到时这条错误本来就不会带“重新定位…”
                if (source != null) {
                    relocateRecent(source);
                }
            }
            case RETRY -> {
                if (retryPath != null) {
                    load(retryPath, countsAsOpen);
                }
            }
            case OPEN_SETTINGS -> openGitSettings();
            default -> {
                // 关闭：什么都不做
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

    /** Ctrl+F：把光标移到当前子页的搜索框——P3 筛选关键词、P6 书签搜索（§2.3.5 表 5）。 */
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
        cancelStage2();
        session = newSession;
        // 下次打开目录选择器时从这里开始：仓库根目录比用户输入的那一层更有用
        lastBrowsedDirectory = newSession.repoRoot();
        workspaceView.setSession(newSession,
                context.registry().recentRepositories(context.settings().maxRecentRepos()), resetFilters);
        content.getChildren().setAll(workspaceView);
        String name = newSession.hasCommits() ? newSession.displayName() : newSession.displayName() + "（空仓库）";
        stage.setTitle(BASE_TITLE + " — " + name);
        if (!newSession.statsReady()) {
            startStage2Stats(newSession);
        }
    }

    private void cancelStage2() {
        if (stage2Token != null) {
            stage2Token.cancel();
            stage2Token = null;
        }
    }

    private void startStage2Stats(RepositorySession stage1Session) {
        final edu.pbl.gitviz.service.RepositoryLoader loader = context.repositoryLoader();
        final CancellationToken token = new CancellationToken();
        stage2Token = token;
        Task<Void> stage2Task = new Task<>() {
            @Override
            protected Void call() throws Exception {
                RepositorySession fullSession = loader.completeFullStats(stage1Session, token);
                if (token.isCancelled()) {
                    return null;
                }
                Platform.runLater(() -> {
                    if (stage2Token != token || token.isCancelled() || session != stage1Session) {
                        return;
                    }
                    session = fullSession;
                    workspaceView.updateSessionStats(fullSession);
                });

                edu.pbl.gitviz.service.CacheStatus cacheStatus;
                try {
                    cacheStatus = loader.writeCacheForSession(fullSession, token);
                } catch (OpenFailure failure) {
                    if (failure.isCancellation() || token.isCancelled()) {
                        return null;
                    }
                    cacheStatus = edu.pbl.gitviz.service.CacheStatus.writeFailed();
                } catch (RuntimeException e) {
                    if (token.isCancelled()) {
                        return null;
                    }
                    cacheStatus = edu.pbl.gitviz.service.CacheStatus.writeFailed();
                }
                final edu.pbl.gitviz.service.CacheStatus finalStatus = cacheStatus;
                Platform.runLater(() -> {
                    if (stage2Token == token) {
                        stage2Token = null;
                        if (!token.isCancelled() && session == fullSession) {
                            session = fullSession.withCacheStatus(finalStatus);
                            workspaceView.updateCacheStatus(finalStatus);
                        }
                    }
                });
                return null;
            }
        };
        stage2Task.setOnFailed(event -> clearStage2Token(token));
        stage2Task.setOnCancelled(event -> clearStage2Token(token));
        context.runInBackground(stage2Task);
    }

    private void clearStage2Token(CancellationToken token) {
        if (stage2Token == token) {
            stage2Token = null;
        }
    }

    /** 目录选择器的初始位置：上次浏览的目录；它已不存在时回到用户主目录。 */
    private Path initialDirectory() {
        if (lastBrowsedDirectory != null && Files.isDirectory(lastBrowsedDirectory)) {
            return lastBrowsedDirectory;
        }
        Path home = Path.of(System.getProperty("user.home", "."));
        return Files.isDirectory(home) ? home : null;
    }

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

    /** T20 / T25：离开当前仓库回到首页或关闭窗口前，把内存中的当前子页写入 repositories.json。 */
    private void saveCurrentActiveTab() {
        cancelStage2();
        if (session != null) {
            context.registry().updateLastActiveTab(session.record().repoId(), workspaceView.activeTab());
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
