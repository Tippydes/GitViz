package edu.pbl.gitviz.service.git;

import edu.pbl.gitviz.testutil.FakeGit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitEnvironmentTest {

    @TempDir
    Path temp;

    @Test
    void detectsTheGitOnThePath() throws GitException {
        GitEnvironment environment = new GitService().environment();

        assertEquals("git", environment.executable());
        assertTrue(environment.isSupported(), "开发机和 CI 上的 Git 应当满足 2.31 的要求，实际是 " + environment.version());
        assertTrue(environment.version().major() >= 2);
    }

    @Test
    void detectsAVersionThatIsTooOld() throws GitException {
        Path fake = FakeGit.version(temp, "git version 2.29.4.windows.1");
        GitService git = new GitService(new GitRunner(fake.toString(), Duration.ofSeconds(10), Map.of()));

        GitEnvironment environment = git.environment();

        assertEquals(new GitVersion(2, 29, 4), environment.version());
        assertFalse(environment.isSupported());
    }

    @Test
    void theMinimumSupportedVersionIsAccepted() throws GitException {
        Path fake = FakeGit.version(temp, "git version 2.31.0");
        GitService git = new GitService(new GitRunner(fake.toString(), Duration.ofSeconds(10), Map.of()));

        assertTrue(git.environment().isSupported());
    }

    @Test
    void aMissingExecutableIsAStartFailure() {
        GitService git = new GitService(new GitRunner(temp.resolve("no-such-git.exe").toString(),
                Duration.ofSeconds(10), Map.of()));

        GitException error = assertThrows(GitException.class, git::environment);

        assertEquals(GitException.Kind.START_FAILED, error.kind());
    }

    @Test
    void unreadableVersionOutputIsReported() {
        Path fake = FakeGit.version(temp, "this is not a version");
        GitService git = new GitService(new GitRunner(fake.toString(), Duration.ofSeconds(10), Map.of()));

        GitException error = assertThrows(GitException.class, git::environment);

        assertEquals(GitException.Kind.OUTPUT_UNREADABLE, error.kind());
    }
}
