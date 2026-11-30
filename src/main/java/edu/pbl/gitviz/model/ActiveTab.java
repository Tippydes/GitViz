package edu.pbl.gitviz.model;

/**
 * 工作区的子页（§3.4.3 repositories.json 的 lastActiveTab）。
 *
 * <p>常量名就是持久化时写入的名称。本 ticket 只用到 {@link #HISTORY}，其余两项由 P4、P6 落地后使用。
 */
public enum ActiveTab {
    HISTORY("提交历史"),
    STATS("贡献统计"),
    BOOKMARKS("书签笔记");

    private final String label;

    ActiveTab(String label) {
        this.label = label;
    }

    /** 界面上显示的页面名称。 */
    public String label() {
        return label;
    }
}
