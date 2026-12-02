package edu.pbl.gitviz.model;

/**
 * 窗口状态（§3.4.2 表 10）：位置、尺寸、是否最大化，以及 P3 列表与摘要的分隔比例。
 *
 * <p>坐标可以为 null：null 表示居中显示。加载时若坐标落在所有屏幕之外（例如外接显示器已拔掉），
 * 界面层同样按居中处理（§2.2.7、表 10）。
 *
 * @param x            窗口左上角横坐标；null 表示居中
 * @param y            窗口左上角纵坐标；null 表示居中
 * @param width        窗口宽度，≥ {@value #MIN_WIDTH}
 * @param height       窗口高度，≥ {@value #MIN_HEIGHT}
 * @param maximized    是否最大化
 * @param historySplit P3 列表与摘要的分隔比例，{@value #MIN_SPLIT}～{@value #MAX_SPLIT}
 */
public record WindowState(Double x, Double y, int width, int height, boolean maximized, double historySplit) {

    public static final int MIN_WIDTH = 960;
    public static final int MIN_HEIGHT = 640;
    public static final int DEFAULT_WIDTH = 1280;
    public static final int DEFAULT_HEIGHT = 800;
    public static final double MIN_SPLIT = 0.3;
    public static final double MAX_SPLIT = 0.8;
    public static final double DEFAULT_SPLIT = 0.65;

    /**
     * 持久化时的宽度上限。设计文档只写了"≥ 960"，但手工改坏的文件不该让窗口大到点不到关闭按钮，
     * 超出这个值的按默认尺寸处理。
     */
    public static final int MAX_WIDTH = 20000;
    public static final int MAX_HEIGHT = 20000;

    public WindowState {
        if (width < MIN_WIDTH || width > MAX_WIDTH) {
            throw new IllegalArgumentException("窗口宽度超出允许范围 [" + MIN_WIDTH + ", " + MAX_WIDTH + "]：" + width);
        }
        if (height < MIN_HEIGHT || height > MAX_HEIGHT) {
            throw new IllegalArgumentException("窗口高度超出允许范围 [" + MIN_HEIGHT + ", " + MAX_HEIGHT + "]：" + height);
        }
        if (!Double.isFinite(historySplit) || historySplit < MIN_SPLIT || historySplit > MAX_SPLIT) {
            throw new IllegalArgumentException(
                    "分隔比例超出允许范围 [" + MIN_SPLIT + ", " + MAX_SPLIT + "]：" + historySplit);
        }
    }

    /** 首次启动：默认尺寸、居中、不最大化、分隔比例 0.65。 */
    public static WindowState defaults() {
        return new WindowState(null, null, DEFAULT_WIDTH, DEFAULT_HEIGHT, false, DEFAULT_SPLIT);
    }

    /**
     * 把分隔比例收进允许范围。
     *
     * <p>界面上的分隔条可以拖到 0.3 以下（§2.1 的窄窗口布局把两栏的最小宽度放开到 0），
     * 直接拿这个值构造 {@code WindowState} 会在关窗时抛异常、连带窗口状态与浏览目录都写不进去。
     * 持久化前统一经过这里；读不到有效数字时按默认值处理。
     */
    public static double clampSplit(double split) {
        if (!Double.isFinite(split)) {
            return DEFAULT_SPLIT;
        }
        return Math.max(MIN_SPLIT, Math.min(MAX_SPLIT, split));
    }

    /** 是否记录了可用的坐标（两个坐标都非 null 且有限）。 */
    public boolean hasPosition() {
        return x != null && y != null && Double.isFinite(x) && Double.isFinite(y);
    }
}
