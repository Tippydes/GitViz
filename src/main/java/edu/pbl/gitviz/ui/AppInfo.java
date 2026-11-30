package edu.pbl.gitviz.ui;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

/**
 * 程序的基本信息与"在文件管理器中打开目录"。
 */
public final class AppInfo {

    /** 与 pom.xml 的 project.version 保持一致；只用于 P1 底部显示。 */
    public static final String VERSION = "0.1.0-SNAPSHOT";

    private AppInfo() {
    }

    /**
     * 打开系统文件管理器（§2.2.1 ⑤：点击数据目录位置）。失败时静默忽略——
     * 这只是便利功能，不应因为某个桌面环境不支持而影响程序。
     */
    public static void openInFileManager(Path directory) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(directory.toFile());
                return;
            }
        } catch (IOException | RuntimeException ignored) {
            // 退回到下面的平台命令
        }
        try {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (os.contains("windows")) {
                new ProcessBuilder("explorer.exe", directory.toString()).start();
            } else if (os.contains("mac")) {
                new ProcessBuilder("open", directory.toString()).start();
            } else {
                new ProcessBuilder("xdg-open", directory.toString()).start();
            }
        } catch (IOException | RuntimeException ignored) {
            // 打不开就算了，用户可以自己按路径去找
        }
    }
}
