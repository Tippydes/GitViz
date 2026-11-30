package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.service.git.GitException;
import edu.pbl.gitviz.service.git.GitRunner;
import edu.pbl.gitviz.service.git.GitService;
import edu.pbl.gitviz.testutil.FakeGit;
import edu.pbl.gitviz.testutil.TestRepo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RepositoryLoaderTest {

    @TempDir
    Path temp;

    @Test
    void sortsByAuthorTimeNewestFirstEvenWhenGitLogOrderDiffers() throws GitException, OpenFailure {
        TestRepo repo = TestRepo.init(temp);
        String later = repo.at("2026-11-02T10:00:00+08:00").write("a.txt", "1\n").commit("作者时间较晚的父提交");
        String earlier = repo.at("2026-11-01T10:00:00+08:00").write("a.txt", "2\n").commit("作者时间较早的子提交");

        List<String> gitLogOrder = hashes(repo.gitService().readLog(repo.root()));
        List<String> displayOrder = hashes(new RepositoryLoader(repo.gitService()).load(repo.root()).commits());

        assertEquals(List.of(earlier, later), gitLogOrder);
        assertEquals(List.of(later, earlier), displayOrder);
    }

    @Test
    void keepsGitLogOrderForCommitsWithTheSameAuthorTime() throws OpenFailure {
        TestRepo repo = TestRepo.init(temp);
        String first = repo.at("2026-11-01T10:00:00+08:00").write("a.txt", "1\n").commit("一");
        String second = repo.at("2026-11-01T10:00:00+08:00").write("a.txt", "2\n").commit("二");
        String third = repo.at("2026-11-01T10:00:00+08:00").write("a.txt", "3\n").commit("三");

        RepositorySession session = new RepositoryLoader(repo.gitService()).load(repo.root());

        assertEquals(List.of(third, second, first), hashes(session.commits()));
    }

    @Test
    void buildsASessionWithHeadAndAHashIndex() throws OpenFailure, IOException {
        TestRepo repo = TestRepo.init(temp);
        String first = repo.write("a.txt", "1\n").commit("一");
        String second = repo.write("a.txt", "2\n").commit("二");

        RepositorySession session = new RepositoryLoader(repo.gitService()).load(repo.root());

        assertSameDirectory(repo.root(), session.repoRoot());
        assertEquals("repo", session.displayName());
        assertEquals(second, session.head().orElseThrow().hash());
        assertEquals(2, session.commitCount());
        assertSame(session.commits().get(1), session.findCommit(first).orElseThrow());
        assertTrue(session.findCommit("f".repeat(40)).isEmpty());
    }

    @Test
    void openingARepositoryLeavesItExactlyAsItWas() throws OpenFailure {
        TestRepo repo = TestRepo.init(temp);
        repo.write("a.txt", "a\n").write(".gitignore", "*.log\n").commit("初始化");
        repo.write("a.txt", "未提交的改动\n").write("新文件.txt", "未跟踪\n").write("debug.log", "被忽略\n");

        String statusBefore = repo.git("status", "--porcelain", "--ignored");
        Map<String, String> filesBefore = snapshot(repo.root());
        new RepositoryLoader(repo.gitService()).load(repo.root());
        Map<String, String> filesAfter = snapshot(repo.root());
        String statusAfter = repo.git("status", "--porcelain", "--ignored");

        assertEquals(filesBefore, filesAfter, "仓库目录（包括 .git）中的文件不能有任何新增或修改");
        assertEquals(statusBefore, statusAfter);
    }

    @Test
    void theSessionsHeadAndCommitListComeFromTheSameSnapshot() throws OpenFailure {
        TestRepo repo = TestRepo.init(temp);
        String first = repo.write("a.txt", "1\n").commit("第一次");
        RepositoryLoader loader = new RepositoryLoader(repo.gitService());
        RepositorySession session = loader.load(repo.root());
        repo.write("a.txt", "2\n").commit("加载之后又有人提交");

        // 同一次加载内部：HEAD 与列表都来自 readHead 得到的哈希，而不是各自再去读 HEAD
        assertEquals(first, session.head().orElseThrow().hash());
        assertEquals(List.of(first), hashes(session.commits()));
    }

    @Test
    void preEpochCommitsHaveUnknownTimesSortLastAndTheWholeRepositoryStillOpens() throws OpenFailure {
        // 实测 git 2.56：所有 1970 年以前的提交都输出空的 %at/%ai，所以两条都是"未知"
        TestRepo repo = TestRepo.init(temp);
        String normal = repo.at("2026-11-01T10:00:00+08:00").write("a.txt", "1\n").commit("正常提交");
        String first = repo.importCommit("张三", "zhang@example.com", -315619200L, "+0800", "1960 年的提交",
                "b.txt", "2\n");
        // HEAD 本身就是 1969 年的提交：打开仓库时 HEAD 的时间未知也不能有问题
        String second = repo.importCommit("李四", "li@example.com", -1L, "+0000", "1969 年的提交",
                "c.txt", "3\n");

        RepositorySession session = new RepositoryLoader(repo.gitService()).load(repo.root());

        // 有时间的排在前面；时间未知的排在最后，保持 git log 的顺序（HEAD 在前）
        assertEquals(List.of(normal, second, first), hashes(session.commits()));
        assertEquals(second, session.head().orElseThrow().hash());
        assertEquals(TimeDisplay.UNKNOWN, TimeDisplay.defaults().format(session.commits().get(1)));
        assertEquals(TimeDisplay.UNKNOWN, TimeDisplay.defaults().format(session.commits().get(2)));
        assertEquals(3, session.commitCount(), "时间未知的提交不能让整个仓库打不开");
    }

    @Test
    void openingAFolderThatIsNotARepositoryIsReportedAsNotARepository() throws IOException {
        Path folder = Files.createDirectories(temp.resolve("plain-folder"));

        OpenFailure failure = assertThrows(OpenFailure.class,
                () -> new RepositoryLoader(isolatedGit()).load(folder));

        assertFailure(ErrorType.NOT_A_REPOSITORY, failure);
        assertTrue(failure.info().message().contains(".git"));
    }

    @Test
    void aPathThatDoesNotExistIsReportedBeforeCheckingGit() {
        // git 也不可用：先说路径不存在，这个原因更根本
        GitService git = new GitService(new GitRunner(temp.resolve("no-such-git.exe").toString(),
                Duration.ofSeconds(10), Map.of()));

        OpenFailure failure = assertThrows(OpenFailure.class,
                () -> new RepositoryLoader(git).load(temp.resolve("不存在的文件夹")));

        assertEquals(ErrorType.PATH_MISSING, failure.info().type());
    }

    @Test
    void aFileCannotBeOpenedAsARepository() throws IOException {
        TestRepo repo = TestRepo.init(temp);
        Path file = repo.root().resolve("readme.md");
        Files.writeString(file, "文档\n", StandardCharsets.UTF_8);

        OpenFailure failure = assertThrows(OpenFailure.class, () -> new RepositoryLoader(repo.gitService()).load(file));

        assertEquals(ErrorType.NOT_A_DIRECTORY, failure.info().type());
    }

    @Test
    void aPathThatRunsThroughAFileIsReportedAsMissingNotAsAPermissionProblem() throws IOException {
        // readme.md/sub：既不是权限问题，也不是"仓库损坏"。报"没有读取权限"会把用户引向权限设置
        TestRepo repo = TestRepo.init(temp);
        repo.write("readme.md", "文档\n").commit("初始化");

        OpenFailure failure = assertThrows(OpenFailure.class, () -> new RepositoryLoader(repo.gitService())
                .load(repo.root().resolve("readme.md").resolve("sub")));

        assertEquals(ErrorType.PATH_MISSING, failure.info().type());
    }

    @Test
    void aGitThatStopsRespondingWhileReadingIsReportedAsATimeout() {
        // 版本检测正常，读取提交时卡住：这不是"未检测到 Git"，要说超时（表 3 第七行）
        TestRepo repo = TestRepo.init(temp.resolve("repo"));
        repo.write("a.txt", "1\n").commit("初始化");
        GitService hangingGit = new GitService(new GitRunner(
                FakeGit.versionThenHangs(temp, 6).toString(), Duration.ofSeconds(2), Map.of()));

        OpenFailure failure = assertThrows(OpenFailure.class,
                () -> new RepositoryLoader(hangingGit).load(repo.root()));

        assertEquals(ErrorType.COMMAND_FAILED, failure.info().type());
        assertTrue(failure.info().message().contains("超时"), failure.info().message());
        assertTrue(failure.info().technicalDetails().contains("rev-parse"), "技术详情要保留被卡住的命令");
    }

    @Test
    void anEmptyRepositoryOpensWithAnEmptyCommitList() throws OpenFailure, IOException {
        TestRepo repo = TestRepo.init(temp);

        RepositorySession session = new RepositoryLoader(repo.gitService()).load(repo.root());

        assertFalse(session.hasCommits());
        assertTrue(session.head().isEmpty());
        assertEquals(0, session.commitCount());
        assertSameDirectory(repo.root(), session.repoRoot());
    }

    @Test
    void aSubdirectoryOfTheRepositoryResolvesToItsRoot() throws OpenFailure, IOException {
        TestRepo repo = TestRepo.init(temp);
        repo.write("src/main/java/A.java", "class A {}\n").commit("初始化");

        RepositorySession session = new RepositoryLoader(repo.gitService())
                .load(repo.root().resolve("src").resolve("main"));

        assertSameDirectory(repo.root(), session.repoRoot());
        assertEquals(1, session.commitCount(), "要读到仓库的全部提交，而不只是子目录下的");
    }

    @Test
    void aMissingGitIsReportedInsteadOfNotARepository() throws IOException {
        // 没装 Git 时，普通文件夹也不能误报成"不是 Git 仓库"：先排除环境问题（§2.3.2①）
        Path folder = Files.createDirectories(temp.resolve("plain-folder"));
        GitService git = new GitService(new GitRunner(temp.resolve("no-such-git.exe").toString(),
                Duration.ofSeconds(10), Map.of()));

        OpenFailure failure = assertThrows(OpenFailure.class, () -> new RepositoryLoader(git).load(folder));

        assertFailure(ErrorType.GIT_MISSING, failure);
    }

    @Test
    void anOldGitIsRejectedBeforeReadingAnything() throws OpenFailure {
        TestRepo repo = TestRepo.init(temp);
        repo.write("a.txt", "1\n").commit("初始化");
        GitService oldGit = new GitService(new GitRunner(
                FakeGit.version(temp, "git version 2.30.2.windows.1").toString(),
                Duration.ofSeconds(10), Map.of()));

        OpenFailure failure = assertThrows(OpenFailure.class,
                () -> new RepositoryLoader(oldGit).load(repo.root()));

        assertEquals(ErrorType.GIT_TOO_OLD, failure.info().type());
        assertTrue(failure.info().message().contains("2.30.2"));
    }

    @Test
    void aFailedOpenWritesNothing() throws IOException {
        // 场景三：选错了目录。整个过程中不写任何文件，也不留下任何记录
        GitService git = isolatedGit();
        Path folder = Files.createDirectories(temp.resolve("plain-folder"));
        Map<String, String> before = snapshot(temp);

        OpenFailure failure = assertThrows(OpenFailure.class, () -> new RepositoryLoader(git).load(folder));

        assertFailure(ErrorType.NOT_A_REPOSITORY, failure);
        assertEquals(before, snapshot(temp), "打开失败时不能新增或修改任何文件");
    }

    /**
     * 让 git 不越过临时目录向上查找：临时目录的上级恰好是某个仓库时，这里会被当成它的子目录。
     *
     * <p>目录名必须是 ASCII：surefire 故意把测试 JVM 的 {@code file.encoding} 设成 GBK，JDK 17 在 Linux 上
     * 会用它编码进程参数，中文路径传到 git 时已经变形，失败原因就变成"找不到目录"而不是"不是仓库"。
     */
    private GitService isolatedGit() {
        Map<String, String> environment = new HashMap<>(
                TestRepo.init(temp.resolve("isolation")).isolatedEnvironment());
        environment.put("GIT_CEILING_DIRECTORIES", temp.toString());
        return new GitService(new GitRunner("git", GitRunner.DEFAULT_TIMEOUT, environment));
    }

    /** 断言失败类型；类型不对时把 git 的原始输出一起报出来，否则在 CI 上只能看到"类型不对"。 */
    private static void assertFailure(ErrorType expected, OpenFailure failure) {
        assertEquals(expected, failure.info().type(), "git 输出：" + failure.info().rawOutput());
    }

    /**
     * 两个路径是否指向同一个目录。会话里的根目录来自 {@code rev-parse --show-toplevel}，是 git 规范化后的
     * 真实路径；而 Windows 上 {@code @TempDir} 沿用 {@code java.io.tmpdir}，可能是 8.3 短名
     * （{@code C:\Users\RUNNER~1\...}）。两者指向同一个目录，所以比较真实路径而不是字符串。
     */
    private static void assertSameDirectory(Path expected, Path actual) throws IOException {
        assertEquals(expected.toRealPath(), actual.toRealPath());
    }

    private static List<String> hashes(List<CommitRecord> commits) {
        return commits.stream().map(CommitRecord::hash).toList();
    }

    /** 相对路径 → 大小、修改时间、内容摘要，覆盖 .git 在内的全部文件。 */
    private static Map<String, String> snapshot(Path root) {
        Map<String, String> files = new TreeMap<>();
        try (Stream<Path> paths = Files.walk(root)) {
            paths.filter(Files::isRegularFile).forEach(file -> {
                try {
                    files.put(root.relativize(file).toString(), Files.size(file) + " "
                            + Files.getLastModifiedTime(file).toMillis() + " " + sha256(Files.readAllBytes(file)));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return files;
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
