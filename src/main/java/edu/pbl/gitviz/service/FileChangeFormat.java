package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.FileChange;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 变更文件列表的展示文本与过滤规则（§2.2.4 ③）：
 * 只显示文件名和最后一级目录，悬停显示完整路径；重命名/复制显示为"旧名 → 新名"；
 * 过滤按完整路径做大小写不敏感子串匹配。
 */
public final class FileChangeFormat {

    private FileChangeFormat() {
    }

    /** 列表中展示的简短路径：文件名与最后一级目录；重命名/复制为"旧 → 新"。 */
    public static String shortDisplay(FileChange change) {
        Objects.requireNonNull(change, "change");
        String target = lastDirAndFile(change.path());
        if (change.oldPath() != null) {
            return lastDirAndFile(change.oldPath()) + " → " + target;
        }
        return target;
    }

    /** 悬停与差异区顶部展示的完整路径。 */
    public static String fullTooltip(FileChange change) {
        Objects.requireNonNull(change, "change");
        if (change.oldPath() != null) {
            return change.oldPath() + " → " + change.path();
        }
        return change.path();
    }

    /** 按完整路径（含重命名/复制前的旧路径）做大小写不敏感子串过滤。 */
    public static List<FileChange> filter(List<FileChange> changes, String query) {
        Objects.requireNonNull(changes, "changes");
        if (query == null || query.isBlank()) {
            return List.copyOf(changes);
        }
        String needle = query.strip().toLowerCase(Locale.ROOT);
        return changes.stream()
                .filter(change -> containsIgnoreCase(change.path(), needle)
                        || (change.oldPath() != null && containsIgnoreCase(change.oldPath(), needle)))
                .toList();
    }

    private static boolean containsIgnoreCase(String path, String lowerNeedle) {
        return path.toLowerCase(Locale.ROOT).contains(lowerNeedle);
    }

    private static String lastDirAndFile(String repoPath) {
        int lastSlash = repoPath.lastIndexOf('/');
        if (lastSlash <= 0) {
            return repoPath;
        }
        int prevSlash = repoPath.lastIndexOf('/', lastSlash - 1);
        return prevSlash < 0 ? repoPath : repoPath.substring(prevSlash + 1);
    }
}
