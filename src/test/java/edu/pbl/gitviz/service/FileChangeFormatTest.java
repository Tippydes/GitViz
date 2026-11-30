package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.ChangeType;
import edu.pbl.gitviz.model.FileChange;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FileChangeFormatTest {

    @Test
    void formatsShortPathWithOnlyLastDirectoryAndFileName() {
        FileChange rootFile = new FileChange("README.md", null, ChangeType.M, 1, 0, false);
        FileChange oneDir = new FileChange("docs/empty-state.png", null, ChangeType.A, 0, 0, true);
        FileChange deepFile = new FileChange(
                "src/main/java/edu/pbl/gitviz/service/GitService.java", null, ChangeType.M, 8, 3, false);

        assertEquals("README.md", FileChangeFormat.shortDisplay(rootFile));
        assertEquals("docs/empty-state.png", FileChangeFormat.shortDisplay(oneDir));
        assertEquals("service/GitService.java", FileChangeFormat.shortDisplay(deepFile));
        assertEquals("src/main/java/edu/pbl/gitviz/service/GitService.java",
                FileChangeFormat.fullTooltip(deepFile));
    }

    @Test
    void formatsRenameAndCopyWithOldAndNewNames() {
        FileChange renamed = new FileChange(
                "src/main/java/edu/pbl/gitviz/ui/CommitTable.java",
                "src/main/java/edu/pbl/gitviz/ui/HistoryTable.java",
                ChangeType.R, 12, 5, false);
        FileChange copied = new FileChange("docs/指南副本.md", "README.md", ChangeType.C, 0, 0, false);

        assertEquals("ui/HistoryTable.java → ui/CommitTable.java", FileChangeFormat.shortDisplay(renamed));
        assertEquals("src/main/java/edu/pbl/gitviz/ui/HistoryTable.java → src/main/java/edu/pbl/gitviz/ui/CommitTable.java",
                FileChangeFormat.fullTooltip(renamed));
        assertEquals("README.md → docs/指南副本.md", FileChangeFormat.shortDisplay(copied));
    }

    @Test
    void filtersByCaseInsensitiveSubstringAgainstCurrentAndOldPaths() {
        FileChange modified = new FileChange("src/service/GitService.java", null, ChangeType.M, 1, 0, false);
        FileChange renamed = new FileChange("docs/NewGuide.md", "legacy/OldReadme.md", ChangeType.R, 0, 0, false);
        FileChange chinese = new FileChange("文档/说明.txt", null, ChangeType.A, 2, 0, false);
        List<FileChange> all = List.of(modified, renamed, chinese);

        assertEquals(all, FileChangeFormat.filter(all, ""));
        assertEquals(all, FileChangeFormat.filter(all, "   "));
        assertEquals(List.of(modified), FileChangeFormat.filter(all, "gitservice"));
        assertEquals(List.of(renamed), FileChangeFormat.filter(all, "oldreadme"));
        assertEquals(List.of(renamed), FileChangeFormat.filter(all, "NEWGUIDE"));
        assertEquals(List.of(chinese), FileChangeFormat.filter(all, "说明"));
    }
}
