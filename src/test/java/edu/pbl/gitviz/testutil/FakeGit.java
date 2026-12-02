package edu.pbl.gitviz.testutil;

import edu.pbl.gitviz.common.Platform;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 假的 git 可执行文件，用来模拟真实 git 难以稳定复现的情况（卡住不退出、版本过低等）。
 * Windows 上生成 .cmd，其他系统生成可执行的 sh 脚本。
 */
public final class FakeGit {

    private FakeGit() {
    }

    /** 启动后什么也不输出，睡 {@code seconds} 秒再退出（期间会产生一个子进程）。 */
    public static Path sleeping(Path dir, int seconds) {
        return Platform.isWindows()
                ? script(dir, "fake-git-sleep.cmd", "@echo off\r\nping -n " + (seconds + 1) + " 127.0.0.1 > nul\r\n")
                : script(dir, "fake-git-sleep.sh", "#!/bin/sh\nsleep " + seconds + "\n");
    }

    /**
     * 启动后向同目录 {@code counterFileName} 追加一行记录，并把 {@code output} 原样打印到标准输出。
     * 脚本内全部使用相对于脚本所在目录的路径（{@code %~dp0} / {@code dirname "$0"}），避免非 ASCII 临时路径编码失败。
     */
    public static Path countingOutput(Path dir, String counterFileName, String output) {
        try {
            Files.writeString(dir.resolve("fake-git-stdout.txt"), output, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return Platform.isWindows()
                ? script(dir, "fake-git-count.cmd",
                        "@echo off\r\necho call>>\"%~dp0" + counterFileName + "\"\r\n"
                                + "type \"%~dp0fake-git-stdout.txt\"\r\n")
                : script(dir, "fake-git-count.sh",
                        "#!/bin/sh\ndir=\"$(dirname \"$0\")\"\n"
                                + "echo call >> \"$dir/" + counterFileName + "\"\n"
                                + "cat \"$dir/fake-git-stdout.txt\"\n");
    }

    /**
     * 执行 {@code --version} 时输出指定内容的假 git，用来模拟"版本过低"和无法识别的版本输出。
     * 内容只能是 ASCII（进程参数和环境变量在 Linux 上按默认字符集编码）。
     */
    public static Path version(Path dir, String versionOutput) {
        return Platform.isWindows()
                ? script(dir, "fake-git-version.cmd", "@echo off\r\necho " + versionOutput + "\r\n")
                : script(dir, "fake-git-version.sh", "#!/bin/sh\nprintf '%s\\n' '" + versionOutput + "'\n");
    }

    /**
     * 版本检测正常（回答 2.45.1），其余命令一律卡住不退出。用来验证"读取提交历史时超时"
     * 这一条：它必须发生在通过版本校验之后，否则会被当成"未检测到 Git"。
     */
    public static Path versionThenHangs(Path dir, int seconds) {
        return Platform.isWindows()
                ? script(dir, "fake-git-hang.cmd",
                        "@echo off\r\n"
                                + "echo %* | findstr /C:\"--version\" > nul\r\n"
                                + "if not errorlevel 1 (\r\n"
                                + "  echo git version 2.45.1\r\n"
                                + "  exit /b 0\r\n"
                                + ")\r\n"
                                + "ping -n " + (seconds + 1) + " 127.0.0.1 > nul\r\n")
                : script(dir, "fake-git-hang.sh",
                        "#!/bin/sh\n"
                                + "case \"$*\" in\n"
                                + "  *--version*) echo 'git version 2.45.1'; exit 0 ;;\n"
                                + "esac\n"
                                + "sleep " + seconds + "\n");
    }

    /**
     * 版本检测正常（回答 2.45.1），其余命令一直往 {@code dir/heartbeatFileName} 里追加内容，直到被杀掉。
     * 用来验证取消后 git 子进程确实结束了：取消之后心跳文件不再变大。
     *
     * <p>只接受文件名而不是绝对路径：脚本内容按 ASCII 写入，绝对路径里的中文目录名会在生成脚本时
     * 抛出 {@code UnmappableCharacterException}（中文 Windows 的用户名就是中文）。脚本用
     * {@code %~dp0} / {@code dirname "$0"} 拼出自己所在目录，和 {@link #countingOutput} 一样只写 ASCII。
     */
    public static Path versionThenBeats(Path dir, String heartbeatFileName) {
        return Platform.isWindows()
                ? script(dir, "fake-git-beat.cmd",
                        "@echo off\r\n"
                                + "echo %* | findstr /C:\"--version\" > nul\r\n"
                                + "if not errorlevel 1 (\r\n"
                                + "  echo git version 2.45.1\r\n"
                                + "  exit /b 0\r\n"
                                + ")\r\n"
                                + ":beat\r\n"
                                + "echo .>> \"%~dp0" + heartbeatFileName + "\"\r\n"
                                + "ping -n 2 127.0.0.1 > nul\r\n"
                                + "goto beat\r\n")
                : script(dir, "fake-git-beat.sh",
                        "#!/bin/sh\n"
                                + "case \"$*\" in\n"
                                + "  *--version*) echo 'git version 2.45.1'; exit 0 ;;\n"
                                + "esac\n"
                                + "dir=\"$(dirname \"$0\")\"\n"
                                + "while :; do printf '.' >> \"$dir/" + heartbeatFileName + "\"; sleep 1; done\n");
    }

    /**
     * 执行任意命令时向 stderr 输出指定 ASCII 文本并以给定退出码返回，用来模拟非零退出伴随 warning 的情形。
     */
    public static Path exitWithStderr(Path dir, int exitCode, String stderrLine) {
        return Platform.isWindows()
                ? script(dir, "fake-git-exit.cmd",
                        "@echo off\r\necho " + stderrLine + " 1>&2\r\nexit /b " + exitCode + "\r\n")
                : script(dir, "fake-git-exit.sh",
                        "#!/bin/sh\nprintf '%s\\n' '" + stderrLine + "' >&2\nexit " + exitCode + "\n");
    }

    /**
     * 把看到的语言相关变量打印成一行：{@code LC_ALL=[..] LC_MESSAGES=[..] LANGUAGE=[..]}。
     * 用来验证 git 的消息语言被固定成英文，同时 {@code LC_ALL} 没有被传下去（否则字符集会被一起降级）。
     */
    public static Path echoingLanguage(Path dir) {
        return Platform.isWindows()
                ? script(dir, "fake-git-lang.cmd",
                        "@echo off\r\necho LC_ALL=[%LC_ALL%] LC_MESSAGES=[%LC_MESSAGES%] LANGUAGE=[%LANGUAGE%]\r\n")
                : script(dir, "fake-git-lang.sh", "#!/bin/sh\n"
                        + "printf 'LC_ALL=[%s] LC_MESSAGES=[%s] LANGUAGE=[%s]\\n' "
                        + "\"${LC_ALL-}\" \"${LC_MESSAGES-}\" \"${LANGUAGE-}\"\n");
    }

    private static Path script(Path dir, String name, String content) {
        try {
            Path file = dir.resolve(name);
            Files.writeString(file, content, StandardCharsets.US_ASCII);
            if (!file.toFile().setExecutable(true)) {
                throw new IOException("无法设为可执行：" + file);
            }
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
