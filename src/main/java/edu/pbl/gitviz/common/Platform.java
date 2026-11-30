package edu.pbl.gitviz.common;

import java.util.Locale;

/**
 * 运行平台判断。
 *
 * <p>放在 {@code common} 包，是因为持久化层与界面层都要用到它：持久化层用它决定路径比较是否忽略大小写，
 * 界面层用它决定用什么命令打开文件管理器。放在任何一层都会让另一层产生反向依赖。
 */
public final class Platform {

    private static final String OS_NAME = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);

    private Platform() {
    }

    public static boolean isWindows() {
        return OS_NAME.contains("windows");
    }

    public static boolean isMac() {
        return OS_NAME.contains("mac");
    }

    public static boolean isLinux() {
        return !isWindows() && !isMac();
    }
}
