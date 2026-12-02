package edu.pbl.gitviz.model;

/**
 * 界面主题（§2.2.7 ①、§3.4.2 表 9）。
 *
 * <p>{@link #SYSTEM} 表示跟随操作系统的浅色 / 深色设置，无法判断时按浅色处理。
 */
public enum Theme {

    /** 浅色主题。 */
    LIGHT("浅色"),
    /** 深色主题。 */
    DARK("深色"),
    /** 跟随系统。 */
    SYSTEM("跟随系统");

    private final String label;

    Theme(String label) {
        this.label = label;
    }

    /** 设置页下拉框里显示的中文名称。 */
    public String label() {
        return label;
    }
}
