package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.ActiveTab;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.HeadInfo;
import edu.pbl.gitviz.model.RepositoryRecord;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 一个已打开仓库的会话（§2.3.3）：每打开一次仓库创建一个，所有子页共享同一份数据。
 *
 * <p>不可变：在后台线程构建完成后交给 JavaFX 应用线程使用，不需要同步。提交列表、哈希索引与
 * 作者汇总都在 P2 的后台任务里一次算完（§3.3.3 第 8 步），界面只读取，不再各自重算。
 * 后续 ticket 会在这里加入书签、筛选方案和缓存状态。
 */
public final class RepositorySession {

    private final Path repoRoot;
    /** 空仓库没有 HEAD，此时为 null；对外用 {@link #head()} 返回 Optional。 */
    private final HeadInfo head;
    private final List<CommitRecord> commits;
    private final Map<String, CommitRecord> commitsByHash;
    private final List<Authors.Summary> authors;
    private final List<String> warnings;
    private final RepositoryRecord record;
    private final CacheStatus cacheStatus;
    private final boolean statsReady;
    private final boolean cacheCorruptRebuild;

    /**
     * @param commits     已按显示顺序（作者时间倒序）排好的提交
     * @param warnings    读取过程中 git 给出的提示，面向用户（例如重命名检测被跳过）
     * @param record      这次打开对应的仓库记录（打开次数已经递增，但尚未写入 repositories.json）
     * @param cacheStatus 数据是从缓存读的还是重新读取的，以及缓存写入是否成功（§2.2.2⑦）
     */
    public RepositorySession(Path repoRoot, HeadInfo head, List<CommitRecord> commits, List<String> warnings,
                             RepositoryRecord record, CacheStatus cacheStatus) {
        this(repoRoot, Optional.of(Objects.requireNonNull(head, "head")), commits, warnings, record, cacheStatus,
                true, false);
    }

    public RepositorySession(Path repoRoot, HeadInfo head, List<CommitRecord> commits, List<String> warnings,
                             RepositoryRecord record, CacheStatus cacheStatus, boolean statsReady) {
        this(repoRoot, Optional.of(Objects.requireNonNull(head, "head")), commits, warnings, record, cacheStatus,
                statsReady, false);
    }

    public RepositorySession(Path repoRoot, HeadInfo head, List<CommitRecord> commits, List<String> warnings,
                             RepositoryRecord record, CacheStatus cacheStatus,
                             boolean statsReady, boolean cacheCorruptRebuild) {
        this(repoRoot, Optional.of(Objects.requireNonNull(head, "head")), commits, warnings, record, cacheStatus,
                statsReady, cacheCorruptRebuild);
    }

    private RepositorySession(Path repoRoot, Optional<HeadInfo> head, List<CommitRecord> commits,
                              List<String> warnings, RepositoryRecord record, CacheStatus cacheStatus,
                              boolean statsReady, boolean cacheCorruptRebuild) {
        this.repoRoot = Objects.requireNonNull(repoRoot, "repoRoot");
        this.head = head.orElse(null);
        this.commits = List.copyOf(commits);
        Map<String, CommitRecord> index = new LinkedHashMap<>();
        for (CommitRecord commit : this.commits) {
            index.put(commit.hash(), commit);
        }
        this.commitsByHash = index;
        // 和 commits / warnings 一样做防御性复制：Authors.summarize 返回的是可变列表，
        // 直接交出去的话调用方 clear() 一下就会改掉会话内部状态
        this.authors = List.copyOf(Authors.summarize(this.commits));
        this.warnings = List.copyOf(warnings);
        this.record = Objects.requireNonNull(record, "record");
        this.cacheStatus = Objects.requireNonNull(cacheStatus, "cacheStatus");
        this.statsReady = statsReady;
        this.cacheCorruptRebuild = cacheCorruptRebuild;
    }

