package edu.pbl.gitviz.model;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 记录本身的不变量与三个“只改一处”的副本方法：置顶、重命名、重新定位（§2.2.1 ④、§3.4.3 表 11）。
 */
class RepositoryRecordTest {

    private static final String REPO_ID = "3f2504e0-4f89-41d3-9a0c-0305e82c3301";
    private static final String ROOT_HASH = "a".repeat(40);
    private static final OffsetDateTime FIRST = OffsetDateTime.parse("2026-10-01T09:00:00+08:00");
    private static final OffsetDateTime LAST = OffsetDateTime.parse("2026-11-30T09:00:00+08:00");

    @Test
    void pinningChangesNothingButTheFlag() {
        RepositoryRecord record = record("我的仓库", false);

        RepositoryRecord pinned = record.withPinned(true);

        assertTrue(pinned.pinned());
        assertEquals(record.repoId(), pinned.repoId());
        assertEquals(record.path(), pinned.path());
        assertEquals(record.displayName(), pinned.displayName());
        assertEquals(record.rootCommitHash(), pinned.rootCommitHash());
        assertEquals(record.lastOpenedAt(), pinned.lastOpenedAt());
        assertEquals(record.openCount(), pinned.openCount());
        assertFalse(pinned.archived());
    }

    @Test
    void renamingTrimsSurroundingSpacesAndKeepsTheFolderUntouched() {
        RepositoryRecord record = record("我的仓库", false);

        RepositoryRecord renamed = record.withDisplayName("  PBL 第 9 组  ");

        assertEquals("PBL 第 9 组", renamed.displayName());
        assertEquals(record.path(), renamed.path(), "重命名只改显示名称，不影响磁盘上的路径");
        assertEquals(record.repoId(), renamed.repoId());
        assertEquals(record.pinned(), renamed.pinned());
    }

    @Test
    void renamingAcceptsExactlyFiftyCharacters() {
        String fifty = "仓".repeat(RepositoryRecord.MAX_DISPLAY_NAME_LENGTH);

        assertEquals(fifty, record("旧名", false).withDisplayName(fifty).displayName());
    }

