package edu.pbl.gitviz.service.git;

import edu.pbl.gitviz.model.ChangeType;
import edu.pbl.gitviz.model.DiffLine;
import edu.pbl.gitviz.model.DiffLine.Kind;
import edu.pbl.gitviz.model.FileChange;
import edu.pbl.gitviz.model.FileDiff;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解析 {@code git show} 输出的单个文件统一差异（§2.2.4 ④）。
 */
public final class GitDiffParser {

    private static final Pattern HUNK_HEADER =
            Pattern.compile("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@.*$");

    private GitDiffParser() {
    }

    /**
     * 将 {@code git show} 的文本输出解析为 {@link FileDiff}。
     * 若 {@code change.binary()} 为 true，直接返回二进制标记，不解析文本内容。
     */
    public static FileDiff parse(FileChange change, String rawDiff) {
        return parse(change, rawDiff, false, false);
    }

    /**
     * 同 {@link #parse(FileChange, String)}，并可带上本次读取的两个附加信息。
     *
     * @param ignoreWhitespace 本次是否用 {@code -w} 读取；仅在"确实没有差异"的提示里区分原因
     * @param nonUtf8          原始输出是否不是有效的 UTF-8
     */
    public static FileDiff parse(FileChange change, String rawDiff, boolean ignoreWhitespace, boolean nonUtf8) {
        Objects.requireNonNull(change, "change");
        Objects.requireNonNull(rawDiff, "rawDiff");
        if (change.binary()) {
            return FileDiff.binary(change);
        }

        List<String> rawLines = splitRawLines(rawDiff);
        List<List<String>> sections = splitSections(rawLines);
        List<List<String>> targetSections = selectTargetSections(change, sections);

        boolean sawModeChange = false;
        List<DiffLine> parsedLines = new ArrayList<>();

        for (List<String> section : targetSections) {
            boolean inHunk = false;
            int oldLine = 0;
            int newLine = 0;
            int remainingOld = 0;
            int remainingNew = 0;

            for (String rawLine : section) {
                String line = stripTrailingCr(rawLine);
                if (!inHunk) {
                    if (isBinaryMarker(line)) {
                        return FileDiff.binary(change);
                    }
                    if (line.startsWith("old mode ") || line.startsWith("new mode ")) {
                        sawModeChange = true;
                    }
                }

                Matcher hunk = HUNK_HEADER.matcher(line);
                if (hunk.matches()) {
                    oldLine = Integer.parseInt(hunk.group(1));
                    remainingOld = parseOptionalCount(hunk.group(2));
                    newLine = Integer.parseInt(hunk.group(3));
                    remainingNew = parseOptionalCount(hunk.group(4));
                    parsedLines.add(new DiffLine(Kind.HUNK_HEADER, null, null, line));
                    inHunk = true;
                    continue;
                }

                if (!inHunk) {
                    continue;
                }

                if (line.startsWith("\\")) {
                    parsedLines.add(new DiffLine(Kind.NOTE, null, null, line));
                } else if (line.startsWith("+")) {
                    parsedLines.add(new DiffLine(Kind.ADDITION, null, newLine++, line.substring(1)));
                    remainingNew = Math.max(0, remainingNew - 1);
                } else if (line.startsWith("-")) {
                    parsedLines.add(new DiffLine(Kind.DELETION, oldLine++, null, line.substring(1)));
                    remainingOld = Math.max(0, remainingOld - 1);
                } else if (line.startsWith(" ")) {
                    parsedLines.add(new DiffLine(Kind.CONTEXT, oldLine++, newLine++, line.substring(1)));
                    remainingOld = Math.max(0, remainingOld - 1);
                    remainingNew = Math.max(0, remainingNew - 1);
                } else if (line.isEmpty() && (remainingOld > 0 || remainingNew > 0)) {
                    parsedLines.add(new DiffLine(Kind.CONTEXT, oldLine++, newLine++, ""));
                    remainingOld = Math.max(0, remainingOld - 1);
                    remainingNew = Math.max(0, remainingNew - 1);
                } else {
                    inHunk = false;
                }
            }
        }

        if (!parsedLines.isEmpty()) {
            return FileDiff.text(change, parsedLines, nonUtf8);
        }
        return FileDiff.noTextDiff(change, emptyNoticeFor(change.changeType(), sawModeChange, ignoreWhitespace),
                nonUtf8);
    }

    /**
     * 判断 {@code rawDiff} 中是否存在真正匹配 {@code change}（包括重命名旧路径与目标路径）的分段。
     * 用于校验按路径查询返回的补丁是否完整命中目标，防止非 UTF-8 环境下只匹配到重命名的 ASCII 侧。
     */
    static boolean hasTargetSection(FileChange change, String rawDiff) {
        Objects.requireNonNull(change, "change");
        Objects.requireNonNull(rawDiff, "rawDiff");
        if (rawDiff.isEmpty()) {
            return false;
        }
        List<List<String>> sections = splitSections(splitRawLines(rawDiff));
        return !selectTargetSections(change, sections).isEmpty();
    }

