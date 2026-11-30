package edu.pbl.gitviz.service.git;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.HeadInfo;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 读取仓库信息的只读服务。所有 git 调用都经过 {@link GitRunner}。
 */
public final class GitService {

    /**
     * §3.4.7 的 git log 选项。在设计文档的基础上加了几项，让输出不受用户 Git 配置影响：
     * {@code --root}（{@code log.showRoot=false} 会隐藏根提交的文件变更）、
     * {@code --no-textconv}（textconv 会运行外部程序并改变增删行统计）、
     * {@code --no-ext-diff}（外部差异程序），{@code --no-color}、{@code --no-show-signature}（签名校验信息会混进输出）。
     * 上面的 {@link GitRunner#PINNED_CONFIG} 与 {@code GIT_NO_REPLACE_OBJECTS} 也固定在每条命令上。
     */
    static final List<String> LOG_OPTIONS = List.of(
            GitLogParser.FORMAT,
            "--raw", "--numstat", "-M", "-z", "--diff-merges=first-parent",
            "--root", "--no-textconv", "--no-ext-diff", "--no-color", "--no-show-signature");

    private final GitRunner runner;

    /** 从 PATH 查找 git，超时 60 秒。 */
    public GitService() {
        this(new GitRunner());
    }

    public GitService(GitRunner runner) {
        this.runner = Objects.requireNonNull(runner, "runner");
    }

    /**
     * 检测 Git 是否可执行以及它的版本（§2.2.1"Git 环境状态"、§2.3.2 校验阶段的第二步）。
     *
     * @throws GitException git 无法启动（未安装、路径错误）或版本输出无法识别时为
     *                      {@link GitException.Kind#START_FAILED} / {@link GitException.Kind#OUTPUT_UNREADABLE}
     */
    public GitEnvironment environment() throws GitException {
        GitResult<String> result = runner.runText(null, GitCommand.of("--version")).requireSuccess();
        GitVersion version;
        try {
            version = GitVersion.parse(result.stdout());
        } catch (IllegalArgumentException unreadable) {
            throw GitException.outputUnreadable(result.commandLine(), unreadable, result.stderr());
        }
        return new GitEnvironment(runner.executable(), version);
    }

    /**
     * 定位仓库根目录（§2.2.1②）：用户可以选择仓库根目录，也可以选择其中任意子目录。
     * 在配置文件、工作区或子模块里运行时，git 会沿上级目录找到包含 {@code .git} 的那一层。
     *
     * <p>返回的路径尚未经过 {@code toRealPath()}；调用方需要消掉符号链接和大小写差异时应自行调用。
     *
     * @throws GitException 不是 Git 仓库时为 {@link GitException.Kind#NON_ZERO_EXIT}，stderr 含
     *                      {@code not a git repository}
     */
    public Path findRepositoryRoot(Path directory) throws GitException {
        return findRepositoryRoot(directory, new CancellationToken());
    }

    /** 同 {@link #findRepositoryRoot(Path)}，可取消。 */
    public Path findRepositoryRoot(Path directory, CancellationToken token) throws GitException {
        // 这里不能加末尾的 "--"：rev-parse 会把非选项参数原样输出，"--" 会变成输出的第二行
        GitResult<String> result = runner.runText(directory,
                GitCommand.of("rev-parse", "--show-toplevel"), token).requireSuccess();
        String text = result.stdout().strip();
        if (text.isEmpty() || text.lines().count() != 1) {
            throw GitException.outputUnreadable(result.commandLine(),
                    new GitOutputParseException("rev-parse --show-toplevel 的输出不符合预期：" + text),
                    result.stderr());
        }
        try {
            return Path.of(text).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            throw GitException.outputUnreadable(result.commandLine(), e, result.stderr());
        }
    }

    /**
     * 仓库是否已经有提交。新建的空仓库没有 HEAD，许多 git 命令都会失败，所以打开流程先问这一句，
     * 空仓库直接进入 P3 的空状态（§2.3.2"校验通过后"）。
     */
    public boolean hasCommits(Path repo, CancellationToken token) throws GitException {
        // --quiet 让"没有 HEAD"这种预期情况不往 stderr 写 fatal；退出码 1 表示确实没有
        GitResult<String> result = runner.runText(repo,
                GitCommand.of("rev-parse", "--verify", "--quiet", "HEAD"), token);
        if (result.succeeded()) {
            return true;
        }
        if (result.exitCode() == 1 && result.stderr().isBlank()) {
            return false;
        }
        throw GitException.nonZeroExit(result.commandLine(), result.exitCode(), result.stderr());
    }

