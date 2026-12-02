package edu.pbl.gitviz.model;

/**
 * 工作区的子页（§3.4.3 repositories.json 的 lastActiveTab）。
 *
 * <p>常量名就是持久化时写入的名称。三项都已落地：P3 提交历史、P4 贡献统计、P6 书签笔记。
 */
public enum ActiveTab {
    HISTORY,
    STATS,
    BOOKMARKS
}
