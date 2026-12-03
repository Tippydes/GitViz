package edu.pbl.gitviz.service;

import java.util.Locale;

/**
 * 分析缓存占用（#19、§2.2.7 ④）：设置页"当前缓存占用"的显示口径。
 *
 * <p>界面只负责把 {@link #describe()} 显示出来，计算与措辞都在服务层：与 {@link CacheStatus} 一样，
 * "缓存有多少"属于这一层的知识，界面不必知道单位怎么选、没有缓存时该怎么说。
 *
 * @param repos 缓存目录个数
 * @param bytes 这些目录占用的字节数
 */
public record CacheUsage(int repos, long bytes) {

    private static final long KB = 1024L;
    private static final long MB = KB * 1024L;
    private static final long GB = MB * 1024L;

    public CacheUsage {
        if (repos < 0 || bytes < 0) {
            throw new IllegalArgumentException("缓存占用不能为负数：repos=" + repos + ", bytes=" + bytes);
        }
    }

    /** 没有缓存目录（首次启动或刚清除过）。 */
    public boolean isEmpty() {
        return repos == 0;
    }

    /** 设置页的一行文字，例如"共 12.3 MB（3 个仓库）"；没有缓存时是"没有缓存"。 */
    public String describe() {
        if (repos == 0) {
            return "没有缓存";
        }
        return "共 " + formatBytes(bytes) + "（" + repos + " 个仓库）";
    }

    /**
     * 字节数的可读写法：小于 1 KB 显示整数 B，其余保留一位小数（KB / MB / GB）。
     *
     * <p>用 {@link Locale#ROOT}：中文界面上仍然是"12.3 MB"，不会因为系统区域出现逗号小数点。
     */
    public static String formatBytes(long bytes) {
        if (bytes < KB) {
            return bytes + " B";
        }
        if (bytes < MB) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / (double) KB);
        }
        if (bytes < GB) {
            return String.format(Locale.ROOT, "%.1f MB", bytes / (double) MB);
        }
        return String.format(Locale.ROOT, "%.1f GB", bytes / (double) GB);
    }
}
