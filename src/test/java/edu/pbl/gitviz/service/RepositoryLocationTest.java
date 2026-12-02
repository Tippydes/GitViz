package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.ActiveTab;
import edu.pbl.gitviz.model.RepositoryRecord;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 重新定位时的"是不是同一个仓库"判定（§2.2.1 ④）。
 *
 * <p>这段判定原来埋在 {@code MainWindow} 里，无法脱离界面测试；下沉到服务层后，
 * issue #6 要求的"指向另一个仓库时出现确认"才测得到（PR #30 三轮审查）。
 */
class RepositoryLocationTest {

    private static final OffsetDateTime OPENED = OffsetDateTime.parse("2026-11-30T09:00:00+08:00");

    @Test
    void theSameRootCommitMeansTheSameRepository() {
        RepositoryLocation location = new RepositoryLocation(Path.of("new"), "a".repeat(40), 3);

        assertTrue(location.matchesRecord(record("a".repeat(40), 3)));
    }

    @Test
    void aDifferentRootCommitIsNotTheSameRepository() {
        RepositoryLocation location = new RepositoryLocation(Path.of("new"), "b".repeat(40), 3);

        assertFalse(location.matchesRecord(record("a".repeat(40), 3)), "根提交不同：要请用户确认");
    }

    @Test
    void twoEmptyRepositoriesCannotBeIdentifiedByTheirHistory() {
        // 空仓库没有根提交可比：不能让一条空仓库记录悄悄指到另一个空仓库，书签和方案会跟着搬过去
        RepositoryLocation location = new RepositoryLocation(Path.of("new"), null, 0);

        assertFalse(location.matchesRecord(record(null, 0)));
    }

    @Test
    void aRecordWithCommitsDoesNotMatchAnEmptyLocation() {
        RepositoryLocation location = new RepositoryLocation(Path.of("new"), null, 0);

        assertFalse(location.matchesRecord(record("a".repeat(40), 3)));
    }

    @Test
    void anEmptyRecordDoesNotMatchALocationWithCommits() {
        RepositoryLocation location = new RepositoryLocation(Path.of("new"), "a".repeat(40), 3);

        assertFalse(location.matchesRecord(record(null, 0)));
    }

    private static RepositoryRecord record(String rootCommitHash, int commitCount) {
        // 绝对路径：记录会校验 path，写死 "D:\..." 在 Linux 上不是绝对路径
        Path path = Path.of("").toAbsolutePath().resolve("pbl").resolve("仓库");
        return new RepositoryRecord(UUID.randomUUID().toString(), path.toString(), "仓库", rootCommitHash,
                OPENED, OPENED, 1, commitCount, false, false, ActiveTab.HISTORY, null);
    }
}
