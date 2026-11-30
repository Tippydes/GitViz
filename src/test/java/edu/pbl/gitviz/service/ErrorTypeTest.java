package edu.pbl.gitviz.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ErrorTypeTest {

    /** 真实 git 在普通文件夹里执行 rev-parse --show-toplevel 时的输出（git 2.55 实测）。 */
    private static final String NOT_A_REPOSITORY =
            "fatal: not a git repository (or any of the parent directories): .git";

    /** 仓库所有者不是当前用户时 git 的输出（摘自 git 官方提示，不同系统上的用户部分不同）。 */
    private static final String DUBIOUS_OWNERSHIP = """
            fatal: detected dubious ownership in repository at 'D:/code/library-system'
            'D:/code/library-system' is owned by:
            \tBUILTIN/Administrators (S-1-5-32-544)
            but the current user is:
            \tDESKTOP-1/pass (S-1-5-21-1111111111-2222222222-3333333333-1001)
            To add an exception for this directory, call:

            \tgit config --global --add safe.directory D:/code/library-system
            """;

    @Test
    void recognizesAFolderThatIsNotARepository() {
        assertEquals(ErrorType.NOT_A_REPOSITORY, ErrorType.forGitFailure(NOT_A_REPOSITORY));
        assertEquals(ErrorType.NOT_A_REPOSITORY, ErrorType.forGitFailure("Fatal: Not A Git Repository"));
    }

    @Test
    void recognizesUntrustedOwnership() {
        assertEquals(ErrorType.DUBIOUS_OWNERSHIP, ErrorType.forGitFailure(DUBIOUS_OWNERSHIP));
    }

    @Test
    void recognizesPermissionProblems() {
        assertEquals(ErrorType.ACCESS_DENIED,
                ErrorType.forGitFailure("fatal: cannot open 'D:/x/.git/index': Permission denied"));
        assertEquals(ErrorType.ACCESS_DENIED,
                ErrorType.forGitFailure("error: unable to read config: Access is denied."));
    }

    @Test
    void everythingElseIsACommandFailure() {
        assertEquals(ErrorType.COMMAND_FAILED, ErrorType.forGitFailure("fatal: bad object HEAD"));
        assertEquals(ErrorType.COMMAND_FAILED, ErrorType.forGitFailure(""));
        assertEquals(ErrorType.COMMAND_FAILED, ErrorType.forGitFailure(null));
    }

    @Test
    void untrustedOwnershipWinsOverTheWordRepository() {
        // dubious ownership 的输出里也出现 "repository" 和 "git"，不能被误判成"不是 Git 仓库"
        assertEquals(ErrorType.DUBIOUS_OWNERSHIP, ErrorType.forGitFailure(
                "fatal: detected dubious ownership in repository at 'D:/x'\n"
                        + "git config --global --add safe.directory D:/x"));
    }
}
