package edu.pbl.gitviz.common;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * 运行平台判断。
 *
 * <p>放在 {@code common} 包，是因为持久化层与界面层都要用到它：持久化层用它决定路径比较是否忽略大小写，
 * 界面层用它决定用什么命令打开文件管理器、如何读取系统的深色模式偏好。放在任何一层都会让另一层产生反向依赖。
 */
public final class Platform {

    private static final String OS_NAME = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);

    /** 读取系统偏好时最多等多久；读不到就按浅色处理，不能让启动卡在这里。 */
    private static final Duration THEME_PROBE_TIMEOUT = Duration.ofSeconds(3);

    private Platform() {
    }

    public static boolean isWindows() {
        return OS_NAME.contains("windows");
    }

    public static boolean isMac() {
        return OS_NAME.contains("mac");
    }

    /**
     * 系统是否正在使用深色模式（§2.2.7 ① 的"跟随系统"）。
     *
     * <p>会启动一个短小的系统命令（Windows 的 {@code reg query}、macOS 的 {@code defaults read}），
     * 因此<b>必须在后台线程调用</b>。无法判断时返回 empty，调用方按浅色处理。
     */
    public static Optional<Boolean> prefersDarkTheme() {
        try {
            if (isWindows()) {
                return readWindowsAppsUseLightTheme()
                        .map(light -> !light);
            }
            if (isMac()) {
                String style = runCommand("defaults", "read", "-g", "AppleInterfaceStyle");
                return Optional.of(style != null && style.strip().equalsIgnoreCase("Dark"));
            }
        } catch (IOException | RuntimeException e) {
            // 注册表被策略禁用、命令不存在、超时：都按"无法判断"处理，不打扰用户
            return Optional.empty();
        }
        return Optional.empty();
    }

    /**
     * {@code AppsUseLightTheme} 为 1 表示浅色、0 表示深色。
     * 输出形如 {@code "AppsUseLightTheme    REG_DWORD    0x1}。
     */
    private static Optional<Boolean> readWindowsAppsUseLightTheme() throws IOException {
        String output = runCommand("reg", "query",
                "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
                "/v", "AppsUseLightTheme");
        if (output == null) {
            return Optional.empty();
        }
        int marker = output.indexOf("0x");
        if (marker < 0 || marker + 2 >= output.length()) {
            return Optional.empty();
        }
        String hex = output.substring(marker + 2).strip().split("\\s+")[0];
        try {
            return Optional.of(Integer.parseInt(hex, 16) != 0);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** 运行一个命令并返回标准输出；超时或无法启动时返回 null。 */
    private static String runCommand(String... command) throws IOException {
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .start();
        try {
            if (!process.waitFor(THEME_PROBE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                return null;
            }
            if (process.exitValue() != 0) {
                return null;
            }
            return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            return null;
        }
    }
}