    private RepositorySession(RepositorySession base, RepositoryRecord newRecord) {
        this.repoRoot = base.repoRoot;
        this.head = base.head;
        this.commits = base.commits;
        this.commitsByHash = base.commitsByHash;
        this.authors = base.authors;
        this.warnings = base.warnings;
        this.record = Objects.requireNonNull(newRecord, "newRecord");
        this.cacheStatus = base.cacheStatus;
        this.statsReady = base.statsReady;
        this.cacheCorruptRebuild = base.cacheCorruptRebuild;
    }

    /** 这次打开对应的仓库记录；界面层在校验成功后把它交给 {@link RepositoryRegistry} 写盘。 */
    public RepositoryRecord record() {
        return record;
    }

    /** 保留提交与索引，仅替换记录中的上次停留子页（工作区同仓重载时保持当前子页，#12）。 */
    public RepositorySession withLastActiveTab(ActiveTab tab) {
        return new RepositorySession(this, record.withLastActiveTab(tab));
    }

    /** 阶段二文件变更统计是否已就绪（阶段一纯元数据首屏时为 false）。 */
    public boolean statsReady() {
        return statsReady;
    }

    /** 阶段一是否因旧缓存损坏而触发全量重建（用于阶段二写缓存后报告 REBUILT_CORRUPT）。 */
    public boolean cacheCorruptRebuild() {
        return cacheCorruptRebuild;
    }

    /** 阶段二完成后，用完整文件变更数据构造新的不可变会话。 */
    public RepositorySession withStatsReady(List<CommitRecord> fullCommits, List<String> newWarnings,
                                            CacheStatus newCacheStatus) {
        return new RepositorySession(repoRoot, Optional.ofNullable(head), fullCommits, newWarnings,
                record, newCacheStatus, true, cacheCorruptRebuild);
    }

    /** 后台写缓存完成后，构造携带最终缓存状态的不可变会话。 */
    public RepositorySession withCacheStatus(CacheStatus newCacheStatus) {
        return new RepositorySession(repoRoot, Optional.ofNullable(head), commits, warnings,
                record, newCacheStatus, statsReady, cacheCorruptRebuild);
    }

    /**
     * 还没有任何提交的仓库（§2.3.2①）：新建的仓库没有 HEAD，许多 git 命令都会失败，
     * 所以不读取提交，直接构建一个空会话，由 P3 显示空状态。空仓库不建缓存（§3.4.6）。
     */
    public static RepositorySession empty(Path repoRoot, RepositoryRecord record) {
        return new RepositorySession(repoRoot, Optional.empty(), List.of(), List.of(),
                record, CacheStatus.none(), true, false);
    }

    /** 这次打开的数据是从缓存读的还是重新读取的，以及缓存是否写成功（§2.2.2⑦ 状态栏）。 */
    public CacheStatus cacheStatus() {
        return cacheStatus;
    }

    /** 读取过程中的提示，没有时为空列表。 */
    public List<String> warnings() {
        return warnings;
    }

    public Path repoRoot() {
        return repoRoot;
    }

    /** 当前 HEAD；空仓库（还没有任何提交）时为空。 */
    public Optional<HeadInfo> head() {
        return Optional.ofNullable(head);
    }

    /** 仓库是否已经有提交。空仓库也进 P3，但显示空状态。 */
    public boolean hasCommits() {
        return head != null;
    }

    /** 全部提交，作者时间倒序。 */
    public List<CommitRecord> commits() {
        return commits;
    }

    /**
     * 作者汇总（§3.3.3 第 8 步）：按提交数从多到少，显示名取该邮箱最近一次提交的名字。
     * 构建会话时算好，P3 的筛选栏、状态栏与 P4 的统计共用这一份。
     */
    public List<Authors.Summary> authors() {
        return authors;
    }

    public int authorCount() {
        return authors.size();
    }

    public int commitCount() {
        return commits.size();
    }

    public Optional<CommitRecord> findCommit(String hash) {
        return Optional.ofNullable(commitsByHash.get(hash));
    }

    /** 仓库的显示名称，来自仓库记录；窗口标题和下拉框都用它。 */
    public String displayName() {
        return record.displayName();
    }
}
