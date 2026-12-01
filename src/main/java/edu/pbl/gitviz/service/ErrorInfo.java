package edu.pbl.gitviz.service;

import edu.pbl.gitviz.service.git.GitException;
import edu.pbl.gitviz.service.git.GitVersion;

import java.nio.file.AccessDeniedException;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 打开仓库失败时交给 P9 的数据（T04 的 ErrorInfo）：错误类型、给初学者看的中文说明、出错的路径、
 * 可复制的技术详情，以及可以提供的操作（§2.2.6 表 3）。
 *
 * <p>不可变，在后台线程产生、在 JavaFX 应用线程显示（§2.3.3）。
 */
public record ErrorInfo(
        ErrorType type,
        String title,
        String message,
        String pathText,
        String commandText,
        int exitCode,
        String rawOutput,
        List<ErrorAction> actions) {

    public static final String SAFE_DIRECTORY_PREFIX = "git config --global --add safe.directory ";

    /**
     * git 在 dubious ownership 的 stderr 里写出的仓库根目录：
     * {@code fatal: detected dubious ownership in repository at '/data/repo'}。
     *
     * <p>按行尾匹配，而不是"到第一个单引号为止"：仓库路径本身可能含 {@code '}（如 {@code /data/Bob's repo}），
     * 那样会截成 {@code /data/Bob}，显示与实际都错（safe.directory 也会写成错的目录）。
     */
    private static final Pattern REPOSITORY_IN_MESSAGE =
            Pattern.compile("in repository at '(.+)'\\s*$", Pattern.MULTILINE);

    public ErrorInfo {
        if (type == null || title == null || message == null) {
            throw new IllegalArgumentException("type、title、message 不能为空");
        }
        actions = List.copyOf(actions);
    }

    /** 路径不存在（表 3 第一行）。 */
    public static ErrorInfo missingPath(Path path) {
        return missingPath(path, null);
    }

    /**
     * 路径不存在，{@code cause} 放进技术详情。
     *
     * <p>没有"权限不足"或"不是仓库"这些明确原因的文件系统错误（例如把文件当成目录的
     * {@code readme.txt/sub}）也归到这里：它提供的"重新选择"才是用户该做的事，
     * 说成"读取提交历史失败，仓库可能损坏"会把人引向错误的方向。
     */
    public static ErrorInfo missingPath(Path path, Throwable cause) {
        GitFields git = GitFields.of(cause);
        return new ErrorInfo(ErrorType.PATH_MISSING,
                "找不到这个文件夹",
                "路径不存在：这个文件夹可能已经被移动、重命名或删除。\n\n"
                        + "请确认输入的路径是否正确；如果是最近打开过的仓库，可以重新选择它现在的位置。",
                text(path), git.command(), git.exitCode(), git.output(),
                List.of(ErrorAction.RESELECT, ErrorAction.CLOSE));
    }

    /**
     * 这个路径来自最近仓库记录：在“重新选择”之外再提供“重新定位…”，让被移动过的仓库
     * 直接指到新位置，书签与方案都保留（§2.2.6 表 3 第一行）。
     *
     * <p>只对“路径不存在”生效；其他错误类型原样返回。
     */
    public ErrorInfo withRelocateAction() {
        if (type != ErrorType.PATH_MISSING || actions.contains(ErrorAction.RELOCATE)) {
            return this;
        }
        List<ErrorAction> withRelocate = new ArrayList<>(actions);
        withRelocate.add(withRelocate.size() - 1, ErrorAction.RELOCATE);
        return new ErrorInfo(type, title,
                message + "\n\n如果这个仓库只是被移动了，可以点“重新定位…”选择它现在的位置。",
                pathText, commandText, exitCode, rawOutput, withRelocate);
    }

    /** 路径框里的文字无法解析成路径（例如含有非法字符），按"路径不存在"提示。 */
    public static ErrorInfo invalidPath(String text) {
        return new ErrorInfo(ErrorType.PATH_MISSING,
                "路径格式不正确",
                "无法把这个输入识别为路径，请检查是否有多余的字符，或直接点“重新选择…”从文件夹列表中选。\n\n"
                        + "输入的路径：" + text,
                text, null, -1, null,
                List.of(ErrorAction.RESELECT, ErrorAction.CLOSE));
    }

    /** 选中的是文件而不是文件夹（表 3 第二行）。 */
    public static ErrorInfo notDirectory(Path path) {
        return new ErrorInfo(ErrorType.NOT_A_DIRECTORY,
                "请选择文件夹",
                "你选择的是一个文件，而不是文件夹。\n\n"
                        + "Git 仓库是一个文件夹，请选择存放仓库的那个文件夹，或把它拖到欢迎页的虚线框里。",
                text(path), null, -1, null,
                List.of(ErrorAction.RESELECT, ErrorAction.CLOSE));
    }

    /** 未找到 Git（表 3 第三行）。 */
    public static ErrorInfo gitMissing(Path path, GitException cause) {
        GitFields git = GitFields.of(cause);
        return new ErrorInfo(ErrorType.GIT_MISSING,
                "未检测到 Git",
                "读取提交历史需要 Git，但程序在系统的 PATH 中找不到 git 命令。\n\n"
                        + "解决方法：从 https://git-scm.com/downloads 下载并安装 Git，"
                        + "安装时保持默认的“将 Git 加入 PATH”选项，然后重新打开本程序。\n"
                        + "如果已经安装过，可以在设置中指定 git 所在的路径。",
                text(path), git.command(), git.exitCode(), git.output(),
                List.of(ErrorAction.OPEN_SETTINGS, ErrorAction.CLOSE));
    }

    /** Git 版本过低（表 3 第三行）。 */
    public static ErrorInfo gitTooOld(GitVersion version, Path path) {
        return new ErrorInfo(ErrorType.GIT_TOO_OLD,
                "Git 版本过低",
                "程序需要 Git 2.31 或更高版本，当前检测到的是 " + version + "。\n\n"
                        + "旧版本缺少读取合并提交所需的选项，读出的历史会不完整。"
                        + "请从 https://git-scm.com/downloads 升级 Git，"
                        + "或在设置中指定较新版本 git 所在的路径。",
                text(path), null, -1, null,
                List.of(ErrorAction.OPEN_SETTINGS, ErrorAction.CLOSE));
    }

    /** 不是 Git 仓库（表 3 第四行）。 */
    public static ErrorInfo notRepository(Path path, GitException cause) {
        GitFields git = GitFields.of(cause);
        return new ErrorInfo(ErrorType.NOT_A_REPOSITORY,
                "所选文件夹不是 Git 仓库",
                "该文件夹及其上级目录中都没有 .git，所以这里没有可以读取的提交历史。\n\n"
                        + "如果仓库在别的位置，请重新选择；如果这里还没有初始化仓库，"
                        + "可以先在命令行中执行 git init，完成第一次提交后再打开。",
                text(path), git.command(), git.exitCode(), git.output(),
                List.of(ErrorAction.RESELECT, ErrorAction.CLOSE));
    }

    /**
     * 仓库所有者不受信任（表 3 第五行）：只给命令，由用户自己执行。
     *
     * <p>命令用的是 git 在 stderr 里报告的仓库根目录，而不是用户选的路径。用户可能选的是子目录，
     * 而 safe.directory 必须写仓库根目录，否则复制执行后仍然会被拒绝。
     */
    public static ErrorInfo dubiousOwnership(Path path, GitException cause) {
        Path target = repositoryPathIn(cause).orElse(path);
        String command = safeDirectoryCommand(target);
        GitFields git = GitFields.of(cause);
        return new ErrorInfo(ErrorType.DUBIOUS_OWNERSHIP,
                "这个仓库的所有者不是当前用户",
                "Git 出于安全考虑，默认不读取属于其他用户的仓库"
                        + "（例如从别人的电脑拷贝来的文件夹，或从压缩包里解压出来的目录）。\n\n"
                        + "解决方法：把这个文件夹加入 Git 的 safe.directory 配置。"
                        + "这需要执行一次命令，程序不会替你修改 Git 配置：\n\n"
                        + "    " + command + "\n\n"
                        + "在命令行中执行后，再重新打开这个文件夹。",
                text(target), git.command(), git.exitCode(), git.output(),
                List.of(ErrorAction.COPY_COMMAND, ErrorAction.CLOSE));
    }

    /** 没有访问权限（表 3 第六行）。原因可能来自文件系统，也可能来自 git 自己的检查。 */
    public static ErrorInfo accessDenied(Path path, Throwable cause) {
        GitFields git = GitFields.of(cause);
        return new ErrorInfo(ErrorType.ACCESS_DENIED,
                "没有读取该文件夹的权限",
                "系统拒绝了对这个文件夹的访问。\n\n"
                        + "请检查文件夹的权限设置（右键 → 属性 → 安全），"
                        + "或者把它复制到你有权限的位置后再打开。",
                text(path), git.command(), git.exitCode(), git.output(),
                List.of(ErrorAction.CLOSE));
    }

    /** 命令失败或超时（表 3 第七行）。 */
    public static ErrorInfo commandFailed(Path path, Throwable cause) {
        String message = "Git 在执行命令时出错。可能是仓库文件损坏、磁盘读取出错，"
                + "或者仓库太大、读取超时。\n\n"
                + "可以点“重试”；如果反复失败，请复制技术详情，向老师或同学求助。";
        if (cause instanceof GitException gitError && gitError.kind() == GitException.Kind.TIMED_OUT) {
            message = "读取超时了。仓库可能非常大，或者磁盘响应很慢。\n\n"
                    + "可以点“重试”；如果一直超时，请复制技术详情，向老师或同学求助。";
        }
        GitFields git = GitFields.of(cause);
        return new ErrorInfo(ErrorType.COMMAND_FAILED,
                "读取提交历史失败",
                message,
                text(path), git.command(), git.exitCode(), git.output(),
                List.of(ErrorAction.RETRY, ErrorAction.COPY_DETAILS, ErrorAction.CLOSE));
    }

    /**
     * 按异常判断错误类型。git 失败优先看 stderr 的文本（表 3 的判定方式），文件系统异常按异常类型判断。
     */
    public static ErrorInfo from(Throwable error, Path path) {
        if (error instanceof GitException gitError) {
            return switch (gitError.kind()) {
                case START_FAILED -> gitMissing(path, gitError);
                case TIMED_OUT -> commandFailed(path, gitError);
                case NON_ZERO_EXIT -> switch (ErrorType.forGitFailure(gitError.stderr())) {
                    case DUBIOUS_OWNERSHIP -> dubiousOwnership(path, gitError);
                    case NOT_A_REPOSITORY -> notRepository(path, gitError);
                    case ACCESS_DENIED -> accessDenied(path, gitError);
                    default -> commandFailed(path, gitError);
                };
                case OUTPUT_UNREADABLE -> commandFailed(path, gitError);
                case CANCELLED -> commandFailed(path, gitError);
            };
        }
        if (error instanceof AccessDeniedException) {
            return accessDenied(path, error);
        }
        if (error instanceof NoSuchFileException) {
            return missingPath(path, error);
        }
        return commandFailed(path, error);
    }

    /** safe.directory 命令。路径转成正斜杠，Windows 上也能直接粘进 Git Bash。 */
    public static String safeDirectoryCommand(Path path) {
        return safeDirectoryCommand(path == null ? "" : path.toString());
    }

    private static String safeDirectoryCommand(String path) {
        return SAFE_DIRECTORY_PREFIX + '"' + path.replace('\\', '/') + '"';
    }

    /** 复制命令按钮要复制的内容；不是这一类错误时为 null。 */
    public String copyCommandText() {
        return type == ErrorType.DUBIOUS_OWNERSHIP && pathText != null ? safeDirectoryCommand(pathText) : null;
    }

    /**
     * 可复制的技术详情：执行的命令、退出码、git 原始输出（§2.2.6(b)）。没有可展示的内容时为 null，
     * 对话框据此隐藏"技术详情"。
     */
    public String technicalDetails() {
        StringBuilder details = new StringBuilder();
        if (commandText != null) {
            details.append("命令：").append(commandText).append('\n');
            details.append("退出码：").append(exitCode < 0 ? "无" : Integer.toString(exitCode)).append('\n');
        }
        if (rawOutput != null && !rawOutput.isBlank()) {
            details.append('\n').append(commandText != null ? "git 输出：" : "错误信息：").append('\n');
            details.append(rawOutput.strip());
        }
        return details.isEmpty() ? null : details.toString();
    }

    private static String text(Path path) {
        return path == null ? null : path.toString();
    }

    /** 从异常里取出 git 的仓库根目录；stderr 里没有这个信息时为空。 */
    private static Optional<Path> repositoryPathIn(GitException cause) {
        if (cause == null) {
            return Optional.empty();
        }
        Matcher matcher = REPOSITORY_IN_MESSAGE.matcher(cause.stderr());
        if (!matcher.find()) {
            return Optional.empty();
        }
        try {
            return Optional.of(Path.of(matcher.group(1)));
        } catch (InvalidPathException e) {
            return Optional.empty();
        }
    }

    /**
     * git 命令的三项细节：执行的命令、退出码、原始输出（§2.2.6(b)）。原因不是 {@link GitException} 时
     * 只有异常本身的文字。集中在一处提取，避免某个错误类型漏填——ACCESS_DENIED 曾经就是这样丢掉技术详情的。
     */
    private record GitFields(String command, int exitCode, String output) {

        static GitFields of(Throwable cause) {
            if (cause instanceof GitException gitError) {
                return new GitFields(gitError.commandLineText(), gitError.exitCode(), gitError.stderr());
            }
            return new GitFields(null, -1, cause == null ? null : cause.toString());
        }
    }
}
