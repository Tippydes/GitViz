package edu.pbl.gitviz.service;

import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitRunner;
import edu.pbl.gitviz.service.git.GitService;
import edu.pbl.gitviz.testutil.FakeGit;
import edu.pbl.gitviz.testutil.TestRepo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 取消（T06、§2.3.2"取消"）：终止正在运行的 git 子进程，不留下半成品。
 *
 * <p>用会一直写心跳文件的假 git 验证子进程真的结束了——只看"取消后很快返回"不够，
 * 进程没被结束也能等到超时再返回。
 */
class RepositoryLoaderCancelTest {

    @TempDir
    Path temp;

    private TestDataDirectory data;

    @BeforeEach
    void openDataDirectory() {
        data = TestDataDirectory.create(temp.resolve("data"));
    }

    @AfterEach
    void closeDataDirectory() {
        data.close();
    }

    @Test
    void cancellingStopsTheRunningGitProcessAndReportsACancellation() throws Exception {
        Path repoDir = Files.createDirectories(temp.resolve("repo"));
        Path heartbeat = temp.resolve("heartbeat.txt");
        Path fakeGit = FakeGit.versionThenBeats(temp, heartbeat.getFileName().toString());
        RepositoryLoader loader = data.registry().newLoader(
                new GitService(new GitRunner(fakeGit.toString(), Duration.ofMinutes(5), Map.of())));
        CancellationToken token = new CancellationToken();

        CompletableFuture<Throwable> outcome = new CompletableFuture<>();
        Thread worker = new Thread(() -> {
            try {
                loader.load(repoDir, token, LoadListener.NONE);
                outcome.complete(null);
            } catch (Throwable error) {
                outcome.complete(error);
            }
        }, "cancel-test-load");
        worker.setDaemon(true);
        worker.start();
        awaitHeartbeat(heartbeat);

        long start = System.nanoTime();
        token.cancel();
        Throwable error = outcome.get(10, TimeUnit.SECONDS);
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        assertNotNull(error, "取消后 load 应当以失败结束");
        assertTrue(error instanceof OpenFailure, "取消应当以 OpenFailure 结束，实际：" + error);
        assertTrue(((OpenFailure) error).isCancellation(), "取消不应被当成 P9 的错误");
        assertTrue(elapsed.compareTo(Duration.ofSeconds(5)) < 0,
                "取消后应立即返回，不必等 git 自己结束；实际用时 " + elapsed);

        // 被结束的进程不会再写心跳
        Thread.sleep(500);
        long settled = Files.size(heartbeat);
        Thread.sleep(2000);
        assertEquals(settled, Files.size(heartbeat), "取消后假 git 仍在写心跳，说明子进程没有被结束");

        assertTrue(data.registry().records().isEmpty(), "取消不写仓库记录");
        assertFalse(Files.exists(data.repositoriesFile()), "取消不写 repositories.json");
    }

    @Test
    void cancellingBeforeTheFirstStepEndsAsACancellationWithoutWritingAnything() throws Exception {
        TestRepo repo = TestRepo.init(temp);
        repo.write("a.txt", "1\n").commit("初始化");
        RepositoryLoader loader = data.registry().newLoader(repo.gitService());
        CancellationToken token = new CancellationToken();
        // 第一步就是 git --version：取消标志先于任何命令设置，validate 阶段也必须能感知（§2.2.6(a)）
        token.cancel();

        OpenFailure failure = assertThrows(OpenFailure.class,
                () -> loader.load(repo.root(), token, LoadListener.NONE));

        assertTrue(failure.isCancellation(), "第一步之前的取消也应当是取消，而不是 P9 的错误");
        assertTrue(data.registry().records().isEmpty(), "取消不写仓库记录");
        assertFalse(Files.exists(data.repositoriesFile()), "取消不写 repositories.json");
    }

    /** 等假 git 真的开始干活：在此之前取消，测的就不是"运行中的子进程"了。 */
    private static void awaitHeartbeat(Path heartbeat) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            try {
                if (Files.size(heartbeat) > 0) {
                    return;
                }
            } catch (IOException ignored) {
                // 文件还没创建
            }
            Thread.sleep(50);
        }
        fail("假 git 一直没开始写心跳，测试环境有问题");
    }
}
