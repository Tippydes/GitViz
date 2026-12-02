package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.BookmarkRules;
import edu.pbl.gitviz.model.CommitBookmark;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * P7 的纯编辑状态：只保存对话框副本、标签草稿与笔记文本，不依赖 JavaFX。
 *
 * <p>“取消”直接丢弃本对象即可，不需要回滚原书签。
 */
final class BookmarkEditorState {

    private final String initialNote;
    private final List<String> initialTags;
    private String note;
    private final List<String> tags;

    BookmarkEditorState(CommitBookmark bookmark) {
        Objects.requireNonNull(bookmark, "bookmark");
        initialNote = bookmark.note();
        initialTags = List.copyOf(bookmark.tags());
        note = bookmark.note();
        tags = new ArrayList<>(bookmark.tags());
    }

    String note() {
        return note;
    }

    void setNote(String note) {
        this.note = note == null ? "" : note;
    }

    List<String> tags() {
        return List.copyOf(tags);
    }

    /**
     * 添加标签；不合法时不修改当前标签。
     *
     * @return 不合格时的中文说明；成功时返回 null
     */
    String addTag(String rawTag) {
        List<String> candidate = new ArrayList<>(tags);
        candidate.add(rawTag);
        try {
            List<String> normalized = BookmarkRules.normalizeTags(candidate);
            tags.clear();
            tags.addAll(normalized);
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    void removeTag(int index) {
        tags.remove(index);
    }

    int noteLength() {
        return note.length();
    }

    boolean isDirty() {
        return !note.equals(initialNote) || !tags.equals(initialTags);
    }

    /** @return 保存时仍不合格的说明；可保存时返回 null */
    String saveProblem() {
        String noteProblem = BookmarkRules.noteProblem(note);
        if (noteProblem != null) {
            return noteProblem;
        }
        try {
            BookmarkRules.normalizeTags(tags);
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    boolean canSave() {
        return saveProblem() == null;
    }

    /** 生成返回给调用方的编辑副本；保存时间由服务层/调用方注入，保证可测试。 */
    CommitBookmark editedBookmark(CommitBookmark draft, OffsetDateTime editedAt) {
        String problem = saveProblem();
        if (problem != null) {
            throw new IllegalArgumentException(problem);
        }
        return draft.edited(note, tags, editedAt);
    }
}
