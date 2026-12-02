package edu.pbl.gitviz.service;

/**
 * 用户在"写入缓存"这一步取消（§2.3.2"取消"）。
 *
 * <p>与读取阶段由 Git 命令报告的取消（{@code GitException.Kind.CANCELLED}）是同一种情况：
 * 不是错误，不显示 P9，也不写 repositories.json。之所以单独一个类型，是因为这一步没有在跑任何
 * Git 命令，取消发生在写线程写 CSV 的过程中。
 */
final class LoadCancelled extends Exception {

    private static final long serialVersionUID = 1L;

    LoadCancelled() {
        super("写入缓存时被取消");
    }
}
