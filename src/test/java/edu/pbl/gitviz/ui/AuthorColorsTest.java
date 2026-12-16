package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.service.Authors;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 仓库内提交人区分色的稳定映射与样式表契约。
 */
class AuthorColorsTest {

    @Test
    void firstEightAuthorsReceiveDistinctStyleClasses() {
        List<Authors.Summary> authors = IntStream.range(0, 8)
                .mapToObj(i -> new Authors.Summary("dev" + i + "@example.com", "Dev" + i, 100 - i))
                .toList();
        AuthorColors colors = AuthorColors.fromAuthors(authors);

        Set<String> assigned = new HashSet<>();
        for (Authors.Summary author : authors) {
            String cssClass = colors.styleClassFor(author.email(), author.displayName());
            assertTrue(AuthorColors.allStyleClasses().contains(cssClass), "应落在合法槽位内：" + cssClass);
            assigned.add(cssClass);
        }
        assertEquals(8, assigned.size(), "仓库前 8 位提交人应分配 8 个互不重复的颜色槽位");
    }

    @Test
    void lookupNormalizesEmailCaseAndMatchesAcrossCommitAndBookmarkFallback() {
        List<Authors.Summary> authors = List.of(
                new Authors.Summary("alice@example.com", "Alice", 20),
                new Authors.Summary("bob@example.com", "Bob", 10));
        AuthorColors colors = AuthorColors.fromAuthors(authors);

        CommitRecord bobCommit = new CommitRecord(
                "0123456789abcdef0123456789abcdef01234567",
                List.of(), "Bob", "BOB@Example.com",
                Optional.empty(), "feat: demo", List.of());

        String fromCommit = colors.styleClassFor(bobCommit);
        String fromStats = colors.styleClassFor("bob@example.com", "Bob");
        String fromBookmarkSnapshot = colors.styleClassFor("", "Bob");

        assertEquals(fromStats, fromCommit, "邮箱大小写不同应命中同一提交人颜色");
        assertEquals(fromStats, fromBookmarkSnapshot, "无邮箱的失效书签快照按显示名应回落到同一颜色");
    }

    @Test
    void unknownAuthorUsesDeterministicHashFallback() {
        AuthorColors colors = AuthorColors.EMPTY;
        String first = colors.styleClassFor("ghost@example.com", "Ghost");
        String second = colors.styleClassFor("GHOST@EXAMPLE.COM", "Ghost");
        assertEquals(first, second, "同一未知作者多次查询应返回稳定颜色");
        assertTrue(AuthorColors.allStyleClasses().contains(first));
    }

    @Test
    void stylesheetDefinesEveryAuthorColorSlotAndComponentRule() throws IOException {
        String css;
        try (InputStream stream = HistoryView.class.getResourceAsStream("gitviz.css")) {
            assertTrue(stream != null, "样式表 gitviz.css 应随主资源一起打包");
            css = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertTrue(css.contains(".gv-author-dot"), "样式表应定义 .gv-author-dot");
        assertTrue(css.contains(".gv-author-pill"), "样式表应定义 .gv-author-pill");
        for (String styleClass : AuthorColors.allStyleClasses()) {
            assertTrue(css.contains("." + styleClass), "样式表缺少提交人色槽规则 ." + styleClass);
            assertTrue(css.contains(".gv-bar-chart .default-color0.chart-bar." + styleClass),
                    "P4 柱状图缺少提交人色槽规则 ." + styleClass);
        }
    }
}
