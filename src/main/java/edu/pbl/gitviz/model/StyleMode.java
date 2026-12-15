package edu.pbl.gitviz.model;

/**
 * 视觉风格模式（§2.2.7 ①、§3.4.2 表 9）。
 *
 * <p>标准沿用基线圆角；高表现力放大圆角，并把主按钮与筛选胶囊改为胶囊形，
 * 与方正的代码区形成形状对比。样式类名由界面层按此枚举挂到根节点。
 */
public enum StyleMode {

    /** M3 标准风格（默认）。 */
    STANDARD("M3 标准"),
    /** M3 高表现力风格。 */
    EXPRESSIVE("高表现力");

    private final String label;

    StyleMode(String label) {
        this.label = label;
    }

    /** 设置页下拉框里显示的中文名称。 */
    public String label() {
        return label;
    }
}
