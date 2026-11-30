package edu.pbl.gitviz.service;

import java.util.Locale;

/**
 * 打开仓库时可能遇到的错误类型（§2.2.6 表 3）。表 3 中的"本地数据文件损坏"不弹窗，由 #5 处理，故不在此列。
 */
public enum ErrorType {

    /** 路径不存在：文件夹可能已被移动或删除。 */
    PATH_MISSING,
    /** 选中的是文件而不是文件夹。 */
    NOT_A_DIRECTORY,
    /** 找不到 git 可执行文件（未安装，或没有加入 PATH）。 */
    GIT_MISSING,
    /** Git 版本低于 2.31。 */
    GIT_TOO_OLD,
    /** 该目录及其上级目录中都没有 .git。 */
    NOT_A_REPOSITORY,
    /** 仓库所有者不是当前用户，git 拒绝读取（safe.directory）。 */
    DUBIOUS_OWNERSHIP,
    /** 没有读取该目录的权限。 */
    ACCESS_DENIED,
    /** 其他命令失败、超时，或输出无法解析。 */
    COMMAND_FAILED;

    /**
     * 按 git 的 stderr 文本判定失败类型（表 3 的"判定方式"一列）。界面不参与判定，
     * 因此可以用预置的 stderr 文本单测（dubious ownership 与 Permission denied 在本机难以稳定复现）。
     *
     * <p>先判断 dubious ownership：它的输出里也含有 "repository"，但问题不是"这里不是仓库"。
     */
    public static ErrorType forGitFailure(String stderr) {
        String text = stderr == null ? "" : stderr.toLowerCase(Locale.ROOT);
        if (text.contains("dubious ownership")) {
            return DUBIOUS_OWNERSHIP;
        }
        if (text.contains("not a git repository")) {
            return NOT_A_REPOSITORY;
        }
        if (text.contains("permission denied") || text.contains("access is denied")) {
            return ACCESS_DENIED;
        }
        return COMMAND_FAILED;
    }
}
