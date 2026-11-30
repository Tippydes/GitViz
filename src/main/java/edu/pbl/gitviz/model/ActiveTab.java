package edu.pbl.gitviz.model;

/**
 * 工作区的子页（§3.4.3 repositories.json 的 lastActiveTab）。
 *
 * <p>常量名就是持久化时写入的名称。本 ticket 只用到 {@link #HISTORY}，
 * 其余两项由 P4、P6 落地后使用（恢复逻辑见 #12）。
 */
public enum ActiveTab {
    HISTORY,
    STATS,
    BOOKMARKS
}
