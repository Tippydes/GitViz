package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.service.Authors;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 仓库内提交作者的定性配色映射（纯 Java，不依赖 JavaFX 工具包）。
 *
 * <p>同一仓库内按 {@link Authors.Summary} 的稳定顺序（提交数降序、同数按显示名）为前 8 位作者
 * 依次分配互不重复的语义样式类（{@code gv-author-*}），第 9 位起循环复用；超出已知作者列表
 * （如历史已重写的失效书签快照）时按标准化标识做确定性 FNV-1a 哈希回退，保证同一作者在
 * P3 列表/时间线/摘要、P4 柱状图/堆叠图/作者表、P5 详情页与 P6 书签页始终同色。
 *
 * <p>实际颜色值只在 {@code gitviz.css} 的根令牌块（{@code -md-sys-color-author-*}）里定义，
 * 这里只映射样式类名，绝不硬编码 {@code #HEX}。
 */
final class AuthorColors {

    /** 与 {@code gitviz.css} 中的 {@code -md-sys-color-author-*} 令牌逐一对应。 */
    static final List<String> KEYS = List.of(
            "blue", "violet", "teal", "amber", "rose", "indigo", "cyan", "emerald");

    private static final List<String> STYLE_CLASSES = KEYS.stream()
            .map(key -> "gv-author-" + key)
            .toList();

    static final AuthorColors EMPTY = new AuthorColors(Map.of(), Map.of());

    private final Map<String, String> byEmail;
    private final Map<String, String> byName;

    private AuthorColors(Map<String, String> byEmail, Map<String, String> byName) {
        this.byEmail = byEmail;
        this.byName = byName;
    }

    /** 按仓库作者汇总顺序建立稳定映射：前 8 位作者保证零撞色。 */
    static AuthorColors fromAuthors(List<Authors.Summary> authors) {
        Objects.requireNonNull(authors, "authors");
        if (authors.isEmpty()) {
            return EMPTY;
        }
        Map<String, String> emailMap = new HashMap<>(authors.size() * 2);
        Map<String, String> nameMap = new HashMap<>(authors.size() * 2);
        int index = 0;
        for (Authors.Summary author : authors) {
            String styleClass = STYLE_CLASSES.get(index % STYLE_CLASSES.size());
            String email = normalize(author.email());
            if (!email.isEmpty()) {
                emailMap.putIfAbsent(email, styleClass);
            }
            String name = normalize(author.displayName());
            if (!name.isEmpty()) {
                nameMap.putIfAbsent(name, styleClass);
            }
            index++;
        }
        return new AuthorColors(Map.copyOf(emailMap), Map.copyOf(nameMap));
    }

    /** 返回全部作者颜色样式类，供虚拟化单元格复用时一次性清理旧类。 */
    static List<String> allStyleClasses() {
        return STYLE_CLASSES;
    }

    String styleClassFor(CommitRecord commit) {
        Objects.requireNonNull(commit, "commit");
        return styleClassFor(commit.authorEmail(), commit.authorName());
    }

    /**
     * 查找作者对应的样式类：优先按小写邮箱命中当前仓库映射，其次按显示名，
     * 最后对非空标识做确定性哈希回退。
     */
    String styleClassFor(String email, String fallbackName) {
        String normEmail = normalize(email);
        if (!normEmail.isEmpty()) {
            String mapped = byEmail.get(normEmail);
            if (mapped != null) {
                return mapped;
            }
        }
        String normName = normalize(fallbackName);
        if (!normName.isEmpty()) {
            String mapped = byName.get(normName);
            if (mapped != null) {
                return mapped;
            }
        }
        String seed = !normEmail.isEmpty() ? normEmail : normName;
        if (seed.isEmpty()) {
            return STYLE_CLASSES.get(0);
        }
        return STYLE_CLASSES.get(Math.floorMod(fnv1a(seed), STYLE_CLASSES.size()));
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static int fnv1a(String text) {
        int hash = 0x811c9dc5;
        for (int i = 0; i < text.length(); i++) {
            hash ^= text.charAt(i);
            hash *= 0x01000193;
        }
        return hash;
    }
}
