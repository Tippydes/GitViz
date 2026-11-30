package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.persistence.AtomicFileWriter;
import edu.pbl.gitviz.persistence.DataDirectory;
import edu.pbl.gitviz.persistence.PersistenceExecutor;
import edu.pbl.gitviz.persistence.RepositoryStore;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * 仓库登记簿（服务层）：repositories.json 的读写门面与“最近打开的仓库”规则。
 *
 * <p>界面层只依赖本类，不接触持久化层的 {@code DataDirectory}、{@code PersistenceExecutor}、
 * {@code RepositoryStore}，以维持“界面层 → 服务层 → 持久化层”的单向依赖（§1.3）。
 *
 * <p>{@link #recentRepositories()} 已经把置顶、时间倒序、上限与归档过滤都算好了，
 * 界面不需要再知道这些规则（§2.2.1 ③、§3.4.3 表 11）。
 */
public final class RepositoryRegistry implements AutoCloseable {

    /** 退出时等待写线程的最长时间（T25）。 */
    private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(3);

    private final DataDirectory data;
    private final PersistenceExecutor executor;
    private final RepositoryStore store;

    private RepositoryRegistry(DataDirectory data, PersistenceExecutor executor, RepositoryStore store) {
        this.data = data;
        this.executor = executor;
        this.store = store;
    }

    /** 使用真实数据目录 {@code ~/.gitviz}（§3.2）。 */
    public static RepositoryRegistry openDefault() {
        try {
            return open(DataDirectory.defaultLocation().path(), Clock.systemDefaultZone());
        } catch (IOException e) {
            throw new IllegalStateException("无法准备数据目录 " + DataDirectory.defaultLocation().path()
                    + "：" + e.getMessage(), e);
        }
    }

    /**
     * 首次启动时创建数据目录并清理残留的 {@code .tmp}，然后读入仓库记录（§3.6 ①）。
     *
     * <p>数据文件读不出来时以空列表启动：损坏恢复（备份、提示、只读）由 #5 实现，
     * 本 ticket 只保证程序仍能启动。
     */
    public static RepositoryRegistry open(Path dataRoot, Clock clock) throws IOException {
        DataDirectory data = new DataDirectory(dataRoot);
        data.createIfMissing();
        data.deleteStaleTempFiles();
        PersistenceExecutor executor = new PersistenceExecutor(new AtomicFileWriter(),
                failure -> System.err.println("写入数据文件失败：" + failure.getMessage()));
        return new RepositoryRegistry(data, executor, loadOrEmpty(data, executor, clock));
    }

    private static RepositoryStore loadOrEmpty(DataDirectory data, PersistenceExecutor executor, Clock clock) {
        try {
            return RepositoryStore.load(data, executor, clock);
        } catch (IOException e) {
            System.err.println("无法读取 " + data.repositoriesFile() + "：" + e.getMessage());
            return RepositoryStore.empty(data, executor, clock);
        }
    }

    /** 数据目录位置，用于 P1 底部显示（§2.2.1 ⑤）。 */
    public Path dataDirectory() {
        return data.path();
    }

    /** 全部记录（含已归档的）。 */
    public List<RepositoryRecord> records() {
        return store.records();
    }

    /** 最近仓库列表：已按置顶、最近打开时间排序并应用上限，界面直接显示即可。 */
    public List<RepositoryRecord> recentRepositories() {
        return RecentRepos.visible(store.records(), RecentRepos.DEFAULT_MAX_RECENT, "").visible();
    }

    /** 两个路径是否指向同一个仓库：经子目录、符号链接或大小写差异都能识别。 */
    public boolean isSameRepository(Path first, Path second) {
        return RepositoryStore.pathKey(first).equals(RepositoryStore.pathKey(second));
    }

    /** 这次打开应该落到的记录（不写盘）。 */
    public RepositoryRecord prepareOpen(Path repoRoot, String rootCommitHash, int commitCount) {
        return store.prepareOpen(repoRoot, rootCommitHash, commitCount);
    }

    /** 刷新应该落到的记录（不写盘，不增加打开次数）。 */
    public RepositoryRecord prepareRefresh(Path repoRoot, String rootCommitHash, int commitCount) {
        return store.prepareRefresh(repoRoot, rootCommitHash, commitCount);
    }

    /**
     * 记录一次成功的打开并写盘。只在打开流程成功后的最后一步调用（§2.3.2 ③），
     * 失败或取消时不会留下记录。
     */
    public void recordOpened(RepositoryRecord record) {
        store.commit(Objects.requireNonNull(record, "record"));
    }

    /** 等待排队的写盘完成；退出流程与测试使用。 */
    public boolean awaitWrites(Duration timeout) {
        try {
            return executor.awaitIdle(timeout);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 退出：停止写线程，最多等 3 秒（T25）。 */
    @Override
    public void close() {
        executor.close(CLOSE_TIMEOUT);
    }
}
