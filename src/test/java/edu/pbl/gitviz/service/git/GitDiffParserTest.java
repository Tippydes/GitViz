package edu.pbl.gitviz.service.git;

import edu.pbl.gitviz.model.ChangeType;
import edu.pbl.gitviz.model.DiffLine;
import edu.pbl.gitviz.model.DiffLine.Kind;
import edu.pbl.gitviz.model.FileChange;
import edu.pbl.gitviz.model.FileDiff;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitDiffParserTest {

    @Test
    void parsesHunkHeadersAndComputesOldAndNewLineNumbers() {
        FileChange change = new FileChange("src/App.java", null, ChangeType.M, 2, 1, false);
        String raw = """
                diff --git a/src/App.java b/src/App.java
                index 1111111..2222222 100644
                --- a/src/App.java
                +++ b/src/App.java
                @@ -10,4 +10,5 @@ class App {
                     int a = 1;
                -    int b = 2;
                +    int b = 20;
                +    int c = 30;
                     return;
                @@ -30 +31,2 @@ class App {
                 // 结尾
                +    // 新增行
                """;

        FileDiff diff = GitDiffParser.parse(change, raw);

        assertFalse(diff.binary());
        assertEquals(List.of(
                new DiffLine(Kind.HUNK_HEADER, null, null, "@@ -10,4 +10,5 @@ class App {"),
                new DiffLine(Kind.CONTEXT, 10, 10, "    int a = 1;"),
                new DiffLine(Kind.DELETION, 11, null, "    int b = 2;"),
                new DiffLine(Kind.ADDITION, null, 11, "    int b = 20;"),
                new DiffLine(Kind.ADDITION, null, 12, "    int c = 30;"),
                new DiffLine(Kind.CONTEXT, 12, 13, "    return;"),
                new DiffLine(Kind.HUNK_HEADER, null, null, "@@ -30 +31,2 @@ class App {"),
                new DiffLine(Kind.CONTEXT, 30, 31, "// 结尾"),
                new DiffLine(Kind.ADDITION, null, 32, "    // 新增行")
        ), diff.lines());
    }

    @Test
    void handlesAddedDeletedAndNoNewlineAtEndOfFileWithoutShiftingLineNumbers() {
        FileChange added = new FileChange("new.txt", null, ChangeType.A, 2, 0, false);
        String addRaw = """
                diff --git a/new.txt b/new.txt
                new file mode 100644
                index 0000000..1234567
                --- /dev/null
                +++ b/new.txt
                @@ -0,0 +1,2 @@
                +++prefix
                +second line\r
                \\ No newline at end of file
                """;

        FileDiff addDiff = GitDiffParser.parse(added, addRaw);

        assertEquals(List.of(
                new DiffLine(Kind.HUNK_HEADER, null, null, "@@ -0,0 +1,2 @@"),
                new DiffLine(Kind.ADDITION, null, 1, "++prefix"),
                new DiffLine(Kind.ADDITION, null, 2, "second line"),
                new DiffLine(Kind.NOTE, null, null, "\\ No newline at end of file")
        ), addDiff.lines());

        FileChange deleted = new FileChange("old.txt", null, ChangeType.D, 0, 1, false);
        String delRaw = """
                diff --git a/old.txt b/old.txt
                deleted file mode 100644
                index 1234567..0000000
                --- a/old.txt
                +++ /dev/null
                @@ -1 +0,0 @@
                ---minus
                """;

        FileDiff delDiff = GitDiffParser.parse(deleted, delRaw);

        assertEquals(List.of(
                new DiffLine(Kind.HUNK_HEADER, null, null, "@@ -1 +0,0 @@"),
                new DiffLine(Kind.DELETION, 1, null, "--minus")
        ), delDiff.lines());
    }

    @Test
    void handlesPureRenameEmptyFilesCopyAndTypeChangeWithoutHunks() {
        FileChange pureRename = new FileChange("docs/README.md", "README.md", ChangeType.R, 0, 0, false);
        String renameRaw = """
                diff --git a/README.md b/docs/README.md
                similarity index 100%
                rename from README.md
                rename to docs/README.md
                """;

        FileDiff renameDiff = GitDiffParser.parse(pureRename, renameRaw);
        assertFalse(renameDiff.binary());
        assertTrue(renameDiff.lines().isEmpty());
        assertEquals("文件仅重命名，内容未改动", renameDiff.emptyNotice());

        FileChange emptyAdd = new FileChange("empty.txt", null, ChangeType.A, 0, 0, false);
        FileDiff emptyAddDiff = GitDiffParser.parse(emptyAdd, """
                diff --git a/empty.txt b/empty.txt
                new file mode 100644
                index 0000000..e69de29
                """);
        assertEquals("新建空文件", emptyAddDiff.emptyNotice());

        FileChange typeChange = new FileChange("link.txt", null, ChangeType.T, 0, 0, false);
        FileDiff typeDiff = GitDiffParser.parse(typeChange, "");
        assertEquals("文件类型发生变化，无文本差异", typeDiff.emptyNotice());

        FileChange copy = new FileChange("copy.txt", "orig.txt", ChangeType.C, 0, 0, false);
        FileDiff copyDiff = GitDiffParser.parse(copy, """
                diff --git a/orig.txt b/copy.txt
                similarity index 100%
                copy from orig.txt
                copy to copy.txt
                """);
        assertEquals("文件复制，内容未改动", copyDiff.emptyNotice());
    }

    @Test
    void detectsBinaryDiffAndNeverReturnsTextLines() {
        FileChange markedBinary = new FileChange("logo.png", null, ChangeType.A, 0, 0, true);
        FileDiff fromFlag = GitDiffParser.parse(markedBinary, "diff --git a/logo.png b/logo.png\n+fake text\n");
        assertTrue(fromFlag.binary());
        assertTrue(fromFlag.lines().isEmpty());

        FileChange detectedBinary = new FileChange("data.bin", null, ChangeType.M, 0, 0, false);
        FileDiff fromGitOutput = GitDiffParser.parse(detectedBinary, """
                diff --git a/data.bin b/data.bin
                index 1111111..2222222 100644
                Binary files a/data.bin and b/data.bin differ
                """);
        assertTrue(fromGitOutput.binary());
        assertTrue(fromGitOutput.lines().isEmpty());
        assertNull(fromGitOutput.emptyNotice());
    }

    @Test
    void selectsTargetSectionWhenMultipleDiffSectionsAreReturnedForRenamedPath() {
        FileChange renamed = new FileChange("docs/README.md", "README.md", ChangeType.R, 1, 0, false);
        String raw = """
                diff --git a/README.md b/README.md
                new file mode 100644
                index 0000000..3333333
                --- /dev/null
                +++ b/README.md
                @@ -0,0 +1 @@
                +全新的 README
                diff --git a/README.md b/docs/README.md
                similarity index 80%
                rename from README.md
                rename to docs/README.md
                index 1111111..2222222 100644
                --- a/README.md
                +++ b/docs/README.md
                @@ -1 +1,2 @@
                 原有行
                +移动后新增行
                """;

        FileDiff diff = GitDiffParser.parse(renamed, raw);

        assertEquals(List.of(
                new DiffLine(Kind.HUNK_HEADER, null, null, "@@ -1 +1,2 @@"),
                new DiffLine(Kind.CONTEXT, 1, 1, "原有行"),
                new DiffLine(Kind.ADDITION, null, 2, "移动后新增行")
        ), diff.lines());
    }

    @Test
    void preservesBothSectionsForTypeChangeBetweenRegularFileAndSymlink() {
        FileChange typeChange = new FileChange("link.txt", null, ChangeType.T, 1, 2, false);
        String raw = """
                diff --git a/link.txt b/link.txt
                deleted file mode 100644
                index 1111111..0000000
                --- a/link.txt
                +++ /dev/null
                @@ -1,2 +0,0 @@
                -旧内容 1
                -旧内容 2
                diff --git a/link.txt b/link.txt
                new file mode 120000
                index 0000000..2222222
                --- /dev/null
                +++ b/link.txt
                @@ -0,0 +1 @@
                +target.txt
                """;

        FileDiff diff = GitDiffParser.parse(typeChange, raw);

        assertFalse(diff.binary());
        assertEquals(List.of(
                new DiffLine(Kind.HUNK_HEADER, null, null, "@@ -1,2 +0,0 @@"),
                new DiffLine(Kind.DELETION, 1, null, "旧内容 1"),
                new DiffLine(Kind.DELETION, 2, null, "旧内容 2"),
                new DiffLine(Kind.HUNK_HEADER, null, null, "@@ -0,0 +1 @@"),
                new DiffLine(Kind.ADDITION, null, 1, "target.txt")
        ), diff.lines());
    }

    @Test
    void rejectsUnmatchedSingleSectionForRenamedFile() {
        FileChange asciiToChinese = new FileChange("说明.md", "README.md", ChangeType.R, 1, 0, false);
        String onlyAsciiDeleted = """
                diff --git a/README.md b/README.md
                deleted file mode 100644
                index 1111111..0000000
                --- a/README.md
                +++ /dev/null
                @@ -1 +0,0 @@
                -hello
                """;
        assertFalse(GitDiffParser.hasTargetSection(asciiToChinese, onlyAsciiDeleted));

        FileChange chineseToAscii = new FileChange("README.md", "说明.md", ChangeType.R, 1, 0, false);
        String onlyAsciiAdded = """
                diff --git a/README.md b/README.md
                new file mode 100644
                index 0000000..2222222
                --- /dev/null
                +++ b/README.md
                @@ -0,0 +1 @@
                +hello
                """;
        assertFalse(GitDiffParser.hasTargetSection(chineseToAscii, onlyAsciiAdded));
    }
}
