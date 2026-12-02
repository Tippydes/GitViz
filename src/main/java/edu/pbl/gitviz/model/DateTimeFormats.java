package edu.pbl.gitviz.model;

import java.util.List;

/**
 * 时间显示的预设格式（§3.4.2 表 9 的 {@code dateTimePattern}）。
 *
 * <p>格式不允许自由输入：非法的格式串会让 {@code DateTimeFormatter.ofPattern} 在显示时才抛异常，
 * 界面可能已经渲染了一半。这里只提供若干条常用格式，设置页用下拉框选择。
 */
public final class DateTimeFormats {

    /** 默认格式（§3.4.2 表 9）。 */
    public static final String DEFAULT = "yyyy-MM-dd HH:mm";

    /** 设置页下拉框中的全部选项，第一条是默认值。 */
    public static final List<String> PRESETS = List.of(
            DEFAULT,
            "yyyy-MM-dd HH:mm:ss",
            "yyyy/MM/dd HH:mm",
            "MM-dd HH:mm",
            "yyyy年M月d日 HH:mm");

    /** 与字段长度约束一致（§3.4.2 表 9 未单列上限，按 64 字符保护）。 */
    public static final int MAX_LENGTH = 64;

    private DateTimeFormats() {
    }

    public static boolean isPreset(String pattern) {
        return pattern != null && PRESETS.contains(pattern);
    }

    /**
     * 校验一个格式串是否可用。
     *
     * @return 不合法时的中文原因；合法时为 null
     */
    public static String problem(String pattern) {
        if (pattern == null || pattern.isBlank()) {
            return "请选择一种时间格式";
        }
        if (pattern.length() > MAX_LENGTH) {
            return "时间格式不能超过 " + MAX_LENGTH + " 个字符";
        }
        return isPreset(pattern) ? null : "只能从预设的时间格式中选择";
    }
}