    private static int parseOptionalCount(String group) {
        return group == null ? 1 : Integer.parseInt(group);
    }

    private static boolean isBinaryMarker(String line) {
        return (line.startsWith("Binary files ") && line.endsWith(" differ"))
                || line.equals("GIT binary patch");
    }

    private static String emptyNoticeFor(ChangeType changeType, boolean sawModeChange, boolean ignoreWhitespace) {
        return switch (changeType) {
            case R -> "文件仅重命名，内容未改动";
            case C -> "文件复制，内容未改动";
            case A -> "新建空文件";
            case D -> "删除空文件";
            case T -> "文件类型发生变化，无文本差异";
            case M -> sawModeChange
                    ? "文件属性发生变化，内容未改动"
                    : ignoreWhitespace ? "忽略空白后没有文本内容差异" : "没有文本内容差异";
        };
    }

    private static List<String> splitRawLines(String rawDiff) {
        List<String> lines = new ArrayList<>();
        int start = 0;
        int len = rawDiff.length();
        for (int i = 0; i < len; i++) {
            if (rawDiff.charAt(i) == '\n') {
                lines.add(rawDiff.substring(start, i));
                start = i + 1;
            }
        }
        if (start < len) {
            lines.add(rawDiff.substring(start));
        }
        return lines;
    }

    private static String stripTrailingCr(String line) {
        return !line.isEmpty() && line.charAt(line.length() - 1) == '\r'
                ? line.substring(0, line.length() - 1)
                : line;
    }

    private static List<List<String>> splitSections(List<String> rawLines) {
        List<List<String>> sections = new ArrayList<>();
        List<String> current = null;
        for (String rawLine : rawLines) {
            String line = stripTrailingCr(rawLine);
            if (line.startsWith("diff --git ")) {
                current = new ArrayList<>();
                sections.add(current);
            } else if (current == null) {
                current = new ArrayList<>();
                sections.add(current);
            }
            current.add(rawLine);
        }
        if (sections.isEmpty()) {
            sections.add(List.of());
        }
        return sections;
    }

    private static List<List<String>> selectTargetSections(FileChange change, List<List<String>> sections) {
        List<List<String>> matched = new ArrayList<>();
        for (List<String> section : sections) {
            if (sectionMatches(change, section)) {
                matched.add(section);
            }
        }
        return matched;
    }

    private static boolean sectionMatches(FileChange change, List<String> section) {
        if (section.isEmpty()) {
            return false;
        }
        String first = stripTrailingCr(section.get(0));
        if (!first.startsWith("diff --git ")) {
            return false;
        }
        String target = change.path();
        String expectedOld = change.oldPath() != null ? change.oldPath() : target;
        if (first.equals("diff --git a/" + expectedOld + " b/" + target)) {
            return true;
        }
        return matchesTargetHeader(change, section);
    }

    private static boolean matchesTargetHeader(FileChange change, List<String> section) {
        String target = change.path();
        boolean sawTargetRename = false;
        boolean sawTargetCopy = false;
        boolean sawOtherRenameOrCopy = false;
        boolean sawTargetPlus = false;
        boolean sawTargetMinus = false;
        for (String rawLine : section) {
            String line = stripTrailingCr(rawLine);
            if (HUNK_HEADER.matcher(line).matches()) {
                break;
            }
            if (line.startsWith("rename to ")) {
                if (line.equals("rename to " + target)) {
                    sawTargetRename = true;
                } else {
                    sawOtherRenameOrCopy = true;
                }
            } else if (line.startsWith("copy to ")) {
                if (line.equals("copy to " + target)) {
                    sawTargetCopy = true;
                } else {
                    sawOtherRenameOrCopy = true;
                }
            } else if (matchesPathHeader(line, "+++ b/", target)) {
                sawTargetPlus = true;
            } else if (matchesPathHeader(line, "--- a/", target)) {
                sawTargetMinus = true;
            }
        }
        return switch (change.changeType()) {
            case R -> sawTargetRename;
            case C -> sawTargetCopy;
            case D -> !sawOtherRenameOrCopy && sawTargetMinus;
            case T -> !sawOtherRenameOrCopy && (sawTargetPlus || sawTargetMinus);
            case A, M -> !sawOtherRenameOrCopy && sawTargetPlus;
        };
    }

    private static boolean matchesPathHeader(String line, String prefix, String path) {
        String expected = prefix + path;
        return line.equals(expected) || line.startsWith(expected + "\t");
    }
}
