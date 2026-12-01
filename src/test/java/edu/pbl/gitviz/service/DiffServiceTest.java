package edu.pbl.gitviz.service;

import edu.pbl.gitviz.common.Platform;
import edu.pbl.gitviz.model.ChangeType;
import edu.pbl.gitviz.model.DiffOptions;
import edu.pbl.gitviz.model.FileChange;
import edu.pbl.gitviz.model.FileDiff;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitException;
import edu.pbl.gitviz.service.git.GitRunner;
import edu.pbl.gitviz.service.git.GitService;
import edu.pbl.gitviz.testutil.FakeGit;
import edu.pbl.gitviz.testutil.TestRepo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiffServiceTest {

    @TempDir
    Path temp;

    @Test
    void cachesCommitBodyInMemoryAndEvictsLeastRecentlyUsedEntries() throws GitException, IOException {
        Path counterFile = temp.resolve("git-calls.log");
        Path fakeGit = FakeGit.countingOutput(temp, "git-calls.log", "来自提交说明的正文\n");
        GitService git = new GitService(new GitRunner(fakeGit.toString(), Duration.ofSeconds(5), Map.of()));
        DiffService service = new DiffService(git, 2);

        String h1 = "1".repeat(40);
        String h2 = "2".repeat(40);
        String h3 = "3".repeat(40);

        assertEquals("来自提交说明的正文", service.readCommitBody(temp, h1, new CancellationToken()));
        assertEquals(1, callCount(counterFile));

        // 命中缓存：不再启动 git
        assertEquals("来自提交说明的正文", service.readCommitBody(temp, h1, new CancellationToken()));
        assertEquals(1, callCount(counterFile));

        // 插入 h2 后访问 h1，使 h2 成为最久未使用的条目；再插入 h3 时应淘汰 h2 而不是 h1
        service.readCommitBody(temp, h2, new CancellationToken());
        assertEquals(2, callCount(counterFile));
        service.readCommitBody(temp, h1, new CancellationToken());
        assertEquals(2, callCount(counterFile));
        service.readCommitBody(temp, h3, new CancellationToken());
        assertEquals(3, callCount(counterFile));

        // h1 仍在缓存中；h2 已被淘汰，再次读取会重新调用 git
        service.readCommitBody(temp, h1, new CancellationToken());
        assertEquals(3, callCount(counterFile));
        service.readCommitBody(temp, h2, new CancellationToken());
        assertEquals(4, callCount(counterFile));
    }

    @Test
    void skipsGitForBinaryFilesAndReadsTextDiffThroughGitService() throws GitException {
        GitService unreachableGit = new GitService(
                new GitRunner(temp.resolve("no-such-git").toString(), Duration.ofSeconds(5), Map.of()));
        DiffService service = new DiffService(unreachableGit);
        FileChange binary = new FileChange("assets/logo.png", null, ChangeType.A, 0, 0, true);

        FileDiff binaryDiff = service.readFileDiff(temp, "1".repeat(40), binary, new CancellationToken());

        assertTrue(binaryDiff.binary());
        assertTrue(binaryDiff.lines().isEmpty());

        TestRepo repo = TestRepo.init(temp);
        String hash = repo.write("hello.txt", "第一行\n").commit("初始化");
        FileChange textChange = repo.gitService().readLog(repo.root()).get(0).fileChanges().get(0);
        FileDiff textDiff = new DiffService(repo.gitService()).readFileDiff(
                repo.root(), hash, textChange, new CancellationToken());

        assertEquals(2, textDiff.lines().size());
        assertEquals("第一行", textDiff.lines().get(1).text());
    }

    @Test
    void cachesCommitBodyWhenFakeGitLivesInNonAsciiDirectory() throws GitException, IOException {
        Path chineseDir = Files.createDirectories(temp.resolve("中文目录"));
        Path counterFile = chineseDir.resolve("git-calls.log");
        Path fakeGit = FakeGit.countingOutput(chineseDir, "git-calls.log", "来自中文目录的正文\n");

        // 所有平台都验证：在非 ASCII 目录下生成假 git 脚本不会因 US_ASCII 编码绝对路径失败
        String scriptText = Files.readString(fakeGit, StandardCharsets.US_ASCII);
        assertFalse(scriptText.contains("中文目录"));
        assertEquals("来自中文目录的正文\n",
                Files.readString(chineseDir.resolve("fake-git-stdout.txt"), StandardCharsets.UTF_8));

        // Linux JDK 17 在 -Dfile.encoding=GBK 下会用 GBK 编码 ProcessBuilder 的可执行路径，
        // 导致 execve 找不到 UTF-8 文件系统上的中文目录（见 TestRepo 类注释）；
        // Windows（CreateProcessW）与 JDK 18+（sun.jnu.encoding）可实际启动位于非 ASCII 目录的脚本。
        if (Platform.isWindows() || Runtime.version().feature() >= 18) {
            GitService git = new GitService(new GitRunner(fakeGit.toString(), Duration.ofSeconds(5), Map.of()));
            DiffService service = new DiffService(git);

            String hash = "4".repeat(40);
            assertEquals("来自中文目录的正文", service.readCommitBody(chineseDir, hash, new CancellationToken()));
            assertEquals(1, callCount(counterFile));
            assertEquals("来自中文目录的正文", service.readCommitBody(chineseDir, hash, new CancellationToken()));
            assertEquals(1, callCount(counterFile));
        }
    }

    @Test
    void rejectsNonPositiveCacheCapacity() {
        assertThrows(IllegalArgumentException.class, () -> new DiffService(new GitService(), 0));
        assertThrows(IllegalArgumentException.class, () -> new DiffService(new GitService(), 100, 0));
    }

    @Test
    void diffCacheKeysIncludeOptionsSoSwitchingOptionsReadsAgain() throws GitException, IOException {
        Path counterFile = temp.resolve("diff-calls.log");
        Path fakeGit = FakeGit.countingOutput(temp, "diff-calls.log", "# 不是真正的补丁\n");
        DiffService service = new DiffService(
                new GitService(new GitRunner(fakeGit.toString(), Duration.ofSeconds(5), Map.of())));
        String hash = "5".repeat(40);
        FileChange change = new FileChange("src/App.java", null, ChangeType.M, 1, 1, false);

        service.readFileDiff(temp, hash, change, DiffOptions.DEFAULTS, new CancellationToken());
        assertEquals(1, callCount(counterFile));

        // 同样的提交、文件、选项：命中缓存，不再启动 git
        service.readFileDiff(temp, hash, change, DiffOptions.DEFAULTS, new CancellationToken());
        assertEquals(1, callCount(counterFile));

        // 只改选项就是另一个键
        service.readFileDiff(temp, hash, change, new DiffOptions(true, 3), new CancellationToken());
        assertEquals(2, callCount(counterFile));
        service.readFileDiff(temp, hash, change, new DiffOptions(false, 5), new CancellationToken());
        assertEquals(3, callCount(counterFile));

        // 换回默认选项仍然命中最早那一份
        service.readFileDiff(temp, hash, change, DiffOptions.DEFAULTS, new CancellationToken());
        assertEquals(3, callCount(counterFile));
    }

    @Test
    void diffCacheKeepsTwentyEntriesAndEvictsTheLeastRecentlyUsed() throws GitException, IOException {
        Path counterFile = temp.resolve("diff-calls.log");
        Path fakeGit = FakeGit.countingOutput(temp, "diff-calls.log", "# 不是真正的补丁\n");
        DiffService service = new DiffService(
                new GitService(new GitRunner(fakeGit.toString(), Duration.ofSeconds(5), Map.of())),
                DiffService.DEFAULT_BODY_CACHE_CAPACITY);
        String hash = "6".repeat(40);
        List<FileChange> changes = manyChanges(21);

        for (FileChange change : changes) {
            service.readFileDiff(temp, hash, change, DiffOptions.DEFAULTS, new CancellationToken());
        }
        assertEquals(21, callCount(counterFile));

        // 第 1 份是最久未用的，已被第 21 份挤出；再读要重新调用 git
        service.readFileDiff(temp, hash, changes.get(0), DiffOptions.DEFAULTS, new CancellationToken());
        assertEquals(22, callCount(counterFile));

        // 第 20 份还在缓存里
        service.readFileDiff(temp, hash, changes.get(19), DiffOptions.DEFAULTS, new CancellationToken());
        assertEquals(22, callCount(counterFile));
    }

    @Test
    void diffCacheEvictsTheEntryWhoseLastUseIsOldest() throws GitException, IOException {
        Path counterFile = temp.resolve("diff-calls.log");
        Path fakeGit = FakeGit.countingOutput(temp, "diff-calls.log", "# 不是真正的补丁\n");
        DiffService service = new DiffService(
                new GitService(new GitRunner(fakeGit.toString(), Duration.ofSeconds(5), Map.of())), 100, 2);
        String hash = "7".repeat(40);
        FileChange a = new FileChange("a.txt", null, ChangeType.M, 1, 1, false);
        FileChange b = new FileChange("b.txt", null, ChangeType.M, 1, 1, false);
        FileChange c = new FileChange("c.txt", null, ChangeType.M, 1, 1, false);

        service.readFileDiff(temp, hash, a, DiffOptions.DEFAULTS, new CancellationToken());
        service.readFileDiff(temp, hash, b, DiffOptions.DEFAULTS, new CancellationToken());
        service.readFileDiff(temp, hash, a, DiffOptions.DEFAULTS, new CancellationToken()); // a 变成最近使用
        assertEquals(2, callCount(counterFile));

        service.readFileDiff(temp, hash, c, DiffOptions.DEFAULTS, new CancellationToken()); // 挤掉 b 而不是 a
        assertEquals(3, callCount(counterFile));

        service.readFileDiff(temp, hash, a, DiffOptions.DEFAULTS, new CancellationToken());
        assertEquals(3, callCount(counterFile));

        service.readFileDiff(temp, hash, b, DiffOptions.DEFAULTS, new CancellationToken());
        assertEquals(4, callCount(counterFile));
    }

    @Test
    void binaryFilesDoNotTakeSlotsInTheDiffCache() throws GitException, IOException {
        Path counterFile = temp.resolve("diff-calls.log");
        Path fakeGit = FakeGit.countingOutput(temp, "diff-calls.log", "# 不是真正的补丁\n");
        // 容量设为 1：二进制一旦占位，就会把唯一的文本差异挤出去
        DiffService service = new DiffService(
                new GitService(new GitRunner(fakeGit.toString(), Duration.ofSeconds(5), Map.of())), 100, 1);
        String hash = "8".repeat(40);
        FileChange text = new FileChange("src/App.java", null, ChangeType.M, 1, 1, false);
        FileChange binary = new FileChange("assets/logo.png", null, ChangeType.M, 0, 0, true);

        service.readFileDiff(temp, hash, text, DiffOptions.DEFAULTS, new CancellationToken());
        assertEquals(1, callCount(counterFile));

        // 二进制直接返回标记：不启动 git，也不写入缓存
        assertTrue(service.readFileDiff(temp, hash, binary, DiffOptions.DEFAULTS, new CancellationToken()).binary());
        assertEquals(1, callCount(counterFile));

        // 文本差异仍在缓存里，没有被二进制挤掉
        service.readFileDiff(temp, hash, text, DiffOptions.DEFAULTS, new CancellationToken());
        assertEquals(1, callCount(counterFile));
    }

    @Test
    void binaryReadHonoursCancellationLikeGitService() throws GitException {
        GitService unreachableGit = new GitService(
                new GitRunner(temp.resolve("no-such-git").toString(), Duration.ofSeconds(5), Map.of()));
        DiffService service = new DiffService(unreachableGit);
        FileChange binary = new FileChange("assets/logo.png", null, ChangeType.A, 0, 0, true);
        CancellationToken token = new CancellationToken();
        token.cancel();

        // 与 GitService.readFileDiff 的二进制分支保持一致：已取消的请求抛 CANCELLED，
        // 而不是返回一个不会被使用的结果（LoadSlot 会忽略 CANCELLED，界面上仍是静默丢弃）。
        GitException error = assertThrows(GitException.class,
                () -> service.readFileDiff(temp, "9".repeat(40), binary, token));

        assertEquals(GitException.Kind.CANCELLED, error.kind());
    }

    private static List<FileChange> manyChanges(int count) {
        List<FileChange> changes = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            changes.add(new FileChange("file" + i + ".txt", null, ChangeType.M, 1, 1, false));
        }
        return changes;
    }

    private static int callCount(Path counterFile) throws IOException {
        return Files.exists(counterFile) ? Files.readAllLines(counterFile, StandardCharsets.UTF_8).size() : 0;
    }
}
