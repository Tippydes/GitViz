package edu.pbl.gitviz.service;

import edu.pbl.gitviz.common.Platform;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitRunner;
import edu.pbl.gitviz.service.git.GitService;
import edu.pbl.gitviz.testutil.FakeGit;
import edu.pbl.gitviz.testutil.TestRepo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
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
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RepositoryLoaderTest {

    @TempDir
    Path temp;

    private TestDataDirectory data;

    @AfterEach
    void closeDataDirectory() {
        if (data != null) {
            data.close();
        }
    }

    /** 每个测试用一份临时数据目录；测试从不触碰真实的 {@code ~/.gitviz}。 */
    private RepositoryLoader loader(GitService git) {
        if (data == null) {
            data = TestDataDirectory.create(temp.resolve("data"));
        }
        return data.registry().newLoader(git);
    }

    @Test
    void sortsByAuthorTimeNewestFirstEvenWhenGitLogOrderDiffers() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        String later = repo.at("2026-11-02T10:00:00+08:00").write("a.txt", "1\n").commit("作者时间较晚的父提交");
        String earlier = repo.at("2026-11-01T10:00:00+08:00").write("a.txt", "2\n").commit("作者时间较早的子提交");

        List<String> gitLogOrder = hashes(repo.gitService().readLog(repo.root()));
        List<String> displayOrder = hashes(loader(repo.gitService()).load(repo.root()).commits());

        assertEquals(List.of(earlier, later), gitLogOrder);
        assertEquals(List.of(later, earlier), displayOrder);
    }

    @Test
    void keepsGitLogOrderForCommitsWithTheSameAuthorTime() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        String first = repo.at("2026-11-01T10:00:00+08:00").write("a.txt", "1\n").commit("一");
        String second = repo.at("2026-11-01T10:00:00+08:00").write("a.txt", "2\n").commit("二");
        String third = repo.at("2026-11-01T10:00:00+08:00").write("a.txt", "3\n").commit("三");

        RepositorySession session = loader(repo.gitService()).load(repo.root());

        assertEquals(List.of(third, second, first), hashes(session.commits()));
    }

    @Test
    void buildsASessionWithHeadAndAHashIndex() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        String first = repo.write("a.txt", "1\n").commit("一");
        String second = repo.write("a.txt", "2\n").commit("二");

        RepositorySession session = loader(repo.gitService()).load(repo.root());

        assertSameDirectory(repo.root(), session.repoRoot());
        assertEquals("repo", session.displayName());
        assertEquals(second, session.head().orElseThrow().hash());
        assertEquals(2, session.commitCount());
        assertSame(session.commits().get(1), session.findCommit(first).orElseThrow());
        assertTrue(session.findCommit("f".repeat(40)).isEmpty());
    }

    @Test
    void openingARepositoryLeavesItExactlyAsItWas() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        repo.write("a.txt", "a\n").write(".gitignore", "*.log\n").commit("初始化");
        repo.write("a.txt", "未提交的改动\n").write("新文件.txt", "未跟踪\n").write("debug.log", "被忽略\n");

        String statusBefore = repo.git("status", "--porcelain", "--ignored");
        Map<String, String> filesBefore = snapshot(repo.root());
        loader(repo.gitService()).load(repo.root());
        Map<String, String> filesAfter = snapshot(repo.root());
        String statusAfter = repo.git("status", "--porcelain", "--ignored");

        assertEquals(filesBefore, filesAfter, "仓库目录（包括 .git）中的文件不能有任何新增或修改");
        assertEquals(statusBefore, statusAfter);
    }

    @Test
    void theSessionsHeadAndCommitListComeFromTheSameSnapshot() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        String first = repo.write("a.txt", "1\n").commit("第一次");
        RepositoryLoader loader = loader(repo.gitService());
        RepositorySession session = loader.load(repo.root());
        repo.write("a.txt", "2\n").commit("加载之后又有人提交");

        // 同一次加载内部：HEAD 与列表都来自 readHead 得到的哈希，而不是各自再去读 HEAD
        assertEquals(first, session.head().orElseThrow().hash());
        assertEquals(List.of(first), hashes(session.commits()));
    }

    @Test
    void preEpochCommitsHaveUnknownTimesSortLastAndTheWholeRepositoryStillOpens() throws Exception {
        // 实测 git 2.56：所有 1970 年以前的提交都输出空的 %at/%ai，所以两条都是"未知"
        TestRepo repo = TestRepo.init(temp);
        String normal = repo.at("2026-11-01T10:00:00+08:00").write("a.txt", "1\n").commit("正常提交");
        String first = repo.importCommit("张三", "zhang@example.com", -315619200L, "+0800", "1960 年的提交",
                "b.txt", "2\n");
        // HEAD 本身就是 1969 年的提交：打开仓库时 HEAD 的时间未知也不能有问题
        String second = repo.importCommit("李四", "li@example.com", -1L, "+0000", "1969 年的提交",
                "c.txt", "3\n");

        RepositorySession session = loader(repo.gitService()).load(repo.root());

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
                () -> loader(isolatedGit()).load(folder));

        assertFailure(ErrorType.NOT_A_REPOSITORY, failure);
        assertTrue(failure.info().message().contains(".git"));
    }

    @Test
    void aPathThatDoesNotExistIsReportedBeforeCheckingGit() {
        // git 也不可用：先说路径不存在，这个原因更根本
        GitService git = new GitService(new GitRunner(temp.resolve("no-such-git.exe").toString(),
                Duration.ofSeconds(10), Map.of()));

        OpenFailure failure = assertThrows(OpenFailure.class,
                () -> loader(git).load(temp.resolve("不存在的文件夹")));

        assertEquals(ErrorType.PATH_MISSING, failure.info().type());
    }

    @Test
    void aFileCannotBeOpenedAsARepository() throws IOException {
        TestRepo repo = TestRepo.init(temp);
        Path file = repo.root().resolve("readme.md");
        Files.writeString(file, "文档\n", StandardCharsets.UTF_8);

        OpenFailure failure = assertThrows(OpenFailure.class, () -> loader(repo.gitService()).load(file));

        assertEquals(ErrorType.NOT_A_DIRECTORY, failure.info().type());
    }

    @Test
    void aPathThatRunsThroughAFileIsReportedAsMissingNotAsAPermissionProblem() throws IOException {
        // readme.md/sub：既不是权限问题，也不是"仓库损坏"。报"没有读取权限"会把用户引向权限设置
        TestRepo repo = TestRepo.init(temp);
        repo.write("readme.md", "文档\n").commit("初始化");

        OpenFailure failure = assertThrows(OpenFailure.class, () -> loader(repo.gitService())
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
                () -> loader(hangingGit).load(repo.root()));

        assertEquals(ErrorType.COMMAND_FAILED, failure.info().type());
        assertTrue(failure.info().message().contains("超时"), failure.info().message());
        assertTrue(failure.info().technicalDetails().contains("rev-parse"), "技术详情要保留被卡住的命令");
    }

    @Test
    void anEmptyRepositoryOpensWithAnEmptyCommitList() throws OpenFailure, IOException {
        TestRepo repo = TestRepo.init(temp);

        RepositorySession session = loader(repo.gitService()).load(repo.root());

        assertFalse(session.hasCommits());
        assertTrue(session.head().isEmpty());
        assertEquals(0, session.commitCount());
        assertNull(session.record().rootCommitHash());
        assertEquals(0, session.record().lastCommitCount());
        assertSameDirectory(repo.root(), session.repoRoot());
    }

    @Test
    void aSubdirectoryOfTheRepositoryResolvesToItsRoot() throws OpenFailure, IOException {
        TestRepo repo = TestRepo.init(temp);
        repo.write("src/main/java/A.java", "class A {}\n").commit("初始化");

        RepositorySession session = loader(repo.gitService())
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

        OpenFailure failure = assertThrows(OpenFailure.class, () -> loader(git).load(folder));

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
                () -> loader(oldGit).load(repo.root()));

        assertEquals(ErrorType.GIT_TOO_OLD, failure.info().type());
        assertTrue(failure.info().message().contains("2.30.2"));
    }

    @Test
    void aFailedOpenWritesNothing() throws IOException {
        // 场景三：选错了目录。整个过程中不写任何文件，也不留下任何记录
        GitService git = isolatedGit();
        RepositoryLoader loader = loader(git);
        Path folder = Files.createDirectories(temp.resolve("plain-folder"));
        Map<String, String> before = snapshot(temp);

        OpenFailure failure = assertThrows(OpenFailure.class, () -> loader.load(folder));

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

    @Test
    void theLoadedSessionCarriesTheRecordButNothingIsWrittenBeforeCommit() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        String rootCommit = repo.write("a.txt", "1\n").commit("初始化");
        repo.write("a.txt", "2\n").commit("第二个提交");

        RepositorySession session = loader(repo.gitService()).load(repo.root());

        RepositoryRecord record = session.record();
        assertEquals(rootCommit, record.rootCommitHash(), "根提交是没有父提交的那一条");
        assertEquals(2, record.lastCommitCount());
        assertEquals(1, record.openCount());
        assertEquals("repo", record.displayName());
        assertEquals(repo.root().toRealPath().toString(), record.path());
        assertTrue(data.registry().records().isEmpty(), "只把结果交给界面，打开流程本身不写记录");

        data.registry().recordOpened(record);
        data.awaitWrites();

        assertEquals(1, data.registry().records().size());
        assertTrue(Files.exists(data.repositoriesFile()), "commit 之后才出现 repositories.json");
    }

    @Test
    void openingThroughASubdirectoryReusesTheSameRecord() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        repo.write("src/main/A.java", "class A {}\n").commit("初始化");
        Path subdirectory = Files.createDirectories(repo.root().resolve("src/main"));

        RepositorySession first = loader(repo.gitService()).load(subdirectory);
        data.registry().recordOpened(first.record());
        RepositorySession second = loader(repo.gitService()).load(repo.root());
        data.registry().recordOpened(second.record());
        data.awaitWrites();

        List<RepositoryRecord> records = data.registry().records();
        assertEquals(1, records.size(), "子目录和根目录是同一个仓库，只应有一条记录");
        assertEquals(2, records.get(0).openCount());
        assertEquals(repo.root().toRealPath().toString(), records.get(0).path(), "记录里保存的是仓库根目录");
    }

    @Test
    void onlyCaseDifferenceInThePathStillReusesTheRecord() throws Exception {
        Assumptions.assumeTrue(Platform.isWindows(), "路径不区分大小写是 Windows 的行为");
        TestRepo repo = TestRepo.init(temp);
        repo.write("a.txt", "1\n").commit("初始化");
        Path upperCase = Path.of(repo.root().toAbsolutePath().toString().toUpperCase(Locale.ROOT));

        RepositorySession first = loader(repo.gitService()).load(repo.root());
        data.registry().recordOpened(first.record());
        RepositorySession second = loader(repo.gitService()).load(upperCase);
        data.registry().recordOpened(second.record());

        assertEquals(1, data.registry().records().size());
        assertEquals(2, data.registry().records().get(0).openCount());
    }

    @Test
    void refreshingUpdatesTheCommitCountWithoutCountingAsANewOpen() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        repo.write("a.txt", "1\n").commit("初始化");
        RepositorySession opened = loader(repo.gitService()).load(repo.root());
        data.registry().recordOpened(opened.record());
        repo.write("a.txt", "2\n").commit("刷新前新增的提交");

        RepositorySession refreshed = loader(repo.gitService()).loadForRefresh(repo.root(), new CancellationToken());
        data.registry().recordOpened(refreshed.record());

        RepositoryRecord record = data.registry().records().get(0);
        assertEquals(2, record.lastCommitCount());
        assertEquals(1, record.openCount(), "F5 不是一次新的打开");
        assertEquals(opened.record().lastOpenedAt(), record.lastOpenedAt());
    }

    @Test
    void aFailedOpenLeavesNoRecordBehind() throws Exception {
        Path folder = Files.createDirectories(temp.resolve("plain-folder"));
        GitService git = isolatedGit();

        assertThrows(OpenFailure.class, () -> loader(git).load(folder));

        assertTrue(data.registry().records().isEmpty());
        assertFalse(Files.exists(data.repositoriesFile()));
    }

    @Test
    void inspectReturnsTheRootCommitWithoutCreatingARecord() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        String root = repo.write("a.txt", "1\n").commit("初始化");
        repo.write("a.txt", "2\n").commit("第二个提交");

        RepositoryLocation location = loader(repo.gitService()).inspect(repo.root(), new CancellationToken());

        assertSameDirectory(repo.root(), location.root());
        assertEquals(root, location.rootCommitHash());
        assertEquals(2, location.commitCount());
        assertTrue(location.hasCommits());
        assertTrue(data.registry().records().isEmpty(),
                "重新定位前的检查只读，不产生也不修改仓库记录");
    }

    @Test
    void inspectAnEmptyRepositoryHasNoRootCommit() throws Exception {
        TestRepo repo = TestRepo.init(temp);

        RepositoryLocation location = loader(repo.gitService()).inspect(repo.root(), new CancellationToken());

        assertNull(location.rootCommitHash());
        assertEquals(0, location.commitCount());
        assertFalse(location.hasCommits());
    }

    @Test
    void inspectARandomFolderFailsWithTheSameErrorAsOpeningIt() throws IOException {
        Path folder = Files.createDirectories(temp.resolve("plain-folder"));

        OpenFailure failure = assertThrows(OpenFailure.class,
                () -> loader(isolatedGit()).inspect(folder, new CancellationToken()));

        assertFailure(ErrorType.NOT_A_REPOSITORY, failure);
    }

    @Test
    void aFailedRefreshLeavesTheExistingRecordUntouched() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        repo.write("a.txt", "1\n").commit("初始化");
        GitService git = repo.gitService();
        RepositorySession opened = loader(git).load(repo.root());
        data.registry().recordOpened(opened.record());
        RepositoryRecord before = data.registry().records().get(0);

        // 仓库被整个移走（或删掉）：工作区里的 F5 会失败，但原会话与已有记录必须原样保留
        // （§2.3.1 规则 3：失败不留下半成品，也不改写已有数据）
        Path original = repo.root();
        Files.move(original, temp.resolve("moved-away"));

        assertThrows(OpenFailure.class, () -> loader(git).loadForRefresh(original, new CancellationToken()));

        assertEquals(List.of(before), data.registry().records());
        assertEquals(before.openCount(), data.registry().records().get(0).openCount(),
                "失败的刷新不是一次新的打开");
    }

    @Test
    void rootCommitHashFallsBackToTheOldestCommitWhenNoRootIsLoaded() {
        // 浅克隆或 replace/graft 改写历史时，日志里可能一条无父提交都没有。此时必须退回最早的一条提交，
        // 否则会写出"有提交但没有根提交"的记录，下次启动被 decodeRecord 整条跳过（#31）
        CommitRecord older = TestCommits.commit("a".repeat(40), "李同学", "li@example.com", "第一次",
                "2026-11-01T09:00:00+08:00", 1);
        CommitRecord newer = TestCommits.commit("b".repeat(40), "李同学", "li@example.com", "第二次",
                "2026-11-02T09:00:00+08:00", 1);

        assertEquals("a".repeat(40), RepositoryLoader.rootCommitHash(List.of(newer, older)));
        assertNull(RepositoryLoader.rootCommitHash(List.of()), "空仓库仍然没有根提交");
    }

    @Test
    void rootCommitHashSkipsCommitsWithUnknownAuthorTime() {
        // #44 复审：NEWEST_FIRST 把"作者时间未知"排在最后，旧实现的 max 会把它挑成根提交——
        // 只要日志里有任意一条时间未知的提交（常见于手工构造或导入的历史），哪怕它是 HEAD
        CommitRecord unknownTime = TestCommits.commit("c".repeat(40), "李同学", "li@example.com", "时间未知",
                null, 1);
        CommitRecord earlier = TestCommits.commit("a".repeat(40), "李同学", "li@example.com", "第一次",
                "2026-11-01T09:00:00+08:00", 1);
        CommitRecord later = TestCommits.commit("b".repeat(40), "李同学", "li@example.com", "第二次",
                "2026-11-02T09:00:00+08:00", 1);

        assertEquals("a".repeat(40), RepositoryLoader.rootCommitHash(List.of(unknownTime, later, earlier)),
                "有时间的最早一条才算根提交");
        assertEquals("a".repeat(40), RepositoryLoader.rootCommitHash(List.of(later, earlier, unknownTime)),
                "顺序换了结论不变");
    }

    @Test
    void rootCommitHashTakesTheOlderEntryWhenTimestampsTie() {
        // 同秒提交时排序比较返回 0，List.sort 保持 git log 的顺序（新到旧），
        // 所以列表靠后的那条才是更早的；旧实现的 max 会保留靠前的（较新的）那条
        CommitRecord newerEntry = TestCommits.commit("b".repeat(40), "李同学", "li@example.com", "后写的一条",
                "2026-11-01T09:00:00+08:00", 1);
        CommitRecord olderEntry = TestCommits.commit("a".repeat(40), "李同学", "li@example.com", "先写的一条",
                "2026-11-01T09:00:00+08:00", 1);

        // 参数按 git log 的顺序（新到旧）传入
        assertEquals("a".repeat(40), RepositoryLoader.rootCommitHash(List.of(newerEntry, olderEntry)));
    }

    @Test
    void rootCommitHashPrefersRealRootsOverTheFallback() {
        // 有真正的根提交时不能被"最早的普通提交"顶掉：根提交本身最早才可能重合
        CommitRecord root = TestCommits.commit("a".repeat(40), "李同学", "li@example.com", "根", 
                "2026-11-01T09:00:00+08:00", 0);
        CommitRecord child = TestCommits.commit("b".repeat(40), "李同学", "li@example.com", "子", 
                "2026-10-01T09:00:00+08:00", 1);

        assertEquals("a".repeat(40), RepositoryLoader.rootCommitHash(List.of(child, root)),
                "只在一棵树里，根提交的父数仍以无父提交为准");
    }

    @Test
    void rootCommitHashDoesNotDependOnTheCallersOrder() {
        // #31 三轮复审：earliest 依赖"靠后即更早"，这个前提原来只写在注释里，签名看不出来。
        // 现在 rootCommitHash 自己排序，乱序传入（含多个根提交）也要给出同一个答案。
        CommitRecord oldestRoot = TestCommits.commit("a".repeat(40), "李同学", "li@example.com", "最早的根",
                "2026-11-01T09:00:00+08:00", 0);
        CommitRecord laterRoot = TestCommits.commit("b".repeat(40), "李同学", "li@example.com", "后来的根",
                "2026-11-03T09:00:00+08:00", 0);
        CommitRecord child = TestCommits.commit("c".repeat(40), "李同学", "li@example.com", "普通提交",
                "2026-11-05T09:00:00+08:00", 1);
        String expected = "a".repeat(40);

        // git log 的新到旧顺序
        assertEquals(expected, RepositoryLoader.rootCommitHash(List.of(child, laterRoot, oldestRoot)));
        // 随便打乱：最早的根提交仍然只能是最早的那条
        assertEquals(expected, RepositoryLoader.rootCommitHash(List.of(oldestRoot, child, laterRoot)));
        assertEquals(expected, RepositoryLoader.rootCommitHash(List.of(laterRoot, oldestRoot, child)));
        // 时间未知的提交混进来也不能把结果顶掉
        CommitRecord unknownTime = TestCommits.commit("d".repeat(40), "李同学", "li@example.com", "时间未知",
                null, 0);
        assertEquals(expected, RepositoryLoader.rootCommitHash(List.of(unknownTime, laterRoot, oldestRoot)));
    }

    private static List<String> hashes(List<CommitRecord> commits) {
        return commits.stream().map(CommitRecord::hash).toList();
    }

    /** 相对路径 → 大小、修改时间、内容摘要，覆盖 .git 在内的全部文件；运行中的 app.lock 在 Windows 上持有强制锁，只校验元数据。 */
    private static Map<String, String> snapshot(Path root) {
        Map<String, String> files = new TreeMap<>();
        try (Stream<Path> paths = Files.walk(root)) {
            paths.filter(Files::isRegularFile).forEach(file -> {
                try {
                    String metadata = Files.size(file) + " " + Files.getLastModifiedTime(file).toMillis();
                    String digest = file.getFileName().toString().equals("app.lock")
                            ? "<locked>"
                            : sha256(Files.readAllBytes(file));
                    files.put(root.relativize(file).toString(), metadata + " " + digest);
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
