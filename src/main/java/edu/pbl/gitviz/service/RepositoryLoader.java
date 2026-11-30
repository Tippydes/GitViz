package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.AuthorTime;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.HeadInfo;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.persistence.RepositoryStore;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitException;
import edu.pbl.gitviz.service.git.GitService;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * "打开仓库"流程（§2.3.2）的最窄实现：定位仓库根目录 → 读 HEAD → 读全部提交 → 排序 → 构建会话。
 *
 * <p>校验链、进度、缓存由 #2、#3、#13 加入；本类只负责把一次成功打开所需的数据准备好，
 * 并算出这次打开应落到哪一条仓库记录。记录只由界面层在校验成功后提交
 * （{@link RepositoryRegistry#recordOpened}），所以失败或取消不会留下任何记录。
 *
 * <p>这里直接依赖持久化层的 {@link RepositoryStore}（同属下层，符合 §1.3 的单向依赖）；
 * 由 {@link RepositoryRegistry#newLoader} 组装，界面层不必知道存储的存在。
 *
 * <p>在后台线程调用；本类不接触任何界面对象。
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

    public RepositorySession load(Path repoPath) throws GitException, IOException {
        return load(repoPath, new CancellationToken());
    }

    /**
     * 读取 HEAD，再按 HEAD 的哈希读取提交。两次读取锁定在同一个提交上：读取期间即使有人提交或切换分支，
     * 会话里的 HEAD 与提交列表也一致。
     *
     * @param repoPath 仓库根目录，也可以是其中任意子目录
     * @throws GitException 不是 Git 仓库、git 执行失败或用户取消
     * @throws IOException  路径无法访问（不存在、没有权限）
     */
    public RepositorySession load(Path repoPath, CancellationToken token) throws GitException, IOException {
        return read(repoPath, token, true);
    }

    /** 刷新（F5、T22）：与 {@link #load} 相同，但不会增加仓库记录的打开次数。 */
    public RepositorySession loadForRefresh(Path repoPath, CancellationToken token) throws GitException, IOException {
        return read(repoPath, token, false);
    }

    private RepositorySession read(Path repoPath, CancellationToken token, boolean countsAsOpen)
            throws GitException, IOException {
        Path requested = repoPath.toAbsolutePath().normalize();
        // 用 toRealPath 消掉符号链接与大小写差异，同一个仓库才能稳定地命中同一条记录（§3.4.3）
        Path root = git.repoRoot(requested, token).toRealPath();
        HeadInfo head = git.readHead(root, token);
        GitService.LogResult log = git.readLogWithWarnings(root, head.hash(), commit -> { }, token);
        List<CommitRecord> commits = new ArrayList<>(log.commits());
        commits.sort(NEWEST_FIRST);
        String rootHash = rootCommitHash(commits);
        RepositoryRecord record = countsAsOpen
                ? store.prepareOpen(root, rootHash, commits.size())
                : store.prepareRefresh(root, rootHash, commits.size());
        return new RepositorySession(root, head, commits, log.warnings(), record);
    }

    /**
     * 根提交：没有父提交的提交。有多个根提交时取最早的一条（按作者时间，时间未知的排在最后），
     * 用于重新定位时判断是否为同一仓库（§3.4.3）。空仓库返回 null。
     */
    static String rootCommitHash(List<CommitRecord> commits) {
        return commits.stream()
                .filter(CommitRecord::isRoot)
                .max(NEWEST_FIRST)
                .map(CommitRecord::hash)
                .orElse(null);
    }
}
