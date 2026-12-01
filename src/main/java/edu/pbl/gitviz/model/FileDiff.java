package edu.pbl.gitviz.model;

import java.util.List;
import java.util.Objects;

/**
 * 一次提交中单个文件的解析后差异，不可变，可安全跨线程传递。
 *
 * @param fileChange  对应的文件变更元数据
 * @param binary      是否二进制文件；为 true 时 {@code lines} 恒为空列表，界面从不按文本渲染
 * @param lines       解析出的统一差异行；二进制或无文本块时为空列表
 * @param emptyNotice 非二进制且 {@code lines} 为空时的提示说明（如纯重命名、新建空文件）；其余情况为 null
 * @param nonUtf8     文件内容不是有效的 UTF-8（界面据此提示"部分字符可能显示异常"）；
 *                    二进制文件恒为 false，因为从不显示它的文本
 */
public record FileDiff(FileChange fileChange, boolean binary, List<DiffLine> lines, String emptyNotice,
                       boolean nonUtf8) {

    public FileDiff {
        Objects.requireNonNull(fileChange, "fileChange");
        lines = List.copyOf(lines);
        if (binary && !lines.isEmpty()) {
            throw new IllegalArgumentException("二进制文件不能包含文本差异行: " + fileChange.path());
        }
        if (binary && nonUtf8) {
            throw new IllegalArgumentException("二进制文件不显示文本，不应标记编码异常: " + fileChange.path());
        }
    }

    public static FileDiff binary(FileChange fileChange) {
        return new FileDiff(fileChange, true, List.of(), null, false);
    }

    public static FileDiff text(FileChange fileChange, List<DiffLine> lines) {
        return text(fileChange, lines, false);
    }

    public static FileDiff text(FileChange fileChange, List<DiffLine> lines, boolean nonUtf8) {
        return new FileDiff(fileChange, false, lines, null, nonUtf8);
    }

    public static FileDiff noTextDiff(FileChange fileChange, String emptyNotice) {
        return noTextDiff(fileChange, emptyNotice, false);
    }

    public static FileDiff noTextDiff(FileChange fileChange, String emptyNotice, boolean nonUtf8) {
        Objects.requireNonNull(emptyNotice, "emptyNotice");
        return new FileDiff(fileChange, false, List.of(), emptyNotice, nonUtf8);
    }
}
