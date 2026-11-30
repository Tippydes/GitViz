package edu.pbl.gitviz.service.git;

/**
 * 检测到的 Git 环境：用哪个可执行文件、它是哪个版本。
 *
 * <p>对应 §2.2.1 的"Git 环境状态"胶囊和 §2.3.2 校验阶段的第二步"Git 是否可执行"。
 *
 * @param executable git 可执行文件（默认 {@code "git"}，表示从 PATH 查找；也可以是绝对路径）
 * @param version    版本号
 */
public record GitEnvironment(String executable, GitVersion version) {

    public GitEnvironment {
        if (executable == null || executable.isBlank()) {
            throw new IllegalArgumentException("executable 不能为空");
        }
        if (version == null) {
            throw new IllegalArgumentException("version 不能为空");
        }
    }

    /** 版本是否满足程序要求（≥ 2.31）。 */
    public boolean isSupported() {
        return version.isSupported();
    }
}
