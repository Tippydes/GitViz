package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.AuthorTime;
import edu.pbl.gitviz.model.CommitRecord;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 时间线节点的样式区分（§2.2.2 ④、Issue #10 验收：合并提交节点的样式区分）。
 *
 * <p>节点样式类由纯逻辑决定，CSS 契约用样式表文本核对：合并提交必须有空心节点规则。
 */
class TimelineViewTest {

    @Test
    void mergeCommitUsesHollowNodeWhileNormalCommitUsesFilledNode() {
        CommitRecord normal = commit(1, 1);
        CommitRecord merge = commit(2, 2);

        assertEquals(List.of("timeline-dot"), TimelineView.dotStyleClasses(normal));
        assertEquals(List.of("timeline-dot", "merge"), TimelineView.dotStyleClasses(merge));
    }

    @Test
    void stylesheetDefinesHollowStyleForMergeNodes() throws IOException {
        String css;
        try (InputStream stream = TimelineView.class.getResourceAsStream("gitviz.css")) {
            assertTrue(stream != null, "样式表 gitviz.css 应随主资源一起打包");
            css = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        int rule = css.indexOf(".timeline-dot.merge");
        assertTrue(rule >= 0, "合并提交应有独立的节点样式规则");
        String body = css.substring(rule, Math.min(css.length(), rule + 200));
        assertTrue(body.contains("transparent"), "空心节点应为透明背景");
        assertFalse(body.contains("-fx-background-color: -gv-accent"), "空心节点不能沿用实心节点的背景色");
        assertTrue(css.contains(".timeline-subject.muted"), "时间线空提交说明应有 muted 样式规则");
        assertTrue(css.contains(".bookmark-dialog .dialog-title"), "P7 书签对话框应有标题样式规则");
    }

    @Test
    void bookmarkedTimelineCommitsArePrefixedWithAStar() {
        assertEquals("★ 修复空仓库", TimelineView.subjectText("修复空仓库", true));
        assertEquals("★ （无提交说明）", TimelineView.subjectText("", true));
        assertEquals("（无提交说明）", TimelineView.subjectText("", false));
    }

    private static CommitRecord commit(int index, int parentCount) {
        OffsetDateTime time = OffsetDateTime.parse("2026-11-01T10:00:00+08:00");
        AuthorTime authorTime = new AuthorTime(time.toEpochSecond(), time.getOffset().getTotalSeconds() / 60);
        List<String> parents = java.util.stream.IntStream.range(0, parentCount)
                .mapToObj(i -> String.format("%040x", index * 1000 + i))
                .toList();
        return new CommitRecord(String.format("%040x", index), parents, "张同学", "z@example.com",
                Optional.of(authorTime), "提交", List.of());
    }
}
