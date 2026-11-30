package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.HeadInfo;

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
 * 后续 ticket 会在这里加入仓库记录、书签、筛选方案和缓存状态。
 */
public final class RepositorySession {

    private final Path repoRoot;
    /** 空仓库没有 HEAD，此时为 null；对外用 {@link #head()} 返回 Optional。 */
    private final HeadInfo head;
    private final List<CommitRecord> commits;
    private final Map<String, CommitRecord> commitsByHash;
    private final List<Authors.Summary> authors;
    private final List<String> warnings;

    /**
     * @param commits 已按显示顺序（作者时间倒序）排好的提交
     */
    public RepositorySession(Path repoRoot, HeadInfo head, List<CommitRecord> commits) {
        this(repoRoot, head, commits, List.of());
    }

    /**
     * @param warnings 读取过程中 git 给出的提示，面向用户（例如重命名检测被跳过）
     */
    public RepositorySession(Path repoRoot, HeadInfo head, List<CommitRecord> commits, List<String> warnings) {
        this(repoRoot, Optional.of(Objects.requireNonNull(head, "head")), commits, warnings);
    }

    private RepositorySession(Path repoRoot, Optional<HeadInfo> head, List<CommitRecord> commits,
                              List<String> warnings) {
        this.repoRoot = Objects.requireNonNull(repoRoot, "repoRoot");
        this.head = head.orElse(null);
        this.commits = List.copyOf(commits);
        Map<String, CommitRecord> index = new LinkedHashMap<>();
        for (CommitRecord commit : this.commits) {
            index.put(commit.hash(), commit);
        }
        this.commitsByHash = index;
        this.authors = Authors.summarize(this.commits);
        this.warnings = List.copyOf(warnings);
    }

    /**
     * 还没有任何提交的仓库（§2.3.2①）：新建的仓库没有 HEAD，许多 git 命令都会失败，
     * 所以不读取提交，直接构建一个空会话，由 P3 显示空状态。
     */
    public static RepositorySession empty(Path repoRoot) {
        return new RepositorySession(repoRoot, Optional.empty(), List.of(), List.of());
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

    /** 仓库文件夹名，用于窗口标题。 */
    public String displayName() {
        Path name = repoRoot.getFileName();
        return name == null ? repoRoot.toString() : name.toString();
    }
}
