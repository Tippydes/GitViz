package edu.pbl.gitviz.model;

/**
 * P5 差异区的两个选项（§2.2.4 ⑤），不可变，可安全跨线程传递。
 *
 * <p>初始值来自设置；设置页（#19）接入之前，界面用 {@link #DEFAULTS} 作为初始值。
 * 在 P5 中修改只对本次浏览生效，不会改写设置。
 *
 * @param ignoreWhitespace 是否忽略空白变化，对应 git 的 {@code -w}（{@code --ignore-all-space}）
 * @param contextLines     差异块上下各显示几行未改动的上下文，取值 0～10
 */
public record DiffOptions(boolean ignoreWhitespace, int contextLines) {

    public static final int MIN_CONTEXT_LINES = 0;
    public static final int MAX_CONTEXT_LINES = 10;

    /** 设计规定的初始值：不忽略空白、3 行上下文（§2.2.4 ⑤、§3.4.2 的默认值）。 */
    public static final DiffOptions DEFAULTS = new DiffOptions(false, 3);

    public DiffOptions {
        if (contextLines < MIN_CONTEXT_LINES || contextLines > MAX_CONTEXT_LINES) {
            throw new IllegalArgumentException(
                    "上下文行数必须在 " + MIN_CONTEXT_LINES + "～" + MAX_CONTEXT_LINES + " 之间: " + contextLines);
        }
    }
}
