package edu.pbl.gitviz.model;

import java.util.Objects;

/**
 * 统一差异视图中的一行（§2.2.4 ④）。
 *
 * @param kind    行类型：块头、上下文、新增、删除或说明行
 * @param oldLine 旧文件行号；块头、新增行、说明行为 null
 * @param newLine 新文件行号；块头、删除行、说明行为 null
 * @param text    展示文本（代码行已去掉前导的 {@code ' '} / {@code '+'} / {@code '-'} 和行尾 {@code '\r'}）
 */
public record DiffLine(Kind kind, Integer oldLine, Integer newLine, String text) {

    public enum Kind {
        HUNK_HEADER,
        CONTEXT,
        ADDITION,
        DELETION,
        NOTE
    }

    public DiffLine {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(text, "text");
    }
}
