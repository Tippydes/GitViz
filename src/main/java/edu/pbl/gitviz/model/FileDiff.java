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
 */
public record FileDiff(FileChange fileChange, boolean binary, List<DiffLine> lines, String emptyNotice) {

    public FileDiff {
        Objects.requireNonNull(fileChange, "fileChange");
        lines = List.copyOf(lines);
        if (binary && !lines.isEmpty()) {
            throw new IllegalArgumentException("二进制文件不能包含文本差异行: " + fileChange.path());
        }
    }

    public static FileDiff binary(FileChange fileChange) {
        return new FileDiff(fileChange, true, List.of(), null);
    }

    public static FileDiff text(FileChange fileChange, List<DiffLine> lines) {
        return new FileDiff(fileChange, false, lines, null);
    }

    public static FileDiff noTextDiff(FileChange fileChange, String emptyNotice) {
        Objects.requireNonNull(emptyNotice, "emptyNotice");
        return new FileDiff(fileChange, false, List.of(), emptyNotice);
    }
}
