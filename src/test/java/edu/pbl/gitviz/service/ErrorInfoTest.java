package edu.pbl.gitviz.service;

import edu.pbl.gitviz.service.git.GitException;
import edu.pbl.gitviz.service.git.GitResult;
import edu.pbl.gitviz.service.git.GitVersion;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ErrorInfoTest {

    private static final Path PATH = Path.of("D:\\code\\library-system");

    @Test
    void missingPathOffersReselectingAndClosing() {
        ErrorInfo info = ErrorInfo.missingPath(PATH);

        assertEquals(ErrorType.PATH_MISSING, info.type());
        assertEquals("找不到这个文件夹", info.title());
        assertEquals(List.of(ErrorAction.RESELECT, ErrorAction.CLOSE), info.actions());
        assertTrue(info.message().contains("重新选择"), "说明里要给出下一步操作");
        assertEquals(PATH.toString(), info.pathText());
    }

    @Test
    void aFileIsNotAFolder() {
        ErrorInfo info = ErrorInfo.notDirectory(PATH.resolve("readme.txt"));

        assertEquals(ErrorType.NOT_A_DIRECTORY, info.type());
        assertEquals("请选择文件夹", info.title());
        assertEquals(List.of(ErrorAction.RESELECT, ErrorAction.CLOSE), info.actions());
    }

    @Test
    void anUnparsableInputIsReportedAsAMissingPath() {
        ErrorInfo info = ErrorInfo.invalidPath("D:\\bad\u0000path");

        assertEquals(ErrorType.PATH_MISSING, info.type());
        assertEquals("路径格式不正确", info.title());
        assertTrue(info.message().contains("D:\\bad"), "要把用户输入原样回显，方便检查");
        assertNull(info.technicalDetails(), "没有 git 命令可展示，不显示技术详情");
    }

    @Test
    void aCorruptedRecentRecordAlsoOffersRelocating() {
        // 记录被手工改坏时双击同样要给"重新定位…"（§2.2.6 表 3 第一行）：
        // invalidPath 的类型本来就是 PATH_MISSING，所以这里能补上该操作
        ErrorInfo info = ErrorInfo.invalidPath("坏路径\u0000repo").withRelocateAction();

        assertEquals(List.of(ErrorAction.RESELECT, ErrorAction.RELOCATE, ErrorAction.CLOSE), info.actions());
        assertTrue(info.message().contains("重新定位"));
    }

    @Test
    void missingGitExplainsHowToInstallItAndWhereToChangeIt() {
        ErrorInfo info = ErrorInfo.gitMissing(PATH, null);

        assertEquals(ErrorType.GIT_MISSING, info.type());
        assertEquals("未检测到 Git", info.title());
        assertTrue(info.message().contains("https://git-scm.com/downloads"));
        assertTrue(info.message().contains("PATH"));
        assertTrue(info.message().contains("设置"));
        assertEquals(List.of(ErrorAction.OPEN_SETTINGS, ErrorAction.CLOSE), info.actions());
    }

    @Test
    void anOldGitSaysWhichVersionWasFound() {
        ErrorInfo info = ErrorInfo.gitTooOld(new GitVersion(2, 29, 4), PATH);

        assertEquals(ErrorType.GIT_TOO_OLD, info.type());
        assertTrue(info.message().contains("2.29.4"));
        assertTrue(info.message().contains("2.31"));
        assertEquals(List.of(ErrorAction.OPEN_SETTINGS, ErrorAction.CLOSE), info.actions());
    }

    @Test
    void notARepositoryExplainsThatThereIsNoDotGit() {
        ErrorInfo info = ErrorInfo.notRepository(PATH, null);

        assertEquals(ErrorType.NOT_A_REPOSITORY, info.type());
        assertEquals("所选文件夹不是 Git 仓库", info.title());
        assertTrue(info.message().contains(".git"));
        assertEquals(List.of(ErrorAction.RESELECT, ErrorAction.CLOSE), info.actions());
    }

    @Test
    void untrustedOwnershipShowsTheCommandWithoutRunningIt() {
        ErrorInfo info = ErrorInfo.dubiousOwnership(PATH, null);

        assertEquals(ErrorType.DUBIOUS_OWNERSHIP, info.type());
        assertEquals(List.of(ErrorAction.COPY_COMMAND, ErrorAction.CLOSE), info.actions());
        assertTrue(info.message().contains("safe.directory"));
        assertEquals("git config --global --add safe.directory \"D:/code/library-system\"", info.copyCommandText());
        assertTrue(info.message().contains(info.copyCommandText()), "说明里的命令与复制的内容要一致");
    }

    @Test
    void theCopyCommandUsesForwardSlashesOnWindowsPaths() {
        assertEquals("git config --global --add safe.directory \"D:/a/b\"",
                ErrorInfo.safeDirectoryCommand(Path.of("D:\\a\\b")));
        assertEquals("git config --global --add safe.directory \"/home/me/repo\"",
                ErrorInfo.safeDirectoryCommand(Path.of("/home/me/repo")));
    }

    @Test
    void accessDeniedOnlyOffersClosing() {
        ErrorInfo info = ErrorInfo.accessDenied(PATH, new AccessDeniedException(PATH.toString()));

        assertEquals(ErrorType.ACCESS_DENIED, info.type());
        assertEquals("没有读取该文件夹的权限", info.title());
        assertEquals(List.of(ErrorAction.CLOSE), info.actions());
        assertTrue(info.technicalDetails().contains("AccessDeniedException"));
    }

    @Test
    void aGitPermissionDeniedKeepsTheCommandTheExitCodeAndTheRawOutput() {
        ErrorInfo info = ErrorInfo.from(failedGit("fatal: cannot open '.git/objects': Permission denied"), PATH);

        assertEquals(ErrorType.ACCESS_DENIED, info.type());
        assertEquals(List.of(ErrorAction.CLOSE), info.actions());
        String details = info.technicalDetails();
        assertTrue(details.contains("rev-parse"), "技术详情要保留执行的命令：" + details);
        assertTrue(details.contains("退出码：128"), "技术详情要保留退出码：" + details);
        assertTrue(details.contains("Permission denied"), "技术详情要保留 git 的原始输出：" + details);
    }

    @Test
    void untrustedOwnershipAddsTheRepositoryRootThatGitReports() {
        // 用户选的是子目录。safe.directory 必须写仓库根目录，否则用户复制执行后仍然被拒绝
        ErrorInfo info = ErrorInfo.from(failedGit("""
                fatal: detected dubious ownership in repository at '/data/repo'
                To add an exception for this directory, call:

                \tgit config --global --add safe.directory /data/repo
                """), Path.of("/data/repo/src/main"));

        assertEquals(ErrorType.DUBIOUS_OWNERSHIP, info.type());
        assertEquals("git config --global --add safe.directory \"/data/repo\"", info.copyCommandText());
        assertEquals(Path.of("/data/repo").toString(), info.pathText(), "路径一栏显示命令实际指向的目录");
        assertTrue(info.message().contains(info.copyCommandText()), "说明里的命令与复制的内容要一致");
    }

    @Test
    void aRepositoryPathContainingASingleQuoteIsKeptWhole() {
        // 路径里的 ' 不能把路径截断：显示和 safe.directory 命令都必须指向完整目录
        ErrorInfo info = ErrorInfo.from(failedGit("""
                fatal: detected dubious ownership in repository at '/data/Bob's repo'
                To add an exception for this directory, call:

                \tgit config --global --add safe.directory '/data/Bob's repo'
                """), Path.of("/data/Bob's repo/src/main"));

        assertEquals(ErrorType.DUBIOUS_OWNERSHIP, info.type());
        assertEquals(Path.of("/data/Bob's repo").toString(), info.pathText());
        // 命令用双引号包路径，路径里的单引号不需要转义
        assertEquals(ErrorInfo.safeDirectoryCommand(Path.of("/data/Bob's repo")), info.copyCommandText());
    }

    @Test
    void commandFailureOffersRetryingAndCopyingTheDetails() {
        ErrorInfo info = ErrorInfo.commandFailed(PATH, new IOException("磁盘读取出错"));

        assertEquals(ErrorType.COMMAND_FAILED, info.type());
        assertEquals("读取提交历史失败", info.title());
        assertEquals(List.of(ErrorAction.RETRY, ErrorAction.COPY_DETAILS, ErrorAction.CLOSE), info.actions());
        assertTrue(info.technicalDetails().contains("磁盘读取出错"));
    }

    @Test
    void filesystemExceptionsAreClassified() {
        assertEquals(ErrorType.ACCESS_DENIED, ErrorInfo.from(new AccessDeniedException("x"), PATH).type());
        assertEquals(ErrorType.COMMAND_FAILED, ErrorInfo.from(new IOException("x"), PATH).type());
        assertEquals(ErrorType.COMMAND_FAILED, ErrorInfo.from(new IllegalStateException("x"), PATH).type());
    }

    @Test
    void everyErrorHasATitleAMessageAndAnAction() {
        List<ErrorInfo> all = List.of(
                ErrorInfo.missingPath(PATH),
                ErrorInfo.notDirectory(PATH),
                ErrorInfo.gitMissing(PATH, null),
                ErrorInfo.gitTooOld(new GitVersion(2, 20, 0), PATH),
                ErrorInfo.notRepository(PATH, null),
                ErrorInfo.dubiousOwnership(PATH, null),
                ErrorInfo.accessDenied(PATH, new AccessDeniedException("x")),
                ErrorInfo.commandFailed(PATH, new IOException("x")));

        for (ErrorInfo info : all) {
            assertFalse(info.title().isBlank(), info.type() + " 缺少标题");
            assertTrue(info.message().length() >= 20, info.type() + " 的说明太短，没有讲清楚原因和下一步");
            assertFalse(info.actions().isEmpty(), info.type() + " 没有提供任何操作");
            assertTrue(info.actions().contains(ErrorAction.CLOSE), info.type() + " 必须可以关闭");
        }
    }

    /** 构造一个真实的 GitException：命令以 128 退出，stderr 是指定的文本。 */
    private static GitException failedGit(String stderr) {
        GitResult<String> result = new GitResult<>(List.of("git", "rev-parse", "--show-toplevel"), 128, "", stderr);
        return assertThrows(GitException.class, result::requireSuccess);
    }
}
