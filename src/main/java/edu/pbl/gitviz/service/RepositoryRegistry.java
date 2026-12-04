package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.ActiveTab;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.persistence.AnalysisCache;
import edu.pbl.gitviz.persistence.RepositoryStore;
import edu.pbl.gitviz.service.git.GitService;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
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
    private final AnalysisCache cache;

    private RepositoryRegistry(PersistenceService persistence, boolean ownsPersistence, RepositoryStore store,
                               AnalysisCache cache) {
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
        AnalysisCache cache = persistence.runtime().newAnalysisCache();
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

    /**
     * 分析缓存总开关（#19、§3.4.2 {@code cacheEnabled}）：关闭后打开仓库既不读也不写缓存，
     * 已有缓存文件保留。只影响之后发起的打开流程；已加载到内存的会话不受影响。
     *
     * <p>{@link edu.pbl.gitviz.persistence.AnalysisCache#setEnabled} 只改一个 volatile 字段，不碰磁盘，
     * 因此可以在 JavaFX 应用线程调用。
     */
    public void setCacheEnabled(boolean enabled) {
        cache.setEnabled(enabled);
    }

    /**
     * 统计缓存占用（#19、§2.2.7 ④）：要遍历 {@code cache/} 下的文件，<b>只能在后台线程调用</b>。
     */
    public CacheUsage cacheUsage() {
        AnalysisCache.Usage usage = cache.usage();
        return new CacheUsage(usage.repos(), usage.bytes());
    }

    /**
     * 清除全部缓存（#19、§3.6⑤）：逐个仓库先删 {@code meta.json} 再删 CSV，阻塞到写线程删完，
     * <b>只能在后台线程调用</b>。只读模式下不执行任何删除，返回的 {@link CacheClearResult#skipped()} 为 true。
     */
    public CacheClearResult clearAllCaches() {
        AnalysisCache.ClearResult result = cache.clearAll();
        return new CacheClearResult(result.repos(), result.bytes(), result.skipped());
    }

    /** 组装"打开仓库"流程；只有服务层同时知道存储、缓存与 git，界面层不必接触持久化层。 */
    public RepositoryLoader newLoader(GitService git) {
        return new RepositoryLoader(git, store, cache);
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
        return recentRepositories(RecentRepos.DEFAULT_MAX_RECENT);
    }

    /**
     * 同 {@link #recentRepositories()}，但使用设置中的最近仓库数上限（§3.4.2 的 {@code maxRecentRepos}）。
     *
     * @param maxRecent 未置顶记录的上限，1～30
     */
    public List<RepositoryRecord> recentRepositories(int maxRecent) {
        return recentRepositories(maxRecent, "").visible();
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
        return recentRepositories(RecentRepos.DEFAULT_MAX_RECENT, filter);
    }

    /**
     * 按设置中的上限与过滤词计算最近仓库列表。
     *
     * @param maxRecent 未置顶记录的上限，1～30
     * @param filter    名称或路径的过滤文字，空串表示不过滤
     */
    public RecentRepos.Listing recentRepositories(int maxRecent, String filter) {
        return RecentRepos.visible(store.records(), maxRecent, filter);
    }

    /**
     * 两个路径是否指向同一个仓库（§3.4.3）。
     *
     * <p>只比较内存中的字符串键，不访问磁盘，可以在 JavaFX 应用线程上调用。两个参数都应当是
     * 打开 / 检查流程解析过的真实路径（会话根目录、最近记录里的路径），此时链接与大小写写法已经一致；
     * 需要当场解析真实路径的场合请改用 {@link #findKnownRecord}（后台线程）。
     */
    public boolean isSameRepository(Path first, Path second) {
        return RepositoryStore.memoryKey(first).equals(RepositoryStore.memoryKey(second));
    }

    /**
     * 按路径查找记录，只查内存索引，可以在 JavaFX 应用线程上调用。
     *
     * <p>界面层读“这个路径是不是已经在最近列表中”的只读入口。当前界面流程都由后台预查
     * （{@link #findKnownRecord}）先给出结论，因此生产代码里暂时没有调用方，留着给视图直接读
     * 内存结论用；需要解析链接 / 8.3 短名的场合请改用 {@link #findKnownRecord}（后台线程）。
     */
    public Optional<RepositoryRecord> findByPath(Path path) {
        return store.findByPath(path);
    }

    /**
     * 按真实路径查找记录，<b>会访问磁盘，只能在后台线程调用</b>。
     *
     * <p>用于“这个路径是不是某条已知记录”的后台预查：链接写法、8.3 短名、叶目录已被删除的记录都能命中，
     * 结果交给界面线程使用（P9 的“重新定位…”、重新定位前的占用检查），界面线程因此不必再解析路径。
     */
    public Optional<RepositoryRecord> findKnownRecord(Path path) {
        return store.findByPathResolved(path);
    }

    /**
     * 按真实路径重建记录的别名索引，<b>后台线程调用</b>。
     *
     * <p>之后界面线程的 {@link #findByPath} 也能识破“记录里存的是链接 / 8.3 短名”的老数据。
     * 启动与每次重新定位后各跑一次，成本是每条记录一次 {@code toRealPath()}。
     */
    public void refreshRealPathIndex() {
        store.refreshRealKeyIndex();
    }

    /**
     * 检查每条记录的路径是否还存在（§2.2.1 ③ 的“启动时检查”）。
     *
     * <p>失效记录往往指向断开的网络盘或已卸载的卷，{@code Files.isDirectory} 可能阻塞到 SMB 超时，
     * 所以<b>只能在后台线程调用</b>。界面拿到结果后只读这个集合，绝不在渲染单元格时碰文件系统
     * （AGENTS.md：文件读写不放在 JavaFX 应用线程）。
     *
     * @return 路径已不存在、无法解析或没有权限访问的 repoId；归档的记录不显示，不参与检查
     */
    public Set<String> findMissingRepoIds() {
        Set<String> missing = new HashSet<>();
        for (RepositoryRecord record : store.records()) {
            if (record.archived()) {
                continue;
            }
            try {
                if (!Files.isDirectory(record.repoPath())) {
                    missing.add(record.repoId());
                }
            } catch (InvalidPathException | SecurityException e) {
                // 纯防御（构造器已拒绝不可解析的路径）：万一有坏记录，按失效显示，而不是让列表崩掉
                missing.add(record.repoId());
            }
        }
        return Set.copyOf(missing);
    }

    /** 按 repoId 查找当前记录：菜单操作可能排在一次耗时读取之后，执行前用它重新取最新状态。 */
    public Optional<RepositoryRecord> findById(String repoId) {
        return store.findById(repoId);
    }

    /**
     * 置顶 / 取消置顶并立即写盘（§3.6 ⑥）。置顶的记录排在列表最前，且不计入最近仓库数上限。
     */
    public RepositoryRecord setPinned(RepositoryRecord record, boolean pinned) {
        return save(latest(record).withPinned(pinned));
    }

    /**
     * 重命名（只改显示名称）并立即写盘；磁盘上的文件夹不受影响（§2.2.1 ④）。
     *
     * @throws IllegalArgumentException 去掉首尾空格后不是 1～50 字
     */
    public RepositoryRecord rename(RepositoryRecord record, String displayName) {
        return save(latest(record).withDisplayName(displayName));
    }

    /**
     * 重新定位到新位置并立即写盘。repoId 不变，书签、方案与缓存随之保留（§2.2.1 ④）。
     *
     * @param newRoot           新的仓库根目录（已规范化）
     * @param newRootCommitHash 新位置的根提交哈希；空仓库为 null
     * @param commitCount       新位置的提交数；与根提交一起换，避免两者矛盾
     */
    public RepositoryRecord relocate(RepositoryRecord record, Path newRoot, String newRootCommitHash,
                                      int commitCount) {
        return save(latest(record).relocatedTo(newRoot, newRootCommitHash, commitCount));
    }

    /**
     * 归档一条记录并立即写盘（§2.2.6(c)"保留书签与方案"、§3.7）。
     *
     * <p>记录本身不删，只置 {@code archived}：书签与筛选方案原样保留，下次打开同一路径时
     * {@code prepareOpen} 会把它改回未归档，用户数据随之恢复。缓存由调用方一起删掉（可重建）。
     */
    public RepositoryRecord archive(RepositoryRecord record) {
        return save(latest(record).withArchived(true));
    }

    /**
     * 真正删掉一条仓库记录并立即写盘（§3.7"一并删除仓库"的第三步）。
     *
     * <p>调用方必须先把它的书签和筛选方案删掉，否则会留下指向不存在仓库的孤儿数据。
     *
     * @return 是否找到并删除了这条记录
     */
    public boolean deleteRecord(RepositoryRecord record) {
        Objects.requireNonNull(record, "record");
        return store.remove(record.repoId());
    }

    /**
     * 删除一个仓库的缓存目录（§3.6⑥）。与写缓存排在同一条写线程队列上，
     * 不会与正在进行的写入互相踩到半个目录，<b>可以在后台线程调用</b>。
     *
     * @return 目录存在且已删除时为 true
     */
    public boolean deleteCache(String repoId) {
        return cache.delete(Objects.requireNonNull(repoId, "repoId"));
    }

    /**
     * 单个仓库的缓存占用字节数（#20 P9 确认框里的"将删除的缓存大小"）。
     * 要遍历目录，<b>只能在后台线程调用</b>。
     */
    public long cacheSize(String repoId) {
        return cache.size(Objects.requireNonNull(repoId, "repoId"));
    }

    /**
     * 未置顶的记录超过上限时，把最久未打开的按"保留书签与方案"的方式归档，并删掉它们的缓存
     * （§3.4.3 末段、§3.6⑤）。只归档、不删用户数据，重复调用是安全的。
     *
     * <p>会删目录，<b>只能在后台线程调用</b>。
     *
     * @param maxRecent 未置顶记录的上限，1～30
     * @return 归档的条数
     */
    public int archiveExcess(int maxRecent) {
        List<RepositoryRecord> excess = RecentRepos.excess(store.records(), maxRecent);
        for (RepositoryRecord record : excess) {
            save(record.withArchived(true));
            cache.delete(record.repoId());
        }
        return excess.size();
    }

    /**
     * 更新仓库上次停留的子页并排队写盘（§3.6 ⑦⑧、T20/T21/T25、#12）。
     *
     * <p>只在记录存在且 {@code lastActiveTab} 真正变化时写盘，避免未切换子页时无意义重写与备份轮换；
     * 只读模式与高版本文件由持久化层保护，绝不写盘。
     */
    public Optional<RepositoryRecord> updateLastActiveTab(String repoId, ActiveTab tab) {
        Objects.requireNonNull(repoId, "repoId");
        Objects.requireNonNull(tab, "tab");
        Optional<RepositoryRecord> existing = store.findById(repoId);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        RepositoryRecord current = existing.get();
        if (current.lastActiveTab() == tab) {
            return existing;
        }
        return Optional.of(save(current.withLastActiveTab(tab)));
    }

    /**
     * 设置或清除仓库的默认筛选方案并立即写盘（§3.6 ④、§3.7）。
     * 只有 {@code defaultPresetId} 真正变化时才写盘。
     */
    public Optional<RepositoryRecord> setDefaultPreset(String repoId, String presetId) {
        Objects.requireNonNull(repoId, "repoId");
        Optional<RepositoryRecord> existing = store.findById(repoId);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        RepositoryRecord current = existing.get();
        if (Objects.equals(current.defaultPresetId(), presetId)) {
            return existing;
        }
        return Optional.of(save(current.withDefaultPresetId(presetId)));
    }

    /**
     * 启动校验发现 {@code defaultPresetId} 找不到或属于其他仓库时，仅在内存中修复为 null，
     * 等下次保存 repositories.json 时一并写回（§3.3.3 第 3 步）。
     */
    void repairDefaultPresetInMemory(String repoId) {
        Objects.requireNonNull(repoId, "repoId");
        store.findById(repoId).ifPresent(record -> {
            if (record.defaultPresetId() != null) {
                store.replaceInMemory(record.withDefaultPresetId(null));
            }
        });
    }

    /** 当前运行是否允许把 repositories.json 写回磁盘。 */
    public boolean canPersist() {
        return store.canPersist();
    }

    /**
     * 以存储中的最新状态为基准：菜单操作可能携带一次耗时读取之前的快照，
     * 直接写回会把期间完成的置顶或重命名覆盖掉。
     */
    private RepositoryRecord latest(RepositoryRecord record) {
        return store.findById(record.repoId()).orElse(record);
    }

    private RepositoryRecord save(RepositoryRecord record) {
        store.update(Objects.requireNonNull(record, "record"));
        return record;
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
