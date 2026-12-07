package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.AppSettings;
import edu.pbl.gitviz.service.AppAlreadyRunningException;
import edu.pbl.gitviz.service.BookmarkService;
import edu.pbl.gitviz.service.DiffService;
import edu.pbl.gitviz.service.FilterPresetService;
import edu.pbl.gitviz.service.PersistenceService;
import edu.pbl.gitviz.service.RepositoryLoader;
import edu.pbl.gitviz.service.RepositoryRegistry;
import edu.pbl.gitviz.service.RepositoryRemovalService;
import edu.pbl.gitviz.service.SettingsService;
import edu.pbl.gitviz.service.TimeDisplay;
import edu.pbl.gitviz.service.git.GitService;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.concurrent.Task;

import java.time.ZoneId;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 界面层用到的服务与共享状态，程序启动时创建一份。
 *
 * <p>这里只持有服务层的对象：持久化层的类由 {@link PersistenceService}、{@link RepositoryRegistry}、
 * {@link SettingsService} 与 {@link BookmarkService} 在内部使用，界面层不直接接触（§1.3 单向依赖）。
 */
public final class AppContext {

    private final PersistenceService persistence;
    private final RepositoryRegistry registry;
    private final SettingsService settingsService;
    private final BookmarkService bookmarkService;
    private final FilterPresetService filterPresetService;
    private final RepositoryRemovalService removalService;
    private final DiffService diffService;
    private final ObjectProperty<AppSettings> settings;
    private final ObjectProperty<TimeDisplay> timeDisplay;
    private final ExecutorService background;

    /** 随设置中的 git 可执行文件变化而替换；差异读取经 Supplier 在后台线程跟随（#18），volatile 保证跨线程可见性。 */
    private volatile GitService gitService;
    private volatile RepositoryLoader repositoryLoader;

    private AppContext(GitService gitService, PersistenceService persistence,
                       RepositoryRegistry registry, SettingsService settingsService,
                       BookmarkService bookmarkService, FilterPresetService filterPresetService,
                       RepositoryRemovalService removalService) {
        this.gitService = Objects.requireNonNull(gitService, "gitService");
        this.persistence = Objects.requireNonNull(persistence, "persistence");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.settingsService = Objects.requireNonNull(settingsService, "settingsService");
        this.bookmarkService = Objects.requireNonNull(bookmarkService, "bookmarkService");
        this.filterPresetService = Objects.requireNonNull(filterPresetService, "filterPresetService");
        this.removalService = Objects.requireNonNull(removalService, "removalService");
        this.repositoryLoader = registry.newLoader(gitService);
        this.diffService = new DiffService(() -> this.gitService);

        AppSettings initial = settingsService.settings();
        // 缓存开关在构造时就生效：否则启动后第一次打开仓库仍会读写缓存（#19、§3.4.2 cacheEnabled）
        registry.setCacheEnabled(initial.cacheEnabled());
        this.settings = new SimpleObjectProperty<>(initial);
        this.timeDisplay = new SimpleObjectProperty<>(TimeDisplay.of(initial, ZoneId.systemDefault()));

        AtomicInteger counter = new AtomicInteger();
        this.background = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "gitviz-background-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * 启动共享持久化生命周期（含单实例锁、只读探测、日志初始化与数据恢复），
     * 加载仓库记录与设置（§3.6 ①、T01）。
     */
    public static AppContext createDefault() throws AppAlreadyRunningException {
        PersistenceService persistence = PersistenceService.openDefault();
        try {
            SettingsService settingsService = SettingsService.open(persistence);
            GitService gitService = newGitService(settingsService.settings());
            RepositoryRegistry registry = RepositoryRegistry.open(persistence);
            BookmarkService bookmarkService = BookmarkService.open(persistence, registry);
            FilterPresetService filterPresetService = FilterPresetService.open(persistence, registry);
            RepositoryRemovalService removalService =
                    new RepositoryRemovalService(registry, bookmarkService, filterPresetService);
            return new AppContext(gitService, persistence, registry, settingsService,
                    bookmarkService, filterPresetService, removalService);
        } catch (RuntimeException e) {
            persistence.close();
            throw e;
        }
    }

    public PersistenceService persistence() {
        return persistence;
    }

    public RepositoryRegistry registry() {
        return registry;
    }

    public SettingsService settingsService() {
        return settingsService;
    }

    /** 当前设置；界面用 {@link #settingsProperty()} 跟踪变化。 */
    public AppSettings settings() {
        return settings.get();
    }

    /**
     * 设置变化（保存后）会更新这个属性：主题、字号、时间显示、最近仓库数都监听它。
     * 只在 JavaFX 应用线程读写。
     */
    public ReadOnlyObjectProperty<AppSettings> settingsProperty() {
        return settings;
    }

    /**
     * 应用并保存新设置（T19、§3.6 ⑤）：写 settings.json，替换时间显示规则；
     * git 可执行文件变化时重建 {@link GitService} 与 {@link RepositoryLoader}，后续读取立即使用新路径。
     */
    public void applySettings(AppSettings next) {
        Objects.requireNonNull(next, "next");
        AppSettings previous = settings.get();
        AppSettings saved = settingsService.save(next);
        if (!Objects.equals(previous.gitExecutable(), saved.gitExecutable())) {
            this.gitService = newGitService(saved);
            this.repositoryLoader = registry.newLoader(gitService);
        }
        // 关闭缓存后，之后发起的打开流程既不读也不写缓存；已有文件保留（§3.4.2、#19）
        registry.setCacheEnabled(saved.cacheEnabled());
        timeDisplay.set(TimeDisplay.of(saved, ZoneId.systemDefault()));
        settings.set(saved);
    }

    /**
     * 只在退出时使用（§3.6 ⑧）：把窗口状态与上次浏览目录写盘，不触发界面刷新。
     */
    public void persistSettings(AppSettings next) {
        Objects.requireNonNull(next, "next");
        settingsService.save(next);
    }

    /** 按设置中的可执行文件创建 GitService；null 表示从 PATH 查找（实现在 service 层共用）。 */
    private static GitService newGitService(AppSettings settings) {
        return GitService.forExecutable(settings.gitExecutable());
    }

    public BookmarkService bookmarkService() {
        return bookmarkService;
    }

    public FilterPresetService filterPresetService() {
        return filterPresetService;
    }

    /** 「从列表移除」的流程编排（T24、§3.7）：跨 bookmarks / filter_presets / repositories 与缓存目录。 */
    public RepositoryRemovalService removalService() {
        return removalService;
    }

    public RepositoryLoader repositoryLoader() {
        return repositoryLoader;
    }

    public DiffService diffService() {
        return diffService;
    }

    /** 检测 Git 环境（启动时显示状态胶囊）用。只在后台线程调用。 */
    public GitService gitService() {
        return gitService;
    }

    /**
     * 当前的时间显示规则。所有显示时间的界面都监听它；设置页只需替换它的值。
     * 只在 JavaFX 应用线程读写。
     */
    public ObjectProperty<TimeDisplay> timeDisplayProperty() {
        return timeDisplay;
    }

    /** 在后台线程运行任务；Task 的回调会回到 JavaFX 应用线程。 */
    public void runInBackground(Task<?> task) {
        background.execute(task);
    }

    public Executor backgroundExecutor() {
        return background;
    }

    /** 退出：停止后台任务，排空排队写盘并释放单实例锁（最多等 3 秒，T25）。 */
    public void shutdown() {
        background.shutdownNow();
        registry.close();
        persistence.close();
    }
}
