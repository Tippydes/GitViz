package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.common.Platform;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Path;

/**
 * 在系统文件管理器中打开目录（§2.2.1 ⑤：点击 P1 底部的数据目录位置）。
 *
 * <p>不保证成功：某个桌面环境不支持时静默忽略即可，这只是便利功能。调用方应在后台线程执行，
 * 避免启动进程时阻塞界面（§1.2 界面不卡顿）。
 */
final class FileManager {

    private FileManager() {
    }

    static void open(Path directory) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(directory.toFile());
                return;
            }
        } catch (IOException | RuntimeException ignored) {
            // 退回到下面的平台命令
        }
        try {
            if (Platform.isWindows()) {
                new ProcessBuilder("explorer.exe", directory.toString()).start();
            } else if (Platform.isMac()) {
                new ProcessBuilder("open", directory.toString()).start();
            } else {
                new ProcessBuilder("xdg-open", directory.toString()).start();
            }
        } catch (IOException | RuntimeException ignored) {
            // 打不开就算了，用户可以自己按路径去找
        }
    }
}
