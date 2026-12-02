package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.service.AppAlreadyRunningException;
import edu.pbl.gitviz.service.BookmarkService;
import edu.pbl.gitviz.service.DiffService;
import edu.pbl.gitviz.service.PersistenceService;
import edu.pbl.gitviz.service.RepositoryLoader;
import edu.pbl.gitviz.service.RepositoryRegistry;
import edu.pbl.gitviz.service.TimeDisplay;
import edu.pbl.gitviz.service.git.GitService;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.concurrent.Task;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 界面层用到的服务与共享状态，程序启动时创建一份。
 *
 * <p>这里只持有服务层的对象：持久化层的类由 {@link PersistenceService} 与 {@link RepositoryRegistry}
 * 在内部使用，界面层不直接接触（§1.3 单向依赖）。
 */
public final class AppContext {

    private final GitService gitService;
    private final PersistenceService persistence;
    private final RepositoryRegistry registry;
    private final BookmarkService bookmarkService;
    private final RepositoryLoader repositoryLoader;
    private final DiffService diffService;
    private final ObjectProperty<TimeDisplay> timeDisplay = new SimpleObjectProperty<>(TimeDisplay.defaults());
    private final ExecutorService background;

    private AppContext(GitService gitService, PersistenceService persistence,
                       RepositoryRegistry registry, BookmarkService bookmarkService,
                       RepositoryLoader repositoryLoader,
                       DiffService diffService) {
        this.gitService = gitService;
        this.persistence = persistence;
        this.registry = registry;
        this.bookmarkService = bookmarkService;
        this.repositoryLoader = repositoryLoader;
        this.diffService = diffService;
        AtomicInteger counter = new AtomicInteger();
        this.background = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "gitviz-background-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * 启动共享持久化生命周期（含单实例锁、只读探测、日志初始化与数据恢复），
     * 并加载仓库记录（§3.6 ①、T01）。
     */
    public static AppContext createDefault() throws AppAlreadyRunningException {
        GitService gitService = new GitService();
        PersistenceService persistence = PersistenceService.openDefault();
        try {
            RepositoryRegistry registry = RepositoryRegistry.open(persistence);
            BookmarkService bookmarkService = BookmarkService.open(persistence, registry);
            return new AppContext(gitService, persistence, registry, bookmarkService,
                    registry.newLoader(gitService), new DiffService(gitService));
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

    public BookmarkService bookmarkService() {
        return bookmarkService;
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
