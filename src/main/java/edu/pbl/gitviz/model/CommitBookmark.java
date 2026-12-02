package edu.pbl.gitviz.model;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 某仓库中某次提交的书签与笔记（§3.4.5 表 13）。
 *
 * <p>不可变。提交标题、作者和时间是创建时保存的快照，之后不再更新，保证历史被改写后仍可展示。
 *
 * @param bookmarkId        书签主键，36 位小写 UUID
 * @param repoId            所属仓库主键
 * @param commitHash        40 位或 64 位小写十六进制提交哈希
 * @param subjectSnapshot   提交标题快照，可为 null，最长 200 字
 * @param authorSnapshot    作者名快照，最长 100 字
 * @param commitTimeSnapshot 带提交者时区的提交时间快照
 * @param note              笔记正文，可为空串，最长 2000 字
 * @param tags              最多 5 个标签，每项 1～20 字且不区分大小写去重
 * @param createdAt         创建时间
 * @param updatedAt         最后修改时间，不早于创建时间
 */
public record CommitBookmark(
        String bookmarkId,
        String repoId,
        String commitHash,
        String subjectSnapshot,
        String authorSnapshot,
        OffsetDateTime commitTimeSnapshot,
        String note,
        List<String> tags,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    private static final Pattern HASH = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    public CommitBookmark {
        bookmarkId = requireUuid(bookmarkId, "bookmarkId");
        repoId = requireUuid(repoId, "repoId");
        if (commitHash == null || !HASH.matcher(commitHash).matches()) {
            throw new IllegalArgumentException("commitHash 不是有效的提交哈希：" + commitHash);
        }
        if (subjectSnapshot != null && subjectSnapshot.length() > BookmarkRules.MAX_SUBJECT_SNAPSHOT_LENGTH) {
            throw new IllegalArgumentException(
                    "subjectSnapshot 最多 " + BookmarkRules.MAX_SUBJECT_SNAPSHOT_LENGTH + " 字");
        }
        Objects.requireNonNull(authorSnapshot, "authorSnapshot");
        if (authorSnapshot.length() > BookmarkRules.MAX_AUTHOR_SNAPSHOT_LENGTH) {
            throw new IllegalArgumentException(
                    "authorSnapshot 最多 " + BookmarkRules.MAX_AUTHOR_SNAPSHOT_LENGTH + " 字");
        }
        Objects.requireNonNull(commitTimeSnapshot, "commitTimeSnapshot");
        note = note == null ? "" : note;
        String noteProblem = BookmarkRules.noteProblem(note);
        if (noteProblem != null) {
            throw new IllegalArgumentException(noteProblem);
        }
        tags = BookmarkRules.normalizeTags(Objects.requireNonNull(tags, "tags"));
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (updatedAt.isBefore(createdAt)) {
            throw new IllegalArgumentException("updatedAt 不能早于 createdAt");
        }
    }

    /** 基于当前书签内容创建一个编辑副本。 */
    public CommitBookmark edited(String newNote, List<String> newTags, OffsetDateTime editedAt) {
        return new CommitBookmark(bookmarkId, repoId, commitHash, subjectSnapshot, authorSnapshot,
                commitTimeSnapshot, newNote, newTags, createdAt, editedAt);
    }

    private static String requireUuid(String value, String field) {
        Objects.requireNonNull(value, field);
        UUID parsed;
        try {
            parsed = UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(field + " 不是有效的 UUID：" + value, e);
        }
        if (!parsed.toString().equals(value)) {
            throw new IllegalArgumentException(field + " 必须是小写、带连字符的 36 位形式：" + value);
        }
        return value;
    }
}
