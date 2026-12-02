package edu.pbl.gitviz.service;

import edu.pbl.gitviz.service.git.GitException;

import java.nio.file.Path;

/**
 * 打开仓库失败。带上给 P9 用的 {@link ErrorInfo}，界面不需要自己判断错误类型（T04）。
 *
 * <p>校验链上的失败（路径不存在、不是文件夹、未找到 Git、版本过低）由 {@link RepositoryLoader} 直接抛出；
 * git 命令失败则从 {@link edu.pbl.gitviz.service.git.GitException} 转换而来。
 */
public final class OpenFailure extends Exception {

    private static final long serialVersionUID = 1L;

    private final transient ErrorInfo info;

    private OpenFailure(ErrorInfo info, Throwable cause) {
        super(info.title() + "：" + info.message(), cause);
        this.info = info;
    }

    public static OpenFailure of(ErrorInfo info) {
        return new OpenFailure(info, null);
    }

    public static OpenFailure of(ErrorInfo info, Throwable cause) {
        return new OpenFailure(info, cause);
    }

    /** 把任意异常转成对应的提示。 */
    public static OpenFailure from(Throwable error, Path path) {
        return new OpenFailure(ErrorInfo.from(error, path), error);
    }

    public ErrorInfo info() {
        return info;
    }

    /**
     * 这次"失败"其实是用户点了取消（§2.3.2"取消"）。取消不是错误：不显示 P9，也不写任何记录。
     *
     * <p>界面仍然应该先看取消标志：取消与失败可能同时发生，标志更早、更明确。
     */
    public boolean isCancellation() {
        // 读取阶段由 git 命令报告取消；写缓存阶段没有 git 命令，由 LoadCancelled 表示
        return getCause() instanceof LoadCancelled
                || getCause() instanceof GitException git && git.kind() == GitException.Kind.CANCELLED;
    }
}
