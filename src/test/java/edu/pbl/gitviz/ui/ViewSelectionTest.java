package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.AuthorTime;
import edu.pbl.gitviz.model.CommitRecord;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 列表/时间线切换时保持选中项的纯逻辑测试（§2.2.2 ④⑤、Issue #10 验收：切换视图后选中项保持）。
 */
class ViewSelectionTest {

    private static final CommitRecord FIRST = commit(
            "1111111111111111111111111111111111111111", "第一条", "2026-11-01T10:00:00+08:00");
    private static final CommitRecord SECOND = commit(
            "2222222222222222222222222222222222222222", "第二条", "2026-11-01T09:00:00+08:00");

    private static CommitRecord commit(String hash, String subject, String isoTime) {
        OffsetDateTime time = OffsetDateTime.parse(isoTime);
        AuthorTime authorTime = new AuthorTime(time.toEpochSecond(), time.getOffset().getTotalSeconds() / 60);
        return new CommitRecord(hash, List.of(), "张同学", "z@example.com",
                Optional.of(authorTime), subject, List.of());
    }

    @Test
    void keepsTheSameCommitWhenSwitchingViews() {
        ViewSelection selection = new ViewSelection();
        selection.select(SECOND.hash());

        // 切换视图时两个视图都从同一份筛选结果按同一个哈希解析
        CommitRecord inList = selection.resolve(List.of(FIRST, SECOND));
        CommitRecord inTimeline = selection.resolve(List.of(FIRST, SECOND));

        assertEquals(SECOND, inList);
        assertEquals(SECOND, inTimeline);
        assertEquals(SECOND.hash(), selection.hash());
    }

    @Test
    void clearsSelectionWhenTheCommitIsFilteredOut() {
        ViewSelection selection = new ViewSelection();
        selection.select(SECOND.hash());

        assertNull(selection.resolve(List.of(FIRST)));
        assertNull(selection.hash());
    }

    @Test
    void noSelectionStaysEmpty() {
        ViewSelection selection = new ViewSelection();

        assertNull(selection.resolve(List.of(FIRST, SECOND)));
        assertNull(selection.hash());
    }
}
