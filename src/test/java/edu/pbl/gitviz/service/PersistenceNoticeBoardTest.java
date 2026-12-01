package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.PersistenceNotice;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PersistenceNoticeBoardTest {

    @Test
    void persistentWarningsCannotBeDismissedWhileRecoverableNoticesCan() {
        PersistenceNotice readOnly = PersistenceNotice.readOnlyMode(Path.of("data"), new IOException("只读"));
        PersistenceNotice recovered = PersistenceNotice.recoveredFromBackup("仓库列表", "repositories.json.corrupt-1");

        PersistenceNoticeBoard board = new PersistenceNoticeBoard(List.of(recovered, readOnly));

        assertEquals(2, board.active().size());
        assertEquals(PersistenceNotice.Kind.READ_ONLY_MODE, board.active().get(0).kind(),
                "持续警告应优先展示在前");

        assertFalse(board.dismiss(readOnly), "只读模式等持续警告不可关闭");
        assertTrue(board.dismiss(recovered), "普通恢复提示允许用户手动关闭");
        assertEquals(List.of(readOnly), board.active());
    }

    @Test
    void deduplicatesIdenticalActiveNoticesAndSummarizesStatusBar() {
        PersistenceNoticeBoard board = new PersistenceNoticeBoard(List.of());
        assertTrue(board.statusSummary().isEmpty());

        PersistenceNotice higher = PersistenceNotice.higherSchemaVersion("仓库列表", "repositories.json", 2, 1);
        PersistenceNotice writeFail = PersistenceNotice.writeFailed(new IOException("磁盘满"));
        board.add(writeFail);
        board.add(PersistenceNotice.writeFailed(new IOException("磁盘满")));
        board.add(higher);

        assertEquals(2, board.active().size(), "重复的相同提示不刷屏");
        PersistenceNoticeBoard.StatusBarSummary summary = board.statusSummary().orElseThrow();
        assertTrue(summary.text().contains(higher.summary()));
        assertTrue(summary.text().contains("另有 1 条提醒"));
        assertTrue(summary.hasDismissible());
        assertTrue(summary.hasOpenDataDirectory());
        assertTrue(summary.tooltip().contains("repositories.json"));

        assertTrue(board.dismissAllDismissible());
        assertEquals(List.of(higher), board.active(), "关闭可忽略提示后，高版本只读持续警告仍保留");
        assertFalse(board.statusSummary().orElseThrow().hasDismissible());
    }

    @Test
    void writeDisabledRecoveryNoticeActsAsPersistentWarning() {
        PersistenceNotice writeDisabled = PersistenceNotice.partialRecordsSkipped("仓库列表", 2, null, true);
        PersistenceNotice normal = PersistenceNotice.recoveredFromBackup("设置", "settings.json.corrupt-1");
        PersistenceNoticeBoard board = new PersistenceNoticeBoard(List.of(normal, writeDisabled));

        assertTrue(writeDisabled.persistent());
        assertTrue(writeDisabled.isWarning());
        assertEquals(writeDisabled, board.active().get(0), "禁写降级恢复提示应作为持续警告置顶");
        assertFalse(board.dismiss(writeDisabled));
        assertTrue(board.statusSummary().orElseThrow().severe());
    }
}
