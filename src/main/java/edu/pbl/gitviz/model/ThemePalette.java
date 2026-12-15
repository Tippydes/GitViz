package edu.pbl.gitviz.model;

/**
 * 主题色板预设（§2.2.7 ①、§3.4.2 表 9）。
 *
 * <p>四套色板都是预计算好的静态 M3 色值，只改变主色与中性面，
 * 领域语义色（新增绿、删除红、警告琥珀）保持不变。
 */
public enum ThemePalette {

    /** 钴蓝工坊（默认），种子色 #2563EB。 */
    COBALT("钴蓝工坊"),
    /** 青松代码，种子色 #0F766E。 */
    PINE("青松代码"),
    /** 紫罗兰探索，种子色 #6D28D9。 */
    VIOLET("紫罗兰探索"),
    /** 琥珀暖阳，种子色 #B45309。 */
    AMBER("琥珀暖阳");

    private final String label;

    ThemePalette(String label) {
        this.label = label;
    }

    /** 设置页下拉框里显示的中文名称。 */
    public String label() {
        return label;
    }
}
