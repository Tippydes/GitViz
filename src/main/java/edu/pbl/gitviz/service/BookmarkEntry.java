package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.CommitBookmark;
import edu.pbl.gitviz.model.CommitRecord;

import java.util.Objects;

/**
 * 一条书签与当前提交表的匹配结果（§3.3.3 第 7 步、§2.2.5 ②）。
 *
 * <p>有效 / 失效只存在于内存，不写回 bookmarks.json：它随当前历史变化——组员 rebase 或 reset 之后
 * 同一条书签会变成失效，历史恢复后又可能重新匹配上。失效时仍保留创建时的快照，卡片照常显示
 * 标题、作者和时间，由用户决定保留还是删除。
 *
 * @param bookmark 书签本身（含笔记、标签与快照）
 * @param commit   在本次打开的提交表中匹配到的提交；为 {@code null} 表示已失效
 */
public record BookmarkEntry(CommitBookmark bookmark, CommitRecord commit) {

    public BookmarkEntry {
        Objects.requireNonNull(bookmark, "bookmark");
    }

    /** 提交仍在当前历史中。 */
    public boolean valid() {
        return commit != null;
    }

    /** 卡片标题：有效时用当前提交说明，失效时用创建时的快照（快照可能为空串）。 */
    public String subject() {
        if (commit != null) {
            return commit.subject();
        }
        return bookmark.subjectSnapshot() == null ? "" : bookmark.subjectSnapshot();
    }

    /** 卡片作者：有效时用当前提交作者，失效时用创建时的快照。 */
    public String author() {
        return commit != null ? commit.authorName() : bookmark.authorSnapshot();
    }
}
