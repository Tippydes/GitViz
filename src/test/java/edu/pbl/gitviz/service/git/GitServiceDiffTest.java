package edu.pbl.gitviz.service.git;

import edu.pbl.gitviz.model.ChangeType;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.DiffLine;
import edu.pbl.gitviz.model.DiffLine.Kind;
import edu.pbl.gitviz.model.DiffOptions;
import edu.pbl.gitviz.model.FileChange;
import edu.pbl.gitviz.model.FileDiff;
import edu.pbl.gitviz.testutil.TestRepo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitServiceDiffTest {

    @TempDir
    Path temp;

    @Test
    void readsMultiLineUtf8CommitBodyWithoutRepeatingSubject() throws GitException {
        TestRepo repo = TestRepo.init(temp);
        String hash = repo.write("a.txt", "hello\n")
                .commit("修复空仓库打开时报错的问题\n\n第一段说明：检查 HEAD 是否存在。\n第二段说明：空仓库直接显示空状态。");

        String body = repo.gitService().readCommitBody(repo.root(), hash, new CancellationToken());

        assertEquals("第一段说明：检查 HEAD 是否存在。\n第二段说明：空仓库直接显示空状态。", body);
    }

    @Test
    void returnsEmptyStringWhenCommitHasOnlyASubject() throws GitException {
        TestRepo repo = TestRepo.init(temp);
        String hash = repo.write("a.txt", "hello\n").commit("只有标题的提交");

        String body = repo.gitService().readCommitBody(repo.root(), hash, new CancellationToken());

        assertEquals("", body);
    }

    @Test
    void failsCleanlyForUnknownOrOptionLikeCommitHash() throws GitException {
        TestRepo repo = TestRepo.init(temp);
        repo.write("a.txt", "hello\n").commit("初始化");
        GitService git = repo.gitService();

        assertThrows(IllegalArgumentException.class,
                () -> git.readCommitBody(repo.root(), "--output=evil.txt", new CancellationToken()));
        assertThrows(IllegalArgumentException.class,
                () -> git.readCommitBody(repo.root(), "", new CancellationToken()));

        GitException error = assertThrows(GitException.class,
                () -> git.readCommitBody(repo.root(), "0".repeat(40), new CancellationToken()));
        assertEquals(GitException.Kind.NON_ZERO_EXIT, error.kind());
    }

    @Test
    void cancelsCommitBodyReadBeforeStartingGit() throws GitException {
        TestRepo repo = TestRepo.init(temp);
        String hash = repo.write("a.txt", "hello\n").commit("初始化");
        CancellationToken token = new CancellationToken();
        token.cancel();

        GitException error = assertThrows(GitException.class,
                () -> repo.gitService().readCommitBody(repo.root(), hash, token));
        assertEquals(GitException.Kind.CANCELLED, error.kind());
    }

    @Test
    void personalGitConfigCannotCorruptCommitBody() throws GitException, IOException {
        TestRepo repo = TestRepo.init(temp);
        String hash = repo.write("a.txt", "hello\n").commit("中文标题\n\n中文正文内容。");
        Files.writeString(repo.globalConfig(),
                "[i18n]\n\tlogOutputEncoding = GBK\n[log]\n\tshowSignature = true\n",
                StandardCharsets.UTF_8);

        String body = repo.gitService().readCommitBody(repo.root(), hash, new CancellationToken());

        assertEquals("中文正文内容。", body);
    }

    @Test
    void readsUnifiedDiffForAddedModifiedDeletedRenamedBinaryAndMergeCommits() throws GitException {
        TestRepo repo = TestRepo.init(temp);
        String rootHash = repo.write("docs/说明.txt", "第一行\n第二行\n第三行\n").commit("初始化");
        String modifyHash = repo.write("docs/说明.txt", "第一行\n改后的第二行\n第三行\n第四行\n")
                .writeBytes("img/icon.png", new byte[]{(byte) 0x89, 'P', 'N', 'G', 0, 1, 2})
                .commit("修改文本并添加图片");
        String pureRenameHash = repo.rename("docs/说明.txt", "archive/说明.txt").commit("纯重命名");
        String editRenameHash = repo.rename("archive/说明.txt", "archive/新版说明.txt")
                .write("archive/新版说明.txt", "第一行\n改后的第二行\n第三行\n第四行\n重命名时追加\n")
                .commit("重命名并修改");
        String deleteHash = repo.remove("archive/新版说明.txt").commit("删除文件");

        // 合并提交：与第一父提交比较，不应输出组合差异
        repo.branch("feature").checkout("feature")
                .write("feat.txt", "分支新增 1\n分支新增 2\n")
                .commit("feature 分支");
        repo.checkout("main").write("main.txt", "主干新增\n").commit("主干提交");
        String mergeHash = repo.merge("feature", "Merge branch 'feature'");

        GitService git = repo.gitService();
        Map<String, CommitRecord> byHash = git.readLog(repo.root()).stream()
                .collect(Collectors.toMap(CommitRecord::hash, Function.identity()));

        // 根提交新增
        FileDiff rootDiff = git.readFileDiff(repo.root(), rootHash,
                byHash.get(rootHash).fileChanges().get(0), new CancellationToken());
        assertFalse(rootDiff.binary());
        assertEquals(List.of(
                new DiffLine(Kind.HUNK_HEADER, null, null, "@@ -0,0 +1,3 @@"),
                new DiffLine(Kind.ADDITION, null, 1, "第一行"),
                new DiffLine(Kind.ADDITION, null, 2, "第二行"),
                new DiffLine(Kind.ADDITION, null, 3, "第三行")
        ), rootDiff.lines());

        // 修改 + 二进制
        CommitRecord modCommit = byHash.get(modifyHash);
        FileChange modTextChange = modCommit.fileChanges().stream()
                .filter(c -> c.path().equals("docs/说明.txt")).findFirst().orElseThrow();
        FileDiff modDiff = git.readFileDiff(repo.root(), modifyHash, modTextChange, new CancellationToken());
        assertEquals(List.of(
                new DiffLine(Kind.HUNK_HEADER, null, null, "@@ -1,3 +1,4 @@"),
                new DiffLine(Kind.CONTEXT, 1, 1, "第一行"),
                new DiffLine(Kind.DELETION, 2, null, "第二行"),
                new DiffLine(Kind.ADDITION, null, 2, "改后的第二行"),
                new DiffLine(Kind.CONTEXT, 3, 3, "第三行"),
                new DiffLine(Kind.ADDITION, null, 4, "第四行")
        ), modDiff.lines());

        FileChange binChange = modCommit.fileChanges().stream()
                .filter(c -> c.path().equals("img/icon.png")).findFirst().orElseThrow();
        FileDiff binDiff = git.readFileDiff(repo.root(), modifyHash, binChange, new CancellationToken());
        assertTrue(binDiff.binary());
        assertTrue(binDiff.lines().isEmpty());

        // 纯重命名
        FileDiff pureRenameDiff = git.readFileDiff(repo.root(), pureRenameHash,
                byHash.get(pureRenameHash).fileChanges().get(0), new CancellationToken());
        assertTrue(pureRenameDiff.lines().isEmpty());
        assertEquals("文件仅重命名，内容未改动", pureRenameDiff.emptyNotice());

        // 重命名并修改：只显示改动部分，而不是整个文件新增
        FileDiff editRenameDiff = git.readFileDiff(repo.root(), editRenameHash,
                byHash.get(editRenameHash).fileChanges().get(0), new CancellationToken());
        assertEquals(List.of(
                new DiffLine(Kind.HUNK_HEADER, null, null, "@@ -2,3 +2,4 @@"),
                new DiffLine(Kind.CONTEXT, 2, 2, "改后的第二行"),
                new DiffLine(Kind.CONTEXT, 3, 3, "第三行"),
                new DiffLine(Kind.CONTEXT, 4, 4, "第四行"),
                new DiffLine(Kind.ADDITION, null, 5, "重命名时追加")
        ), editRenameDiff.lines());

        // 删除
        FileDiff delDiff = git.readFileDiff(repo.root(), deleteHash,
                byHash.get(deleteHash).fileChanges().get(0), new CancellationToken());
        assertEquals(Kind.DELETION, delDiff.lines().get(1).kind());
        assertEquals(1, delDiff.lines().get(1).oldLine());

        // 合并提交（相对于第一父提交）
        FileDiff mergeDiff = git.readFileDiff(repo.root(), mergeHash,
                byHash.get(mergeHash).fileChanges().get(0), new CancellationToken());
        assertEquals(List.of(
                new DiffLine(Kind.HUNK_HEADER, null, null, "@@ -0,0 +1,2 @@"),
                new DiffLine(Kind.ADDITION, null, 1, "分支新增 1"),
                new DiffLine(Kind.ADDITION, null, 2, "分支新增 2")
        ), mergeDiff.lines());
    }

    @Test
    void personalDiffConfigCannotAlterFileDiffOutput() throws GitException, IOException {
        TestRepo repo = TestRepo.init(temp);
        String[] base = {"z", "z", "z", "x = 1;", "", "}", "x = 1;", "}", "y", "  return;", "y", "z", "y", "y", "y",
                "x = 1;", "", "", "  return;", "}", "  return;", "z", "{", "}", "", "  return;", "y", "x = 1;", "}", ""};
        String[] changed = {"z", "z", "x = 1;", "", "}", "x = 1;", "}", "{", "y", "  return;", "y", "z", "y", "y", "y",
                "x = 1;", "", "", "  return;", "}", "  return;", "z", "w", "{", "", "  return;", "y", "x = 1;", "}", ""};
        repo.write("sub/中文 文件.txt", String.join("\n", base)).commit("初始化");
        String hash = repo.write("sub/中文 文件.txt", String.join("\n", changed)).commit("改动");

        GitService git = repo.gitService();
        FileChange change = git.readLog(repo.root()).get(0).fileChanges().get(0);
        FileDiff clean = git.readFileDiff(repo.root(), hash, change, new CancellationToken());

        Path attributes = repo.globalConfig().getParent().resolve("attributes");
        Files.writeString(attributes, "*.txt -diff\n", StandardCharsets.UTF_8);
        Files.writeString(repo.globalConfig(),
                "[diff]\n\tnoprefix = true\n\tmnemonicPrefix = true\n\talgorithm = histogram\n"
                        + "\trelative = true\n\tsuppressBlankEmpty = true\n"
                        + "[core]\n\tquotePath = true\n\tattributesFile = "
                        + attributes.toString().replace('\\', '/') + "\n",
                StandardCharsets.UTF_8);

        FileDiff fromSubdir = git.readFileDiff(repo.root().resolve("sub"), hash, change, new CancellationToken());
        assertEquals(clean, fromSubdir);
    }

    @Test
    void cancelsFileDiffReadBeforeStartingGit() throws GitException {
        TestRepo repo = TestRepo.init(temp);
        String hash = repo.write("a.txt", "hello\n").commit("初始化");
        GitService git = repo.gitService();
        FileChange change = git.readLog(repo.root()).get(0).fileChanges().get(0);
        CancellationToken token = new CancellationToken();
        token.cancel();

        GitException error = assertThrows(GitException.class,
                () -> git.readFileDiff(repo.root(), hash, change, token));
        assertEquals(GitException.Kind.CANCELLED, error.kind());
    }

    @Test
    void ignoreWhitespaceOptionHidesIndentationOnlyChanges() throws GitException {
        TestRepo repo = TestRepo.init(temp);
        repo.write("code.txt", "一\n二\n三\n四\n五\n六\n").commit("初始化");
        String hash = repo.write("code.txt", "一\n二\n三\n    四\n五\n六\n").commit("只改第四行的缩进");

        GitService git = repo.gitService();
        FileChange change = git.readLog(repo.root()).get(0).fileChanges().get(0);

        FileDiff plain = git.readFileDiff(repo.root(), hash, change, DiffOptions.DEFAULTS, new CancellationToken());
        assertEquals(1, countOf(plain, Kind.DELETION));
        assertEquals(1, countOf(plain, Kind.ADDITION));

        FileDiff ignoring = git.readFileDiff(repo.root(), hash, change, new DiffOptions(true, 3),
                new CancellationToken());
        assertTrue(ignoring.lines().isEmpty());
        assertEquals("忽略空白后没有文本内容差异", ignoring.emptyNotice());
    }

    @Test
    void contextLinesOptionChangesHowManyUnchangedLinesAreShown() throws GitException {
        TestRepo repo = TestRepo.init(temp);
        repo.write("code.txt", numberedLines(1, 12)).commit("初始化");
        String hash = repo.write("code.txt", numberedLines(1, 12).replace("第6行", "改后的第六行"))
                .commit("只改一行");

        GitService git = repo.gitService();
        FileChange change = git.readLog(repo.root()).get(0).fileChanges().get(0);

        FileDiff withoutContext = git.readFileDiff(repo.root(), hash, change, new DiffOptions(false, 0),
                new CancellationToken());
        assertEquals(0, countOf(withoutContext, Kind.CONTEXT));
        assertEquals(1, countOf(withoutContext, Kind.DELETION));
        assertEquals(1, countOf(withoutContext, Kind.ADDITION));

        FileDiff fiveLines = git.readFileDiff(repo.root(), hash, change, new DiffOptions(false, 5),
                new CancellationToken());
        assertEquals(10, countOf(fiveLines, Kind.CONTEXT));
    }

    @Test
    void flagsFileThatIsNotValidUtf8AndStillShowsItsLines() throws GitException {
        TestRepo repo = TestRepo.init(temp);
        repo.write("readme.txt", "说明\n").commit("初始化");
        byte[] gbk = "这是用 GBK 保存的中文说明\n第二行\n".getBytes(Charset.forName("GBK"));
        String hash = repo.writeBytes("readme.txt", gbk).commit("文件改成 GBK 编码");

        GitService git = repo.gitService();
        FileDiff diff = git.readFileDiff(repo.root(), hash, git.readLog(repo.root()).get(0).fileChanges().get(0),
                DiffOptions.DEFAULTS, new CancellationToken());

        assertTrue(diff.nonUtf8());
        assertFalse(diff.lines().isEmpty());
    }

    @Test
    void doesNotFlagValidUtf8ChineseContent() throws GitException {
        TestRepo repo = TestRepo.init(temp);
        repo.write("readme.txt", "说明\n").commit("初始化");
        String hash = repo.write("readme.txt", "这是用 UTF-8 保存的中文说明\n").commit("改用 UTF-8");

        GitService git = repo.gitService();
        FileDiff diff = git.readFileDiff(repo.root(), hash, git.readLog(repo.root()).get(0).fileChanges().get(0),
                DiffOptions.DEFAULTS, new CancellationToken());

        assertFalse(diff.nonUtf8());
    }

    @Test
    void readsRenameDiffBetweenAsciiAndNonAsciiPathsInBothDirections() throws GitException {
        TestRepo repo = TestRepo.init(temp);
        repo.write("ascii-old.txt", "第一行\n第二行\n第三行\n").commit("初始化");
        String toChineseHash = repo.rename("ascii-old.txt", "中文新名.txt")
                .write("中文新名.txt", "第一行\n第二行\n第三行\n追加中文重命名行\n")
                .commit("ASCII 重命名为中文路径");
        String toAsciiHash = repo.rename("中文新名.txt", "ascii-new.txt")
                .write("ascii-new.txt", "第一行\n第二行\n第三行\n追加中文重命名行\n再改回 ASCII\n")
                .commit("中文路径重命名为 ASCII");

        GitService git = repo.gitService();
        Map<String, CommitRecord> byHash = git.readLog(repo.root()).stream()
                .collect(Collectors.toMap(CommitRecord::hash, Function.identity()));

        FileChange toChineseChange = byHash.get(toChineseHash).fileChanges().get(0);
        assertEquals(ChangeType.R, toChineseChange.changeType());
        FileDiff toChineseDiff = git.readFileDiff(repo.root(), toChineseHash, toChineseChange, new CancellationToken());
        assertEquals(List.of(
                new DiffLine(Kind.HUNK_HEADER, null, null, "@@ -1,3 +1,4 @@"),
                new DiffLine(Kind.CONTEXT, 1, 1, "第一行"),
                new DiffLine(Kind.CONTEXT, 2, 2, "第二行"),
                new DiffLine(Kind.CONTEXT, 3, 3, "第三行"),
                new DiffLine(Kind.ADDITION, null, 4, "追加中文重命名行")
        ), toChineseDiff.lines());

        FileChange toAsciiChange = byHash.get(toAsciiHash).fileChanges().get(0);
        assertEquals(ChangeType.R, toAsciiChange.changeType());
        FileDiff toAsciiDiff = git.readFileDiff(repo.root(), toAsciiHash, toAsciiChange, new CancellationToken());
        assertEquals(List.of(
                new DiffLine(Kind.HUNK_HEADER, null, null, "@@ -2,3 +2,4 @@"),
                new DiffLine(Kind.CONTEXT, 2, 2, "第二行"),
                new DiffLine(Kind.CONTEXT, 3, 3, "第三行"),
                new DiffLine(Kind.CONTEXT, 4, 4, "追加中文重命名行"),
                new DiffLine(Kind.ADDITION, null, 5, "再改回 ASCII")
        ), toAsciiDiff.lines());
    }

    @Test
    void readsEmptyCommitWithNoFileChangesAndStillReadsBody() throws GitException {
        TestRepo repo = TestRepo.init(temp);
        repo.write("init.txt", "hello\n").commit("初始提交");
        String emptyHash = repo.commitEmpty("空提交\n\n仅记录里程碑，无文件变更");

        GitService git = repo.gitService();
        CommitRecord emptyCommit = git.readLog(repo.root()).stream()
                .filter(c -> c.hash().equals(emptyHash))
                .findFirst()
                .orElseThrow();

        assertTrue(emptyCommit.fileChanges().isEmpty());
        assertEquals(0, emptyCommit.filesChanged());
        assertEquals(0, emptyCommit.additions());
        assertEquals(0, emptyCommit.deletions());
        assertEquals("仅记录里程碑，无文件变更", git.readCommitBody(repo.root(), emptyHash, new CancellationToken()));
    }

    private static String numberedLines(int from, int to) {
        StringBuilder text = new StringBuilder();
        for (int i = from; i <= to; i++) {
            text.append("第").append(i).append("行\n");
        }
        return text.toString();
    }

    private static long countOf(FileDiff diff, Kind kind) {
        return diff.lines().stream().filter(line -> line.kind() == kind).count();
    }
}
