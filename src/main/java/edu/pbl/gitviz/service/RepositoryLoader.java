package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.AuthorTime;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.HeadInfo;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.persistence.AnalysisCache;
import edu.pbl.gitviz.persistence.CacheCorruptedException;
import edu.pbl.gitviz.persistence.CacheMeta;
import edu.pbl.gitviz.persistence.RepositoryStore;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitEnvironment;
import edu.pbl.gitviz.service.git.GitException;
import edu.pbl.gitviz.service.git.GitService;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * "打开仓库"流程（§2.3.2）：校验路径 → 校验 Git 环境 → 定位并规范化根目录 → 判断有没有提交 →
 * 检查缓存 → 读取提交（命中时读缓存，否则读 git log）→ 写缓存 → 准备仓库记录与会话。
 *
 * <p>每一步的开始和每条提交的读取都通过 {@link LoadListener} 报给界面（P2 的步骤清单，§2.2.6(a)）；
 * 取消通过 {@link CancellationToken} 传给每一条 git 命令与缓存写入，正在运行的子进程会被终止，
 * 写了一半的缓存文件会被删除。
 *
 * <p>直接依赖持久化层的 {@link RepositoryStore} 与 {@link AnalysisCache}（同属下层，符合 §1.3 单向依赖），
 * 由 {@link RepositoryRegistry#newLoader} 组装；记录只由界面层在校验成功后提交
 * （{@link RepositoryRegistry#recordOpened}），所以失败或取消不会留下任何记录。本类在后台线程调用，不接触任何界面对象。
 */
public final class RepositoryLoader {

    /**
     * 作者时间倒序。时间未知的提交排在最后。时间相同（或都未知）时返回 0，由 {@link List#sort} 的稳定排序
     * 保持 git log 的原有顺序。缓存路径与 git log 路径都用它，两条路径的结果因此完全一致。
     */
    public static final Comparator<CommitRecord> NEWEST_FIRST = (a, b) -> {
        Optional<AuthorTime> ta = a.authorTime();
        Optional<AuthorTime> tb = b.authorTime();
        if (ta.isPresent() && tb.isPresent()) {
            return Long.compare(tb.get().epochSecond(), ta.get().epochSecond());
        }
        if (ta.isPresent()) {
            return -1;
        }
        if (tb.isPresent()) {
            return 1;
        }
        return 0;
    };

    private final GitService git;
    private final RepositoryStore store;
    private final AnalysisCache cache;

    RepositoryLoader(GitService git, RepositoryStore store, AnalysisCache cache) {
        this.git = Objects.requireNonNull(git, "git");
        this.store = Objects.requireNonNull(store, "store");
        this.cache = cache;
    }

    /** {@link #load(Path, CancellationToken)} 的不可取消版本。 */
    public RepositorySession load(Path repoPath) throws OpenFailure {
        return load(repoPath, new CancellationToken());
    }

    /** 不显示进度（内部调用、单元测试）。 */
    public RepositorySession load(Path repoPath, CancellationToken token) throws OpenFailure {
        return load(repoPath, token, LoadListener.NONE);
    }

    /** 刷新（F5、T22）：与 {@link #load} 相同，但不会增加仓库记录的打开次数。 */
    public RepositorySession loadForRefresh(Path repoPath, CancellationToken token) throws OpenFailure {
        return loadForRefresh(repoPath, token, LoadListener.NONE);
    }

    /**
     * 打开仓库。用户给的是仓库根目录或其中任意子目录都可以。
     *
     * <p>校验顺序由“代价从低到高、原因从简单到复杂”决定（§2.3.2①）：先做不需要启动子进程的文件系统检查，
     * 再启动 Git；先排除环境问题，再判断目录本身。任何一步失败立即停止，只报告最根本的原因——例如没装 Git 时
     * 不会误报成"不是 Git 仓库"。
     *
     * <p>步骤与 P2 的步骤清单一一对应（{@link LoadStep}）：每一步开始时报告一次，读取提交时每读出一条报告一次，
     * 这样界面能显示"读取提交 1200 / 5800"。
     *
     * @param listener 进度回调，在调用线程上执行；不关心进度时传 {@link LoadListener#NONE}
     * @throws OpenFailure 任一校验步骤失败，或 git 命令失败。异常里带着 P9 要显示的 {@link ErrorInfo}；
     *                     用户取消时也可以用 {@link OpenFailure#isCancellation()} 判断，此时不应弹出 P9
     */
    private enum LoadMode {
        FULL, STAGE1
    }

    public RepositorySession load(Path repoPath, CancellationToken token, LoadListener listener)
            throws OpenFailure {
        return read(repoPath, token, true, LoadMode.FULL, listener);
    }

    /** 同 {@link #load(Path, CancellationToken, LoadListener)}，但用于刷新（F5、T22）：不算一次打开。 */
    public RepositorySession loadForRefresh(Path repoPath, CancellationToken token, LoadListener listener)
            throws OpenFailure {
        return read(repoPath, token, false, LoadMode.FULL, listener);
    }

    /**
     * 两阶段加载的阶段一：未命中缓存时仅读取提交元数据并立即返回，供界面快速首屏渲染。
     */
    public RepositorySession loadStage1(Path repoPath, CancellationToken token, boolean countsAsOpen,
                                        LoadListener listener) throws OpenFailure {
        return read(repoPath, token, countsAsOpen, LoadMode.STAGE1, listener);
    }

    /**
     * 只检查位置，不创建记录、不改变打开次数：用于重新定位时判断新位置是不是同一个仓库（§2.2.1 ④）。
     *
     * <p>校验链与打开仓库完全相同（路径、Git 环境、仓库根目录），失败时抛出的 {@link OpenFailure}
     * 可以直接交给 P9 显示；成功时返回根目录、根提交哈希与提交数。
     *
     * @param repoPath 用户选择的新位置，可以是仓库根目录或其中任意子目录
     */
    public RepositoryLocation inspect(Path repoPath, CancellationToken token) throws OpenFailure {
        Objects.requireNonNull(token, "token");
        Path path = repoPath.toAbsolutePath().normalize();
        validatePathAndGit(path, token);
        Path root = locateRoot(path, token);
        Snapshot snapshot = readSnapshot(root, token, LoadListener.NONE);
        return new RepositoryLocation(root, rootCommitHash(snapshot.commits()), snapshot.commits().size());
    }

    private RepositorySession read(Path repoPath, CancellationToken token, boolean countsAsOpen,
                                   LoadMode mode, LoadListener listener) throws OpenFailure {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(listener, "listener");
        Path path = repoPath.toAbsolutePath().normalize();

        listener.onProgress(LoadProgress.starting(LoadStep.VALIDATE));
        GitEnvironment environment = validatePathAndGit(path, token);

        listener.onProgress(LoadProgress.starting(LoadStep.LOCATE_ROOT));
        Path root = locateRoot(path, token);

        try {
            if (!git.hasCommits(root, token)) {
                // 新建的空仓库不是错误：进入 P3 并显示空状态（§2.2.2 空状态、§2.3.2①）。
                // 空仓库没有 HEAD，也就没有缓存目录（§3.4.6：commitCount ≥ 1）
                listener.onProgress(LoadProgress.conclusion(LoadStep.CACHE_CHECK, "空仓库不建缓存"));
                listener.onProgress(LoadProgress.conclusion(LoadStep.READ_COMMITS, "还没有任何提交"));
                RepositoryRecord record = prepareRecord(root, null, 0, countsAsOpen);
                return RepositorySession.empty(root, record);
            }
            // 读取 HEAD，再按 HEAD 的哈希读取提交。两次读取锁定在同一个提交上：读取期间即使有人提交或切换分支，
            // 会话里的 HEAD 与提交列表也一致。
            HeadInfo head = git.readHead(root, token);

            listener.onProgress(LoadProgress.starting(LoadStep.CACHE_CHECK));
            AnalysisCache.Lookup lookup = inspectCache(root, head);

            List<CommitRecord> commits = null;
            List<String> warnings = List.of();
            CachePlan plan = CachePlan.fullBuild(false);
            if (lookup.isHit()) {
                listener.onProgress(LoadProgress.conclusion(LoadStep.CACHE_CHECK,
                        CacheStatus.conclusionOf(lookup.kind())));
                try {
                    commits = cache.read(lookup.meta().repoId());
                    listener.onProgress(new LoadProgress(LoadStep.READ_COMMITS, commits.size(), commits.size(),
                            "来自缓存"));
                    plan = new CachePlan.Hit(lookup.meta().builtAt());
                } catch (CacheCorruptedException e) {
                    // 行数不符、孤儿行、内容被改坏：缓存可以从 Git 重建，直接丢弃（§3.7 表 18）
                    plan = CachePlan.fullBuild(true);
                    listener.onProgress(LoadProgress.conclusion(LoadStep.CACHE_CHECK, "缓存损坏，重新读取"));
                }
            } else if (lookup.kind() == AnalysisCache.Lookup.Kind.HEAD_CHANGED) {
                boolean ancestor = git.isAncestor(root, lookup.meta().headHash(), head.hash(), token);
                listener.onProgress(LoadProgress.conclusion(LoadStep.CACHE_CHECK,
                        CacheStatus.conclusionForHeadChanged(ancestor)));
                if (ancestor) {
                    try {
                        List<CommitRecord> oldCommits = cache.read(lookup.meta().repoId());
                        listener.onProgress(LoadProgress.startingIncremental());
                        String range = lookup.meta().headHash() + ".." + head.hash();
                        GitService.LogResult log = readCommitsFromGit(root, range, true, token, listener);
                        if (!log.commits().isEmpty()) {
                            List<CommitRecord> newCommits = sortedByAuthorTime(log.commits());
                            warnings = log.warnings();
                            List<CommitRecord> merged = new ArrayList<>(newCommits.size() + oldCommits.size());
                            merged.addAll(newCommits);
                            merged.addAll(oldCommits);
                            commits = merged;
                            plan = new CachePlan.Incremental(newCommits, lookup.meta());
                        }
                    } catch (CacheCorruptedException e) {
                        // 旧缓存已损坏：无法在此基础上追加，改为全量读取并重写（§3.7 表 18）
                        plan = CachePlan.fullBuild(true);
                        listener.onProgress(LoadProgress.conclusion(LoadStep.CACHE_CHECK, "缓存损坏，重新读取"));
                    }
                }
            } else {
                // 结论即时写进 P2 的步骤行：用户要知道这次为什么快或慢（§2.2.6(a)）
                listener.onProgress(LoadProgress.conclusion(LoadStep.CACHE_CHECK,
                        CacheStatus.conclusionOf(lookup.kind())));
            }
            boolean statsReady = true;
            if (commits == null) {
                listener.onProgress(LoadProgress.starting(LoadStep.READ_COMMITS));
                GitService.LogResult log;
                if (mode == LoadMode.STAGE1) {
                    log = readCommitsWithProgress(root, head.hash(), false, false, token, listener);
                    statsReady = false;
                } else {
                    log = readCommitsWithProgress(root, head.hash(), false, true, token, listener);
                }
                commits = log.commits();
                warnings = log.warnings();
            }
            // 缓存读出来的行按文件顺序（新到旧）排列，git log 也是；统一排一次，两条路径的结果才严格一致
            commits = sortedByAuthorTime(commits);

            String rootHash = rootCommitHash(commits);
            RepositoryRecord record = prepareRecord(root, rootHash, commits.size(), countsAsOpen);

            if (!statsReady) {
                CacheStatus stage1Status = (cache == null || !cache.isEnabled())
                        ? CacheStatus.disabled()
                        : CacheStatus.none();
                boolean corruptRebuild = plan instanceof CachePlan.FullBuild full && full.corrupt();
                return new RepositorySession(root, head, commits, warnings, record, stage1Status,
                        false, corruptRebuild);
            }

            listener.onProgress(LoadProgress.starting(LoadStep.WRITE_CACHE));
            CacheStatus status = updateCache(record, head, environment, commits, plan, token);
            return new RepositorySession(root, head, commits, warnings, record, status, true, false);
        } catch (GitException e) {
            throw OpenFailure.from(e, root);
        }
    }

    /**
     * 读一次提交快照，专供 {@link #inspect} 重新定位时比对根提交与提交数（不读写分析缓存）。
     */
    private Snapshot readSnapshot(Path root, CancellationToken token, LoadListener listener) throws OpenFailure {
        try {
            if (!git.hasCommits(root, token)) {
                // 新建的空仓库不是错误：进入 P3 并显示空状态（§2.2.2 空状态、§2.3.2①）
                return new Snapshot(Optional.empty(), List.of(), List.of());
            }
            HeadInfo head = git.readHead(root, token);
            GitService.LogResult log = readCommitsFromGit(root, head.hash(), false, token, listener);
            return new Snapshot(Optional.of(head), List.copyOf(sortedByAuthorTime(log.commits())), log.warnings());
        } catch (GitException e) {
            throw OpenFailure.from(e, root);
        }
    }

    /**
     * 阶段二：在后台为阶段一返回的会话补齐全量文件变更统计。
     */
    public RepositorySession completeFullStats(RepositorySession stage1Session, CancellationToken token)
            throws OpenFailure {
        Objects.requireNonNull(stage1Session, "stage1Session");
        Objects.requireNonNull(token, "token");
        if (stage1Session.statsReady() || stage1Session.head().isEmpty()) {
            return stage1Session;
        }
        Path root = stage1Session.repoRoot();
        HeadInfo head = stage1Session.head().get();
        try {
            GitService.LogResult log = git.readStage2LogWithWarnings(root, head.hash(), token);
            List<CommitRecord> fullCommits = sortedByAuthorTime(log.commits());
            return stage1Session.withStatsReady(fullCommits, log.warnings(), stage1Session.cacheStatus());
        } catch (GitException e) {
            throw OpenFailure.from(e, root);
        }
    }

    /**
     * 阶段二完成后在后台写入 AnalysisCache（经 PersistenceExecutor 排队原子写入，meta.json 最后落盘）。
     */
    public CacheStatus writeCacheForSession(RepositorySession fullSession, CancellationToken token)
            throws OpenFailure {
        Objects.requireNonNull(fullSession, "fullSession");
        Objects.requireNonNull(token, "token");
        if (cache == null || !cache.isEnabled() || fullSession.head().isEmpty()) {
            return CacheStatus.disabled();
        }
        HeadInfo head = fullSession.head().get();
        try {
            GitEnvironment environment = git.environment(token);
            return updateCache(fullSession.record(), head, environment, fullSession.commits(),
                    CachePlan.fullBuild(fullSession.cacheCorruptRebuild()), token);
        } catch (GitException e) {
            throw OpenFailure.from(e, fullSession.repoRoot());
        }
    }

    /** 按指定版本范围读取提交：先数总数再流式读 log，保证进度分母与读取结果锁定在同一个范围上。 */
    private GitService.LogResult readCommitsFromGit(Path root, String revisions, boolean incremental,
                                                    CancellationToken token, LoadListener listener)
            throws GitException {
        return readCommitsWithProgress(root, revisions, incremental, true, token, listener);
    }

    private GitService.LogResult readCommitsWithProgress(Path root, String revisions, boolean incremental,
                                                         boolean withStats, CancellationToken token,
                                                         LoadListener listener) throws GitException {
        long total = git.countCommits(root, revisions, token);
        listener.onProgress(incremental
                ? LoadProgress.countingIncremental(total)
                : LoadProgress.counting(LoadStep.READ_COMMITS, total));

        AtomicLong read = new AtomicLong();
        java.util.function.Consumer<CommitRecord> onCommit = commit -> listener.onProgress(incremental
                ? LoadProgress.readingIncremental(read.incrementAndGet(), total)
                : new LoadProgress(LoadStep.READ_COMMITS, read.incrementAndGet(), total));
        return withStats
                ? git.readLogWithWarnings(root, revisions, onCommit, token)
                : git.readMetadataLogWithWarnings(root, revisions, onCommit, token);
    }

    /** 一次读取的结果；空仓库的 head 为空。 */
    private record Snapshot(Optional<HeadInfo> head, List<CommitRecord> commits, List<String> warnings) {
    }

    /**
     * 缓存判定（§2.3.2②）。缓存目录以 repoId 命名，而记录要等读完提交（提交数是记录的一部分）才算得出来；
     * 不过两者反过来是确定的：第一次打开时还没有记录，也就不可能有缓存目录，所以先按路径查记录，
     * 查不到就直接全量构建。
     *
     * <p>"未启用缓存"必须先判：关掉缓存后，一个从没打开过的仓库也应该得到"未启用缓存"的结论，
     * 而不是"还没有缓存"——两者对用户的含义完全不同（一个让他去设置里看看，一个告诉他要等）。
     */
    private AnalysisCache.Lookup inspectCache(Path root, HeadInfo head) {
        if (cache == null) {
            return AnalysisCache.Lookup.notAvailable();
        }
        if (!cache.isEnabled()) {
            return AnalysisCache.Lookup.disabled();
        }
        // 本方法在后台线程：用能当场解析真实路径的那一版，老记录存的是链接写法也能命中缓存
        return store.findByPathResolved(root)
                .map(record -> cache.inspect(record.repoId(), head.hash()))
                .orElseGet(AnalysisCache.Lookup::notAvailable);
    }

    /**
     * 写缓存（§2.3.2②）。命中时不重写；增量更新时只把新增行追加到旧 CSV 前面；读取失败重建后全量写入；
     * 写失败不影响本次打开，只在状态栏提示（§3.7 表 18）。写缓存期间取消同样不是错误：删掉 {@code .tmp}、
     * 不写 {@code meta.json}，也不写 repositories.json。
     */
    private CacheStatus updateCache(RepositoryRecord record, HeadInfo head, GitEnvironment environment,
                                    List<CommitRecord> commits, CachePlan plan,
                                    CancellationToken token) throws OpenFailure {
        if (cache == null || !cache.isEnabled()) {
            return CacheStatus.disabled();
        }
        if (plan instanceof CachePlan.Hit hit) {
            return CacheStatus.hit(hit.builtAt());
        }
        AnalysisCache.WriteOutcome outcome;
        CacheStatus writtenStatus;
        if (plan instanceof CachePlan.Incremental inc) {
            outcome = cache.writeIncremental(
                    new AnalysisCache.IncrementalRequest(record.repoId(), head.ref(), head.hash(),
                            environment.version().toString(), inc.newCommits(), inc.previousMeta()),
                    token::isCancelled);
            writtenStatus = CacheStatus.incremental(inc.newCommits().size());
        } else {
            CachePlan.FullBuild full = (CachePlan.FullBuild) plan;
            outcome = cache.write(
                    new AnalysisCache.BuildRequest(record.repoId(), head.ref(), head.hash(),
                            environment.version().toString(), commits),
                    token::isCancelled);
            writtenStatus = full.corrupt() ? CacheStatus.rebuilt() : CacheStatus.built();
        }
        return switch (outcome) {
            case WRITTEN -> writtenStatus;
            case CANCELLED -> throw cancelled(record.repoPath());
            case FAILED -> CacheStatus.writeFailed();
            case SKIPPED -> CacheStatus.skipped();
        };
    }

    /** 缓存判定与读取阶段得出的后续写盘方案，避免用多个布尔与可空参数隐式传递状态。 */
    private sealed interface CachePlan {
        static CachePlan fullBuild(boolean corrupt) {
            return new FullBuild(corrupt);
        }

        record Hit(OffsetDateTime builtAt) implements CachePlan {
        }

        record Incremental(List<CommitRecord> newCommits, CacheMeta previousMeta) implements CachePlan {
        }

        record FullBuild(boolean corrupt) implements CachePlan {
        }
    }

    /** 写缓存期间被取消：不是错误，界面据此回到发起页面、不弹 P9（§2.3.2"取消"）。 */
    private static OpenFailure cancelled(Path root) {
        LoadCancelled cause = new LoadCancelled();
        return OpenFailure.of(ErrorInfo.from(cause, root), cause);
    }

    /** 统一排序。缓存读出的列表不可变，先复制一份再排。 */
    private static List<CommitRecord> sortedByAuthorTime(List<CommitRecord> commits) {
        List<CommitRecord> sorted = new ArrayList<>(commits);
        sorted.sort(NEWEST_FIRST);
        return sorted;
    }

    private RepositoryRecord prepareRecord(Path root, String rootCommitHash, int commitCount, boolean countsAsOpen) {
        return countsAsOpen
                ? store.prepareOpen(root, rootCommitHash, commitCount)
                : store.prepareRefresh(root, rootCommitHash, commitCount);
    }

    /** 校验链的前两步：路径存在且是文件夹；Git 可执行且版本 ≥ 2.31。返回的环境写入缓存 meta.json。 */
    private GitEnvironment validatePathAndGit(Path path, CancellationToken token) throws OpenFailure {
        requireDirectory(path);
        // 版本检测不需要仓库路径，但照样要能取消：PATH 上是网络盘或包装脚本时，--version 也可能卡住
        return requireSupportedGit(path, token);
    }

    /** 校验链的第三步：定位并规范化仓库根目录（T02 允许用户选仓库中的任意子目录）。 */
    private Path locateRoot(Path path, CancellationToken token) throws OpenFailure {
        try {
            // 用 toRealPath 消掉符号链接与大小写差异，同一个仓库才能稳定地命中同一条记录（§3.4.3）
            return git.findRepositoryRoot(path, token).toRealPath();
        } catch (GitException e) {
            throw OpenFailure.from(e, path);
        } catch (IOException e) {
            throw OpenFailure.of(ErrorInfo.missingPath(path, e), e);
        }
    }

    private static void requireDirectory(Path path) throws OpenFailure {
        BasicFileAttributes attributes;
        try {
            // 用 readAttributes 而不是 exists()：没有权限时 exists() 会安静地返回 false，
            // 会把"没有权限"误报成"路径不存在"
            attributes = Files.readAttributes(path, BasicFileAttributes.class);
        } catch (AccessDeniedException e) {
            throw OpenFailure.of(ErrorInfo.accessDenied(path, e), e);
        } catch (IOException e) {
            // 其余情况（路径不存在、把文件当成目录的 readme.txt/sub 等）都不是权限问题：
            // 报"没有权限"会把用户引向权限设置，而他真正该做的是重新选一个路径
            throw OpenFailure.of(ErrorInfo.missingPath(path, e), e);
        }
        if (!attributes.isDirectory()) {
            throw OpenFailure.of(ErrorInfo.notDirectory(path));
        }
    }

    private GitEnvironment requireSupportedGit(Path path, CancellationToken token) throws OpenFailure {
        GitEnvironment environment;
        try {
            environment = git.environment(token);
        } catch (GitException e) {
            if (e.kind() == GitException.Kind.TIMED_OUT || e.kind() == GitException.Kind.CANCELLED) {
                // 超时或取消不是"没装 Git"，交给通用分支说明真实原因
                throw OpenFailure.from(e, path);
            }
            // 表 3 把"git --version 无法执行"整体归为"未找到 Git"。这里必须与 P1 胶囊的判定一致：
            // 胶囊对所有异常都显示"未检测到 Git"，不能同一个原因在对话框里说成"读取提交历史失败"
            throw OpenFailure.of(ErrorInfo.gitMissing(path, e), e);
        }
        if (!environment.isSupported()) {
            throw OpenFailure.of(ErrorInfo.gitTooOld(environment.version(), path));
        }
        return environment;
    }

    /**
     * 根提交：没有父提交的提交。有多个根提交时取最早的一条（按作者时间，时间未知的排在最后），
     * 用于重新定位时判断是否为同一仓库（§3.4.3）。空仓库返回 null。
     *
     * <p>日志里一条无父提交都没有时（浅克隆、replace/graft 改写了历史）退回最早的一条提交：
     * 记录里"有提交但没有根提交"是加载端直接拒绝的组合，宁可拿一个还存在的提交当锚点，
     * 也不能写出下次启动会被整条跳过的记录（#31）。
     */
    static String rootCommitHash(List<CommitRecord> commits) {
        if (commits.isEmpty()) {
            return null;
        }
        // 自己先排一遍：earliest 依赖“靠后即更早”，把它留给调用方就太容易踩空——本方法唯一
        // 的调用方传的确实是新到旧，但单测与以后的复用者不保证。排序成本是一次 N log N，可忽略。
        List<CommitRecord> ordered = sortedByAuthorTime(commits);
        List<CommitRecord> roots = ordered.stream().filter(CommitRecord::isRoot).toList();
        // 日志里一条无父提交都没有（浅克隆、replace/graft）时，退回整份日志里最早的一条
        return earliest(roots.isEmpty() ? ordered : roots)
                .map(CommitRecord::hash)
                .orElse(null);
    }

    /**
     * 最早的一条提交。{@code commits} 按"新到旧"排好（{@link #NEWEST_FIRST} 的稳定排序），所以
     * "列表靠后"就是"更早"。{@link #rootCommitHash} 在调用前自己排一遍，不依赖外部顺序。
     *
     * <p>作者时间能分出先后的部分与入参顺序无关；同秒或都未知时"靠后即更早"是唯一的判据，
     * 那正是 git log 的新到旧顺序——这种情形下调用方必须按日志顺序传入，无法从别处补出来。
     *
     * <p>不能直接用 {@code max(NEWEST_FIRST)}：那个比较器把作者时间未知的提交排在最后，
     * 于是 {@code max} 会挑出最新的一条（含时间未知的 HEAD），而不是最早的一条；
     * 同秒提交互相比较返回 0，{@code Stream.max} 又保留靠前的（较新的）那条。
     * 这里按三条规则显式取最早：有时间优先于没时间；都有时间取较早；同时间或都没时间取靠后的。
     */
    private static Optional<CommitRecord> earliest(List<CommitRecord> commits) {
        CommitRecord best = null;
        for (CommitRecord candidate : commits) {
            if (best == null) {
                best = candidate;
                continue;
            }
            Optional<AuthorTime> bestTime = best.authorTime();
            Optional<AuthorTime> candidateTime = candidate.authorTime();
            if (candidateTime.isPresent() && bestTime.isPresent()) {
                if (candidateTime.get().epochSecond() <= bestTime.get().epochSecond()) {
                    best = candidate;
                }
            } else if (candidateTime.isPresent() || bestTime.isEmpty()) {
                // 候选有时间（best 没有）→ 换；两边都没时间 → 靠后的更早
                best = candidate;
            }
        }
        return Optional.ofNullable(best);
    }
}
