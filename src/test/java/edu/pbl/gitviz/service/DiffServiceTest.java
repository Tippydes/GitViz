package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.ChangeType;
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
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiffServiceTest {

    @TempDir
    Path temp;

    @Test
    void cachesCommitBodyInMemoryAndEvictsLeastRecentlyUsedEntries() throws GitException, IOException {
        Path counterFile = temp.resolve("git-calls.log");
        Path fakeGit = createOutputCountingGit(temp, counterFile, "来自提交说明的正文\n");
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
    void rejectsNonPositiveCacheCapacity() {
        assertThrows(IllegalArgumentException.class, () -> new DiffService(new GitService(), 0));
    }

    private static int callCount(Path counterFile) throws IOException {
        return Files.exists(counterFile) ? Files.readAllLines(counterFile, StandardCharsets.UTF_8).size() : 0;
    }

    private static Path createOutputCountingGit(Path dir, Path counterFile, String output) throws IOException {
        if (FakeGit.isWindows()) {
            Path file = dir.resolve("fake-git-count.cmd");
            Path outFile = dir.resolve("fake-git-stdout.txt");
            Files.writeString(outFile, output, StandardCharsets.UTF_8);
            String script = "@echo off\r\n"
                    + "echo call>>\"" + counterFile.toAbsolutePath() + "\"\r\n"
                    + "type \"" + outFile.toAbsolutePath() + "\"\r\n";
            Files.writeString(file, script, StandardCharsets.US_ASCII);
            return file;
        }
        Path file = dir.resolve("fake-git-count.sh");
        Path outFile = dir.resolve("fake-git-stdout.txt");
        Files.writeString(outFile, output, StandardCharsets.UTF_8);
        String script = "#!/bin/sh\n"
                + "echo call >> \"" + counterFile.toAbsolutePath() + "\"\n"
                + "cat \"" + outFile.toAbsolutePath() + "\"\n";
        Files.writeString(file, script, StandardCharsets.UTF_8);
        if (!file.toFile().setExecutable(true)) {
            throw new IOException("无法设为可执行: " + file);
        }
        return file;
    }
}
