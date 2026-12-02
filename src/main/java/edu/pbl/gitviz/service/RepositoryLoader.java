package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.AuthorTime;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.HeadInfo;
import edu.pbl.gitviz.model.RepositoryRecord;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * "打开仓库"流程（§2.3.2）：校验路径 → 校验 Git 环境 → 定位并规范化根目录 → 判断有没有提交 →
 * 数出提交总数 → 读全部提交并排序 → 准备仓库记录与会话。缓存由 #13 加入。
 *
 * <p>每一步的开始和每条提交的读取都通过 {@link LoadListener} 报给界面（P2 的步骤清单，§2.2.6(a)）；
 * 取消通过 {@link CancellationToken} 传给每一条 git 命令，正在运行的子进程会被终止。
 *
 * <p>直接依赖持久化层的 {@link RepositoryStore}（同属下层，符合 §1.3 单向依赖），
 * 由 {@link RepositoryRegistry#newLoader} 组装；记录只由界面层在校验成功后提交
 * （{@link RepositoryRegistry#recordOpened}），所以失败或取消不会留下任何记录。本类在后台线程调用，不接触任何界面对象。
 */
public final class RepositoryLoader {

    /**
     * 作者时间倒序。时间未知的提交排在最后。时间相同（或都未知）时返回 0，由 {@link List#sort} 的稳定排序
     * 保持 git log 的原有顺序。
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

    RepositoryLoader(GitService git, RepositoryStore store) {
        this.git = Objects.requireNonNull(git, "git");
        this.store = Objects.requireNonNull(store, "store");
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
    public RepositorySession load(Path repoPath, CancellationToken token, LoadListener listener)
            throws OpenFailure {
        return read(repoPath, token, true, listener);
    }

    /** 同 {@link #load(Path, CancellationToken, LoadListener)}，但用于刷新（F5、T22）：不算一次打开。 */
    public RepositorySession loadForRefresh(Path repoPath, CancellationToken token, LoadListener listener)
            throws OpenFailure {
        return read(repoPath, token, false, listener);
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
                                   LoadListener listener) throws OpenFailure {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(listener, "listener");
        Path path = repoPath.toAbsolutePath().normalize();

        listener.onProgress(LoadProgress.starting(LoadStep.VALIDATE));
        validatePathAndGit(path, token);

        listener.onProgress(LoadProgress.starting(LoadStep.LOCATE_ROOT));
        Path root = locateRoot(path, token);

        listener.onProgress(LoadProgress.starting(LoadStep.READ_COMMITS));
        Snapshot snapshot = readSnapshot(root, token, listener);
        String rootHash = rootCommitHash(snapshot.commits());
        RepositoryRecord record = prepareRecord(root, rootHash, snapshot.commits().size(), countsAsOpen);
        return snapshot.head()
                .map(head -> new RepositorySession(root, head, snapshot.commits(), snapshot.warnings(), record))
                .orElseGet(() -> RepositorySession.empty(root, record));
    }

    /**
     * 读一次提交快照。HEAD 与提交列表锁定在同一个提交上：读取期间即使有人提交或切换分支，
     * 会话里的 HEAD 与提交列表也一致。
     */
    private Snapshot readSnapshot(Path root, CancellationToken token, LoadListener listener) throws OpenFailure {
        try {
            if (!git.hasCommits(root, token)) {
                // 新建的空仓库不是错误：进入 P3 并显示空状态（§2.2.2 空状态、§2.3.2①）
                return new Snapshot(Optional.empty(), List.of(), List.of());
            }
            HeadInfo head = git.readHead(root, token);
            // 总数事先数出来，进度才有分母（§2.2.6(a)）。这里用同一个哈希，保证分母与下面读到的条数一致。
            long total = git.countCommits(root, head.hash(), token);
            listener.onProgress(LoadProgress.counting(LoadStep.READ_COMMITS, total));

            AtomicLong read = new AtomicLong();
            GitService.LogResult log = git.readLogWithWarnings(root, head.hash(),
                    commit -> listener.onProgress(
                            new LoadProgress(LoadStep.READ_COMMITS, read.incrementAndGet(), total)),
                    token);
            List<CommitRecord> commits = new ArrayList<>(log.commits());
            commits.sort(NEWEST_FIRST);
            return new Snapshot(Optional.of(head), List.copyOf(commits), log.warnings());
        } catch (GitException e) {
            throw OpenFailure.from(e, root);
        }
    }

    /** 一次读取的结果；空仓库的 head 为空。 */
    private record Snapshot(Optional<HeadInfo> head, List<CommitRecord> commits, List<String> warnings) {
    }

    private RepositoryRecord prepareRecord(Path root, String rootCommitHash, int commitCount, boolean countsAsOpen) {
        return countsAsOpen
                ? store.prepareOpen(root, rootCommitHash, commitCount)
                : store.prepareRefresh(root, rootCommitHash, commitCount);
    }

    /** 校验链的前两步：路径存在且是文件夹；Git 可执行且版本 ≥ 2.31。 */
    private void validatePathAndGit(Path path, CancellationToken token) throws OpenFailure {
        requireDirectory(path);
        // 版本检测不需要仓库路径，但照样要能取消：PATH 上是网络盘或包装脚本时，--version 也可能卡住
        requireSupportedGit(path, token);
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

    private void requireSupportedGit(Path path, CancellationToken token) throws OpenFailure {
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
        return commits.stream()
                .filter(CommitRecord::isRoot)
                .max(NEWEST_FIRST)
                .or(() -> commits.stream().max(NEWEST_FIRST))
                .map(CommitRecord::hash)
                .orElse(null);
    }
}
