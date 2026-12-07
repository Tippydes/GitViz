package edu.pbl.gitviz.service.git;

import edu.pbl.gitviz.model.ChangeType;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.DiffOptions;
import edu.pbl.gitviz.model.FileChange;
import edu.pbl.gitviz.model.FileDiff;
import edu.pbl.gitviz.model.HeadInfo;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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

    static final List<String> STAGE2_LOG_OPTIONS = List.of(
            GitLogParser.FORMAT,
            "--raw", "--numstat", "--no-renames", "-z", "--diff-merges=first-parent",
            "--root", "--no-textconv", "--no-ext-diff", "--no-color", "--no-show-signature");

    static final List<String> METADATA_LOG_OPTIONS = List.of(
            GitLogParser.FORMAT,
            "-z", "--no-color", "--no-show-signature");

    static final Duration STAGE2_TIMEOUT = Duration.ofMinutes(5);

    private static final List<String> SHOW_DIFF_OPTIONS = List.of(
            "--format=", "--patch", "--diff-merges=first-parent", "-M",
            "--root", "--no-textconv", "--no-ext-diff", "--no-color", "--no-show-signature");

    private static final List<String> SHOW_CHANGES_OPTIONS = List.of(
            "--format=", "--raw", "--numstat", "-M", "-z", "--diff-merges=first-parent",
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
     * 按设置里的可执行文件创建服务；{@code executable} 为 null 或空白时从 PATH 查找。
     *
     * <p>应用的默认服务与设置页的"检测"按钮共用这一处，避免两边各拼一遍 {@link GitRunner}。
     */
    public static GitService forExecutable(String executable) {
        if (executable == null || executable.isBlank()) {
            return new GitService();
        }
        return new GitService(new GitRunner(executable.strip(), GitRunner.DEFAULT_TIMEOUT, Map.of()));
    }

    /**
     * 检测 Git 是否可执行以及它的版本（§2.2.1"Git 环境状态"、§2.3.2 校验阶段的第二步）。
     *
     * @throws GitException git 无法启动（未安装、路径错误）或版本输出无法识别时为
     *                      {@link GitException.Kind#START_FAILED} / {@link GitException.Kind#OUTPUT_UNREADABLE}
     */
    public GitEnvironment environment() throws GitException {
        return environment(new CancellationToken());
    }

    /**
     * 同 {@link #environment()}，但可以取消：{@code git --version} 在 PATH 上有网络盘或包装脚本时可能卡住，
     * P2 的"取消"必须能结束它（§2.2.6(a)：任何时刻都可取消）。
     */
    public GitEnvironment environment(CancellationToken token) throws GitException {
        Objects.requireNonNull(token, "token");
        GitResult<String> result = runner.runText(null, GitCommand.of("--version"), token).requireSuccess();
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
        requireRevision(revisions, "revisions");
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

    /**
     * 判定 {@code ancestor} 是否是 {@code descendant} 的祖先（§2.3.2②）：
     * {@code git merge-base --is-ancestor <ancestor> <descendant>}。
     *
     * <p>退出码 0 表示是祖先，退出码 1 表示不是祖先。若旧提交哈希在仓库对象库中已不存在
     * （如历史被改写后经 {@code git gc} 回收、浅克隆或同路径换了仓库，git 以退出码 128 报告
     * {@code Not a valid commit name} / {@code Not a valid object name} / {@code bad object}），
     * 同样返回 false，由调用方安全降级为全量构建；其余错误（取消、超时、非 Git 仓库、权限不足等）
     * 仍抛出 {@link GitException}。
     */
    public boolean isAncestor(Path repo, String ancestor, String descendant, CancellationToken token)
            throws GitException {
        Objects.requireNonNull(repo, "repo");
        requireRevision(ancestor, "ancestor");
        requireRevision(descendant, "descendant");
        Objects.requireNonNull(token, "token");
        GitResult<String> result = runner.runText(repo,
                GitCommand.of("merge-base", "--is-ancestor", ancestor, descendant), token);
        if (result.succeeded()) {
            return true;
        }
        // merge-base --is-ancestor 约定退出码 1 即表示"不是祖先"，真正错误用 128 等其余非零码；
        // 不要求 stderr 为空，以免 git 输出无害 warning 时误判为读取失败
        if (result.exitCode() == 1) {
            return false;
        }
        if (result.exitCode() == 128 && isMissingCommitError(result.stderr())) {
            return false;
        }
        throw GitException.nonZeroExit(result.commandLine(), result.exitCode(), result.stderr());
    }

    /** 同 {@link #isAncestor(Path, String, String, CancellationToken)}，不可取消。 */
    public boolean isAncestor(Path repo, String ancestor, String descendant) throws GitException {
        return isAncestor(repo, ancestor, descendant, new CancellationToken());
    }

    private static boolean isMissingCommitError(String stderr) {
        String lower = stderr.toLowerCase(Locale.ROOT);
        return lower.contains("not a valid commit name")
                || lower.contains("not a valid object name")
                || lower.contains("invalid object name")
                || lower.contains("bad object");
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
        return runLog(repo, revisions, LOG_OPTIONS, true, onCommit, token, null);
    }

    /**
     * 阶段二全历史文件变更统计：使用 {@code --no-renames} 消除大重构提交的 O(D*A) 耗时，并允许更长超时。
     */
    public LogResult readStage2LogWithWarnings(Path repo, String revisions, CancellationToken token)
            throws GitException {
        return runLog(repo, revisions, STAGE2_LOG_OPTIONS, true, commit -> {}, token, STAGE2_TIMEOUT);
    }

    /**
     * 仅读取提交元数据（阶段一快速首屏，不触发 {@code --raw} / {@code --numstat} / {@code -M}）。
     */
    public LogResult readMetadataLogWithWarnings(Path repo, String revisions, Consumer<CommitRecord> onCommit,
                                                 CancellationToken token) throws GitException {
        return runLog(repo, revisions, METADATA_LOG_OPTIONS, false, onCommit, token, null);
    }

    private LogResult runLog(Path repo, String revisions, List<String> options, boolean withStats,
                             Consumer<CommitRecord> onCommit, CancellationToken token, Duration timeout)
            throws GitException {
        requireRevision(revisions, "revisions");
        List<String> args = new ArrayList<>(options.size() + 2);
        args.add(revisions);
        args.addAll(options);
        args.add("--");

        List<CommitRecord> commits = new ArrayList<>();
        GitRunner.StdoutReader<Integer> reader = stdout -> withStats
                ? GitLogParser.parse(stdout, commit -> {
                    commits.add(commit);
                    onCommit.accept(commit);
                })
                : GitLogParser.parseMetadata(stdout, commit -> {
                    commits.add(commit);
                    onCommit.accept(commit);
                });
        GitResult<Integer> result = (timeout == null
                ? runner.run(repo, GitCommand.of("log", args), reader, token)
                : runner.run(repo, GitCommand.of("log", args), reader, token, timeout))
                .requireSuccess();
        return new LogResult(commits, warningsFrom(result.stderr()));
    }

    /**
     * 按需读取单条提交的文件变更列表（供阶段一后台统计尚未完成时在 P5 详情页即时展示）。
     */
    public List<FileChange> readCommitFileChanges(Path repo, String commitHash, CancellationToken token)
            throws GitException {
        Objects.requireNonNull(repo, "repo");
        requireRevision(commitHash, "commitHash");
        Objects.requireNonNull(token, "token");
        List<String> args = new ArrayList<>(SHOW_CHANGES_OPTIONS.size() + 2);
        args.addAll(SHOW_CHANGES_OPTIONS);
        args.add(commitHash);
        args.add("--");
        GitResult<List<FileChange>> result = runner.run(repo, GitCommand.of("show", args),
                GitLogParser::parseFileChanges, token).requireSuccess();
        return result.stdout();
    }

    /**
     * 按需读取一次提交的说明正文（{@code %b}，不含首行标题，避免在详情页重复显示）。
     * 只有标题没有正文时返回空串。
     */
    public String readCommitBody(Path repo, String commitHash, CancellationToken token) throws GitException {
        Objects.requireNonNull(repo, "repo");
        requireRevision(commitHash, "commitHash");
        Objects.requireNonNull(token, "token");
        GitResult<String> result = runner.runText(repo,
                GitCommand.of("show", "-s", "--no-show-signature", "--no-color", "--format=%b", commitHash, "--"),
                token).requireSuccess();
        return result.stdout().replace("\r\n", "\n").stripTrailing();
    }

    /**
     * 按需读取一次提交中某个文件的统一差异（§2.2.4 ④）。
     * 合并提交以第一父提交为基准；重命名或复制会同时传入旧路径与新路径；
     * 二进制文件不启动 git 子进程，直接返回二进制标记。
     */
    public FileDiff readFileDiff(Path repo, String commitHash, FileChange change, CancellationToken token)
            throws GitException {
        return readFileDiff(repo, commitHash, change, DiffOptions.DEFAULTS, token);
    }

    /**
     * 同 {@link #readFileDiff(Path, String, FileChange, CancellationToken)}，并按 {@code options}
     * 传入 {@code -w}（忽略空白）与 {@code -U<n>}（上下文行数）。
     *
     * <p>输出按原始字节读入，再严格判断是否为合法 UTF-8：文件是 GBK 编码时
     * {@link FileDiff#nonUtf8()} 为 true，界面据此提示，而文本仍按宽松解码尽力显示。
     */
    public FileDiff readFileDiff(Path repo, String commitHash, FileChange change, DiffOptions options,
                                 CancellationToken token) throws GitException {
        Objects.requireNonNull(repo, "repo");
        requireRevision(commitHash, "commitHash");
        Objects.requireNonNull(change, "change");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(token, "token");
        if (change.binary()) {
            if (token.isCancelled()) {
                throw GitException.cancelled(List.of("git", "show", commitHash));
            }
            return FileDiff.binary(change);
        }
        GitTextDecoder.Decoded decoded = readPatch(repo, buildDiffArgs(commitHash, change, options, true), token);
        // Linux JDK 17 在测试（-Dfile.encoding=GBK）下会用默认字符集编码命令行参数，导致含非 ASCII 的路径匹配不到；
        // 当路径含非 ASCII 字符且返回补丁未命中目标分段时（例如 ASCII ↔ 非 ASCII 重命名仅匹配到 ASCII 侧的整文件删/增），
        // 改读该提交完整补丁再按 UTF-8 路径精确匹配。
        if (hasNonAsciiPath(change) && !GitDiffParser.hasTargetSection(change, decoded.text())) {
            // 已知限制：这条回退读的是整次提交的补丁，nonUtf8 也就成了"整份补丁里有没有坏字节"。
            // 若同一次提交还改了另一个 GBK 文件，本身是合法 UTF-8 的目标文件会被连带标成 nonUtf8，
            // 界面上只是多一条黄色提示，文本显示不受影响。要精确到单文件得按 diff 分段切原始字节，
            // 而这条路径只在非 ASCII 路径没命中分段时才会走到，暂不为此增加解码复杂度。
            decoded = readPatch(repo, buildDiffArgs(commitHash, change, options, false), token);
        }
        return GitDiffParser.parse(change, decoded.text(), options.ignoreWhitespace(), decoded.nonUtf8());
    }

    /** 读一次补丁，保留原始字节以判断编码（§2.2.4 ④）。 */
    private GitTextDecoder.Decoded readPatch(Path repo, List<String> args, CancellationToken token)
            throws GitException {
        GitResult<byte[]> result = runner.runBytes(repo, GitCommand.of("show", args), token).requireSuccess();
        return GitTextDecoder.decodeUtf8(result.stdout());
    }

    private static List<String> buildDiffArgs(String commitHash, FileChange change, DiffOptions options,
                                              boolean includePaths) {
        List<String> args = new ArrayList<>(SHOW_DIFF_OPTIONS.size() + 8);
        args.add(commitHash);
        args.addAll(SHOW_DIFF_OPTIONS);
        if (change.changeType() == ChangeType.C) {
            args.add("-C");
        }
        if (options.ignoreWhitespace()) {
            // 写成完整形式，和 -w 等价，但读代码时不必再查文档
            args.add("--ignore-all-space");
        }
        args.add("-U" + options.contextLines());
        args.add("--");
        if (includePaths) {
            if (change.oldPath() != null) {
                args.add(topLiteralPathspec(change.oldPath()));
            }
            args.add(topLiteralPathspec(change.path()));
        }
        return args;
    }

    private static String topLiteralPathspec(String repoRelativePath) {
        return ":(top,literal)" + repoRelativePath;
    }

    private static boolean hasNonAsciiPath(FileChange change) {
        return hasNonAscii(change.path()) || (change.oldPath() != null && hasNonAscii(change.oldPath()));
    }

    private static boolean hasNonAscii(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static void requireRevision(String revision, String name) {
        Objects.requireNonNull(revision, name);
        if (revision.isEmpty() || revision.startsWith("-")) {
            throw new IllegalArgumentException("无效的版本标识: " + revision);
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