    @Test
    void renamingRejectsAnEmptyNameEvenWhenItIsAllSpaces() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> record("旧名", false).withDisplayName("   "));

        assertTrue(error.getMessage().contains("不能为空"));
    }

    @Test
    void renamingRejectsFiftyOneCharacters() {
        String tooLong = "仓".repeat(RepositoryRecord.MAX_DISPLAY_NAME_LENGTH + 1);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> record("旧名", false).withDisplayName(tooLong));

        assertTrue(error.getMessage().contains("50"));
    }

    @Test
    void displayNameProblemIsTheSingleSourceOfTheRenameRules() {
        // 对话框的实时校验与 withDisplayName 的兜底都调这一个方法，改阈值时不会漂移
        assertNull(RepositoryRecord.displayNameProblem("  项目 A  "));
        assertNull(RepositoryRecord.displayNameProblem("仓".repeat(RepositoryRecord.MAX_DISPLAY_NAME_LENGTH)));

        assertTrue(RepositoryRecord.displayNameProblem("   ").contains("不能为空"));
        assertTrue(RepositoryRecord.displayNameProblem(null).contains("不能为空"));
        assertTrue(RepositoryRecord.displayNameProblem(
                "仓".repeat(RepositoryRecord.MAX_DISPLAY_NAME_LENGTH + 1)).contains("50"));
    }

    @Test
    void relocatingOnlyChangesThePathAndRootHash() {
        RepositoryRecord record = record("我的仓库", true);
        Path newRoot = Path.of("").toAbsolutePath().resolve("pbl").resolve("移动后的仓库");

        RepositoryRecord relocated = record.relocatedTo(newRoot, "b".repeat(40), 12);

        assertEquals(newRoot.toString(), relocated.path());
        assertEquals("b".repeat(40), relocated.rootCommitHash());
        assertEquals(record.repoId(), relocated.repoId(), "repoId 不变，书签、方案与缓存才能保留");
        assertEquals(record.displayName(), relocated.displayName());
        assertEquals(record.firstOpenedAt(), relocated.firstOpenedAt());
        assertEquals(record.lastOpenedAt(), relocated.lastOpenedAt());
        assertEquals(record.openCount(), relocated.openCount(), "重新定位不是一次新的打开");
        assertTrue(relocated.pinned());
    }

    @Test
    void relocatingToARepositoryWithCommitsUpdatesTheCommitCountToo() {
        // 空仓库记录（根提交 null、提交数 0）被确认指到有提交的仓库：两个字段必须一起变，
        // 否则会留下"提交数 0 但有根提交"的矛盾，#5 的启动校验会跳过这条记录
        RepositoryRecord empty = new RepositoryRecord(REPO_ID, syntheticPath("空仓库"), "空仓库", null, FIRST, LAST,
                3, 0, false, false, ActiveTab.HISTORY, null);

        RepositoryRecord relocated = empty.relocatedTo(
                Path.of("").toAbsolutePath().resolve("pbl").resolve("有提交"), "c".repeat(40), 7);

        assertEquals(7, relocated.lastCommitCount());
        assertEquals("c".repeat(40), relocated.rootCommitHash());
    }

    @Test
    void anEmptyRepositoryHasNoRootCommit() {
        // 用绝对路径：记录会校验 path，相对路径（哪怕是分段的）也不再接受
        RepositoryRecord empty = RepositoryRecord.firstOpened(UUID.randomUUID(),
                Path.of("").toAbsolutePath().resolve("pbl").resolve("空仓库"), null, 0, FIRST);

        assertNull(empty.rootCommitHash());
        assertEquals(0, empty.lastCommitCount());
        assertEquals("空仓库", empty.displayName(), "默认取文件夹名");
    }

    @Test
    void switchingLastActiveTabChangesOnlyLastActiveTab() {
        RepositoryRecord record = record("我的仓库", true);

        RepositoryRecord stats = record.withLastActiveTab(ActiveTab.STATS);
        RepositoryRecord bookmarks = stats.withLastActiveTab(ActiveTab.BOOKMARKS);

        assertEquals(ActiveTab.STATS, stats.lastActiveTab());
        assertEquals(ActiveTab.BOOKMARKS, bookmarks.lastActiveTab());
        assertEquals(record.repoId(), stats.repoId());
        assertEquals(record.path(), stats.path());
        assertEquals(record.displayName(), stats.displayName());
        assertEquals(record.openCount(), stats.openCount());
        assertEquals(record.lastOpenedAt(), stats.lastOpenedAt());
        assertEquals(record.pinned(), stats.pinned());
    }

    @Test
    void aRelativePathIsRejected() {
        // 界面写入端与加载端用同一条约束（#31）：写进去的记录必须能通过下次启动的加载校验
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> recordWith("pbl\\仓库"));

        assertTrue(error.getMessage().contains("绝对路径"));
    }

    @Test
    void aPathThatIsNotNormalizedIsRejected() {
        String notNormalized = Path.of("").toAbsolutePath().resolve("pbl").resolve("..").resolve("pbl")
                .resolve("仓库").toString();

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> recordWith(notNormalized));

        assertTrue(error.getMessage().contains("规范化"));
    }

    @Test
    void commitCountAndRootCommitMustAgree() {
        // 加载端 decodeRecord 会跳过这两种自相矛盾的记录，构造器不拦的话就会写出下次打不开的文件
        IllegalArgumentException hasCommits = assertThrows(IllegalArgumentException.class,
                () -> new RepositoryRecord(REPO_ID, syntheticPath("仓库"), "仓库", null, FIRST, LAST,
                        1, 3, false, false, ActiveTab.HISTORY, null));
        assertTrue(hasCommits.getMessage().contains("rootCommitHash 不能为空"));

        IllegalArgumentException empty = assertThrows(IllegalArgumentException.class,
                () -> new RepositoryRecord(REPO_ID, syntheticPath("仓库"), "仓库", ROOT_HASH, FIRST, LAST,
                        1, 0, false, false, ActiveTab.HISTORY, null));
        assertTrue(empty.getMessage().contains("必须为 null"));
    }

    @Test
    void aHandCorruptedPathIsStillRepresentable() {
        // 手工改坏的路径（混进 NUL）无法解析，仍允许构造：记录留在列表里，用户还能置顶、改名、重新定位（§3.7）
        RepositoryRecord broken = new RepositoryRecord(REPO_ID, "坏路径\u0000repo", "坏记录", null, FIRST, FIRST,
                1, 0, false, false, ActiveTab.HISTORY, null);

        assertEquals("坏路径\u0000repo", broken.path());
    }

    private static RepositoryRecord recordWith(String path) {
        return new RepositoryRecord(REPO_ID, path, "仓库", ROOT_HASH, FIRST, LAST, 3, 58, false, false,
                ActiveTab.HISTORY, null);
    }

    private static RepositoryRecord record(String name, boolean pinned) {
        return new RepositoryRecord(REPO_ID, syntheticPath(name), name, ROOT_HASH, FIRST, LAST,
                3, 58, pinned, false, ActiveTab.HISTORY, null);
    }

    /** 平台无关的绝对路径：记录校验 path 是绝对路径，不能写死 "D:\..."（在 Linux 上不是绝对路径）。 */
    private static String syntheticPath(String name) {
        return Path.of("").toAbsolutePath().resolve("pbl").resolve(name).toString();
    }
}
