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
        Objects.requireNonNull(change, "change");
        Objects.requireNonNull(rawDiff, "rawDiff");
        if (change.binary()) {
            return FileDiff.binary(change);
        }

        List<String> rawLines = splitRawLines(rawDiff);
        List<List<String>> sections = splitSections(rawLines);
        List<String> section = selectTargetSection(change, sections);

        boolean inHunk = false;
        boolean sawModeChange = false;
        int oldLine = 0;
        int newLine = 0;
        int remainingOld = 0;
        int remainingNew = 0;
        List<DiffLine> parsedLines = new ArrayList<>();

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

        if (!parsedLines.isEmpty()) {
            return FileDiff.text(change, parsedLines);
        }
        return FileDiff.noTextDiff(change, emptyNoticeFor(change.changeType(), sawModeChange));
    }

    private static int parseOptionalCount(String group) {
        return group == null ? 1 : Integer.parseInt(group);
    }

    private static boolean isBinaryMarker(String line) {
        return (line.startsWith("Binary files ") && line.endsWith(" differ"))
                || line.equals("GIT binary patch");
    }

    private static String emptyNoticeFor(ChangeType changeType, boolean sawModeChange) {
        return switch (changeType) {
            case R -> "文件仅重命名，内容未改动";
            case C -> "文件复制，内容未改动";
            case A -> "新建空文件";
            case D -> "删除空文件";
            case T -> "文件类型发生变化，无文本差异";
            case M -> sawModeChange ? "文件属性发生变化，内容未改动" : "没有文本内容差异";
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

    private static List<String> selectTargetSection(FileChange change, List<List<String>> sections) {
        if (sections.size() == 1) {
            return sections.get(0);
        }
        for (List<String> section : sections) {
            if (matchesTargetHeader(change, section)) {
                return section;
            }
        }
        for (List<String> section : sections) {
            String first = section.isEmpty() ? "" : stripTrailingCr(section.get(0));
            if (first.startsWith("diff --git ") && first.endsWith(" b/" + change.path())) {
                return section;
            }
        }
        return List.of();
    }

    private static boolean matchesTargetHeader(FileChange change, List<String> section) {
        String target = change.path();
        String plusTarget = "+++ b/" + target;
        String renameTarget = "rename to " + target;
        String copyTarget = "copy to " + target;
        String minusDeletedTarget = change.changeType() == ChangeType.D ? "--- a/" + target : null;
        for (String rawLine : section) {
            String line = stripTrailingCr(rawLine);
            if (HUNK_HEADER.matcher(line).matches()) {
                return false;
            }
            if (line.equals(plusTarget) || line.equals(renameTarget) || line.equals(copyTarget)
                    || (minusDeletedTarget != null && line.equals(minusDeletedTarget))) {
                return true;
            }
        }
        return false;
    }
}
