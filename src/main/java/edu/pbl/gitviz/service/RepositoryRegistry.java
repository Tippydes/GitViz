package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.persistence.PersistenceRuntime;
import edu.pbl.gitviz.persistence.RepositoryStore;
import edu.pbl.gitviz.service.git.GitService;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * 仓库登记簿（服务层）：repositories.json 的读写门面与“最近打开的仓库”规则。
 *
 * <p>界面层只依赖本类与 {@link PersistenceService}，不接触持久化层的类，
 * 以维持“界面层 → 服务层 → 持久化层”的单向依赖（§1.3）。
 *
 * <p>{@link #recentRepositories(String)} 已经把置顶、时间倒序、上限与归档过滤都算好了，
 * 界面不需要再知道这些规则（§2.2.1 ③、§3.4.3 表 11）。
 */
public final class RepositoryRegistry implements AutoCloseable {

    private final PersistenceService persistence;
    private final boolean ownsPersistence;
    private final RepositoryStore store;

    private RepositoryRegistry(PersistenceService persistence, boolean ownsPersistence, RepositoryStore store) {
        this.persistence = Objects.requireNonNull(persistence, "persistence");
        this.ownsPersistence = ownsPersistence;
        this.store = Objects.requireNonNull(store, "store");
    }

    /** 使用真实数据目录 {@code ~/.gitviz}（§3.2）；后续任务接入界面启动提示时将改由 {@link PersistenceService} 直接处理锁冲突。 */
    public static RepositoryRegistry openDefault() {
        try {
            PersistenceService persistence = PersistenceService.openDefault();
            return new RepositoryRegistry(persistence, true, loadOrEmpty(persistence.runtime()));
        } catch (AppAlreadyRunningException e) {
            throw new IllegalStateException("程序已在运行：" + e.dataDirectory(), e);
        }
    }

    /** 在共享的 {@link PersistenceService} 上打开仓库登记簿；关闭登记簿时不会关闭共享的生命周期。 */
    public static RepositoryRegistry open(PersistenceService persistence) {
        Objects.requireNonNull(persistence, "persistence");
        return new RepositoryRegistry(persistence, false, loadOrEmpty(persistence.runtime()));
    }

    /** 独立打开（供单测使用）：内部创建并管理自己的 {@link PersistenceService}，关闭时一并释放锁与写线程。 */
    public static RepositoryRegistry open(Path dataRoot, Clock clock) throws AppAlreadyRunningException {
        PersistenceService persistence = PersistenceService.open(dataRoot, clock);
        return new RepositoryRegistry(persistence, true, loadOrEmpty(persistence.runtime()));
    }

    private static RepositoryStore loadOrEmpty(PersistenceRuntime runtime) {
        try {
            return RepositoryStore.load(runtime);
        } catch (IOException e) {
            // 读不出来就让本次运行只用内存，绝不写盘：否则下一次打开仓库会覆写原文件，
            // 还会把损坏内容复制成 .bak 顶掉原本完好的备份（完整恢复在下一小任务实现）
            Path file = runtime.dataDirectory().repositoriesFile();
            runtime.log().warn("无法读取 " + file, e);
            System.err.println("无法读取 " + file + "：" + e.getMessage());
            return RepositoryStore.unsaved(runtime);
        }
    }

    /** 数据目录位置，用于 P1 底部显示（§2.2.1 ⑤）。 */
    public Path dataDirectory() {
        return persistence.dataDirectory();
    }

    /** 组装"打开仓库"流程；只有服务层同时知道存储与 git，界面层不必接触持久化层。 */
    public RepositoryLoader newLoader(GitService git) {
        return new RepositoryLoader(git, store);
    }

    /** 全部记录（含已归档的）。测试与同包内的规则计算使用。 */
    List<RepositoryRecord> records() {
        return store.records();
    }

    /**
     * 最近仓库列表，已按置顶、最近打开时间排序并应用上限；下拉框这类不需要过滤的场景直接用它。
     *
     * @see #recentRepositories(String)
     */
    public List<RepositoryRecord> recentRepositories() {
        return recentRepositories("").visible();
    }

    /**
     * 按过滤词计算最近仓库列表：归档过滤、置顶优先、时间倒序、上限都在这里完成。
     *
     * <p>必须在<b>过滤之后</b>再截断到上限，否则第 11 条起的仓库会连搜都搜不到（§2.2.1 ③）。
     * 界面只负责把 {@link RecentRepos.Listing} 显示出来，不再重复套用规则。
     *
     * @param filter 名称或路径的过滤文字，空串表示不过滤
     */
    public RecentRepos.Listing recentRepositories(String filter) {
        return RecentRepos.visible(store.records(), RecentRepos.DEFAULT_MAX_RECENT, filter);
    }

    /** 两个路径是否指向同一个仓库：经子目录、符号链接或大小写差异都能识别。 */
    public boolean isSameRepository(Path first, Path second) {
        return RepositoryStore.pathKey(first).equals(RepositoryStore.pathKey(second));
    }

    /**
     * 记录一次成功的打开并写盘。只在打开流程成功后的最后一步调用（§2.3.2 ③），
     * 失败或取消时不会留下记录。
     */
    public void recordOpened(RepositoryRecord record) {
        store.commit(Objects.requireNonNull(record, "record"));
    }

    /** 等待排队的写盘完成；退出流程与测试使用。 */
    boolean awaitWrites(Duration timeout) {
        return persistence.awaitWrites(timeout);
    }

    /** 若当前登记簿独占管理 {@link PersistenceService}，则一并等待写线程排空并释放单实例锁。 */
    @Override
    public void close() {
        if (ownsPersistence) {
            persistence.close();
        }
    }
}
