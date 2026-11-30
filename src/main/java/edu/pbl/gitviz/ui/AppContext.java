package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.persistence.AtomicFileWriter;
import edu.pbl.gitviz.persistence.DataDirectory;
import edu.pbl.gitviz.persistence.PersistenceExecutor;
import edu.pbl.gitviz.persistence.RepositoryStore;
import edu.pbl.gitviz.service.RepositoryLoader;
import edu.pbl.gitviz.service.TimeDisplay;
import edu.pbl.gitviz.service.git.GitService;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.concurrent.Task;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 界面层用到的服务与共享状态，程序启动时创建一份。
 */
public final class AppContext {

    /** 退出时等待写线程的最长时间（T25）。 */
    private static final Duration SHUTDOWN_TIMEOUT = Duration.ofSeconds(3);

    private final DataDirectory dataDirectory;
    private final PersistenceExecutor persistence;
    private final RepositoryStore repositoryStore;
    private final RepositoryLoader repositoryLoader;
    private final ObjectProperty<TimeDisplay> timeDisplay = new SimpleObjectProperty<>(TimeDisplay.defaults());
    private final ExecutorService background;
    private final String startupWarning;

    private AppContext(DataDirectory dataDirectory, PersistenceExecutor persistence,
                       RepositoryStore repositoryStore, RepositoryLoader repositoryLoader,
                       String startupWarning) {
        this.dataDirectory = dataDirectory;
        this.persistence = persistence;
        this.repositoryStore = repositoryStore;
        this.repositoryLoader = repositoryLoader;
        this.startupWarning = startupWarning;
        AtomicInteger counter = new AtomicInteger();
        this.background = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "gitviz-background-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * 首次启动时创建 {@code ~/.gitviz} 并清理残留的临时文件，然后读入仓库记录（§3.6 ①）。
     * 数据文件读不出来时进入只读模式：界面仍可用，但不会覆盖用户的文件（完整恢复逻辑见 #5）。
     */
    public static AppContext createDefault() {
        DataDirectory data = DataDirectory.defaultLocation();
        PersistenceExecutor persistence = new PersistenceExecutor(new AtomicFileWriter(),
                failure -> System.err.println("写入数据文件失败：" + failure.getMessage()));
        Clock clock = Clock.systemDefaultZone();
        String warning = null;
        RepositoryStore store;
        try {
            data.createIfMissing();
            data.deleteStaleTempFiles();
            store = RepositoryStore.load(data, persistence, clock);
        } catch (IOException e) {
            store = RepositoryStore.readOnly(data, persistence, clock);
            warning = "无法读取已有的仓库记录，程序以只读方式运行，本次不会覆盖数据文件。\n"
                    + "文件：" + data.repositoriesFile() + "\n原因：" + e.getMessage();
        }
        RepositoryLoader loader = new RepositoryLoader(new GitService(), store);
        return new AppContext(data, persistence, store, loader, warning);
    }

    public DataDirectory dataDirectory() {
        return dataDirectory;
    }

    public RepositoryStore repositoryStore() {
        return repositoryStore;
    }

    public RepositoryLoader repositoryLoader() {
        return repositoryLoader;
    }

    /** 启动时的提示（数据文件无法读取）；正常情况下为空。由窗口在显示后弹出。 */
    public Optional<String> startupWarning() {
        return Optional.ofNullable(startupWarning);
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

    /** 退出：停止后台任务，并等排队中的写盘完成（最多 3 秒，T25）。 */
    public void shutdown() {
        background.shutdownNow();
        persistence.close(SHUTDOWN_TIMEOUT);
    }
}
