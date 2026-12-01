package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.persistence.CacheStore;
import edu.pbl.gitviz.persistence.RepositoryStore;
import edu.pbl.gitviz.service.git.GitService;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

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
    private final CacheStore cache;

    private RepositoryRegistry(PersistenceService persistence, boolean ownsPersistence, RepositoryStore store,
                               CacheStore cache) {
        this.persistence = Objects.requireNonNull(persistence, "persistence");
        this.ownsPersistence = ownsPersistence;
        this.store = Objects.requireNonNull(store, "store");
        this.cache = Objects.requireNonNull(cache, "cache");
    }

    /**
     * 在共享的 {@link PersistenceService} 上打开仓库登记簿；关闭登记簿时不会关闭共享的生命周期。
     *
     * <p>顺带清理没有对应仓库记录的缓存目录（§3.6①）：只列目录名，不读缓存内容，
     * 所以启动时间不随仓库数量增长。
     */
    public static RepositoryRegistry open(PersistenceService persistence) {
        Objects.requireNonNull(persistence, "persistence");
        return open(persistence, false, RepositoryStore.load(persistence.runtime()));
    }

    /** 独立打开（供单测使用）：内部创建并管理自己的 {@link PersistenceService}，关闭时一并释放锁与写线程。 */
    public static RepositoryRegistry open(Path dataRoot, Clock clock) throws AppAlreadyRunningException {
        PersistenceService persistence = PersistenceService.open(dataRoot, clock);
        return open(persistence, true, RepositoryStore.load(persistence.runtime()));
    }

    private static RepositoryRegistry open(PersistenceService persistence, boolean ownsPersistence,
                                           RepositoryStore store) {
        CacheStore cache = persistence.runtime().newCacheStore();
        RepositoryRegistry registry = new RepositoryRegistry(persistence, ownsPersistence, store, cache);
        registry.deleteOrphanedCaches();
        return registry;
    }

    /**
     * 启动时清理残留的缓存目录（§3.6①）：写缓存和写 repositories.json 之间崩溃、或仓库记录被手工删掉时，
     * 会留下没有记录指向的 {@code cache/{repoId}}。
     */
    private void deleteOrphanedCaches() {
        if (persistence.isReadOnly()) {
            // 只读模式不写盘，也就不删任何东西
            return;
        }
        Set<String> liveRepoIds = new HashSet<>();
        for (RepositoryRecord record : store.records()) {
            liveRepoIds.add(record.repoId());
        }
        cache.deleteOrphanedCaches(liveRepoIds);
    }

    /** 数据目录位置，用于 P1 底部显示（§2.2.1 ⑤）。 */
    public Path dataDirectory() {
        return persistence.dataDirectory();
    }

    /** 组装"打开仓库"流程；只有服务层同时知道存储、缓存与 git，界面层不必接触持久化层。 */
    public RepositoryLoader newLoader(GitService git) {
        return new RepositoryLoader(git, store, cache);
    }

    /** 分析缓存；只有服务层与持久化层内部使用（#19 的缓存开关与占用统计从这里接）。 */
    CacheStore cache() {
        return cache;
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