    /**
     * 某一版本范围内的提交数，用于 P2 的"读取提交 1200 / 5800"（§2.2.6(a)）：{@code git rev-list --count}。
     *
     * <p>与 {@link #readLog} 用同一个版本范围时，两者数出来的条数一致：合并提交算一条，
     * 因为 {@code git log --diff-merges=first-parent} 也为每个提交只输出一条记录。
     *
     * @param revisions 与 {@link #readLog} 的 {@code revisions} 相同，通常是一个提交哈希；增量构建时为
     *                  {@code 旧head..HEAD}
     * @throws GitException 命令失败、被取消，或输出不是数字
     */
    public long countCommits(Path repo, String revisions, CancellationToken token) throws GitException {
        requireRevision(revisions);
        GitResult<String> result = runner.runText(repo,
                GitCommand.of("rev-list", "--count", revisions, "--"), token).requireSuccess();
        String text = result.stdout().strip();
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            throw GitException.outputUnreadable(result.commandLine(), e, result.stderr());
        }
    }

    /** 同 {@link #countCommits(Path, String, CancellationToken)}，不可取消。 */
    public long countCommits(Path repo, String revisions) throws GitException {
        return countCommits(repo, revisions, new CancellationToken());
    }

    /** 当前 HEAD 的完整哈希，以及它所在的分支（分离头指针时 ref 为 null）。 */
    public HeadInfo readHead(Path repo) throws GitException {
        return readHead(repo, new CancellationToken());
    }

    /** 同 {@link #readHead(Path)}，可取消。 */
    public HeadInfo readHead(Path repo, CancellationToken token) throws GitException {
        // 末尾的 "--" 防止工作区里恰好有名为 HEAD 的文件时出现歧义；rev-parse 会把它原样输出成第三行
        GitResult<String> result = runner.runText(repo,
                GitCommand.of("rev-parse", "HEAD", "--symbolic-full-name", "HEAD", "--"), token).requireSuccess();
        String[] lines = result.stdout().strip().split("\\R");
        if (lines.length < 2) {
            throw GitException.outputUnreadable(result.commandLine(),
                    new GitOutputParseException("rev-parse 输出不完整：" + result.stdout()), result.stderr());
        }
        String hash = lines[0].strip();
        String ref = lines[1].strip();
        return new HeadInfo(hash, ref.equals("HEAD") ? null : ref);
    }

    /** 从 HEAD 读取全部提交，顺序与 git log 一致。 */
    public List<CommitRecord> readLog(Path repo) throws GitException {
        return readLog(repo, "HEAD", commit -> { }, new CancellationToken());
    }

    /**
     * 读取 {@code revisions} 可达的提交。传入具体哈希可以锁定一份快照：即使之后 HEAD 前进，结果也不变。
     * 增量构建时为 {@code 旧head..HEAD}。
     *
     * @param onCommit 每解析出一个提交就在调用线程上回调一次，供显示进度
     * @param token    取消后本次读取以 {@link GitException.Kind#CANCELLED} 失败
     */
    public List<CommitRecord> readLog(Path repo, String revisions, Consumer<CommitRecord> onCommit,
                                      CancellationToken token) throws GitException {
        return readLogWithWarnings(repo, revisions, onCommit, token).commits();
    }

    /** 读取结果，连同 git 在读取过程中给出的提示（例如重命名检测因文件过多被跳过）。 */
    public record LogResult(List<CommitRecord> commits, List<String> warnings) {

        public LogResult {
            commits = List.copyOf(commits);
            warnings = List.copyOf(warnings);
        }
    }

    /**
     * 同 {@link #readLog}，但保留 git 的提示。提示写在 stderr 里：不翻译的话，大提交的重命名被跳过时
     * 界面上的增删行数会偏大，用户却没有任何说明。
     */
    public LogResult readLogWithWarnings(Path repo, String revisions, Consumer<CommitRecord> onCommit,
                                         CancellationToken token) throws GitException {
        requireRevision(revisions);
        List<String> args = new ArrayList<>(LOG_OPTIONS.size() + 2);
        args.add(revisions);
        args.addAll(LOG_OPTIONS);
        args.add("--");

        List<CommitRecord> commits = new ArrayList<>();
        GitResult<Integer> result = runner.run(repo, GitCommand.of("log", args),
                stdout -> GitLogParser.parse(stdout, commit -> {
                    commits.add(commit);
                    onCommit.accept(commit);
                }), token).requireSuccess();
        return new LogResult(commits, warningsFrom(result.stderr()));
    }

    /** 版本范围不能为空，也不能以 {@code -} 开头（否则会被 git 当成选项）。 */
    private static void requireRevision(String revisions) {
        Objects.requireNonNull(revisions, "revisions");
        if (revisions.isEmpty() || revisions.startsWith("-")) {
            throw new IllegalArgumentException("无效的版本范围: " + revisions);
        }
    }

    /**
     * 把 git 的提示翻译成面向用户的中文。每个提交都可能重复输出同一条提示，所以只保留一次；
     * 没有识别的提示原样保留，前面标明来源。
     */
    static List<String> warningsFrom(String stderr) {
        Set<String> warnings = new LinkedHashSet<>();
        for (String line : stderr.split("\\R")) {
            String text = line.strip().replaceFirst("^warning:\\s*", "");
            if (text.isEmpty()) {
                continue;
            }
            if (text.contains("rename detection was skipped")) {
                warnings.add("文件太多，git 跳过了重命名检测：重命名的文件会显示为“删除 + 新增”，增删行数可能偏大。");
            } else if (!text.contains("diff.renameLimit")) { // 同一件事的第二行，已由上面的提示说明
                warnings.add("git 提示：" + text);
            }
        }
        return List.copyOf(warnings);
    }
}
