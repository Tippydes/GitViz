package edu.pbl.gitviz.model;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 持久化异常与恢复的非阻塞状态提示（§2.2.6 表 3、§3.7 表 18）。
 *
 * <p>在后台或启动阶段生成后交给界面层展示（不弹窗），本身不可变。
 *
 * @param kind                   提示类别
 * @param summary                状态栏 / 提示条短摘要
 * @param detail                 给初学者看的完整中文说明
 * @param persistent             为 true 时持续显示（如只读模式、高版本只读）；为 false 时允许关闭
 * @param offerOpenDataDirectory 是否提供“打开数据目录”入口
 * @param technicalDetails       可折叠或悬停展示的技术信息，没有时为 null
 */
public record PersistenceNotice(
        Kind kind,
        String summary,
        String detail,
        boolean persistent,
        boolean offerOpenDataDirectory,
        String technicalDetails) {

    public enum Kind {
        /** 数据目录不可写，程序处于只读模式（持续警告）。 */
        READ_ONLY_MODE,
        /** 运行期写盘失败，修改暂存内存中。 */
        WRITE_FAILED
    }

    public PersistenceNotice {
        Objects.requireNonNull(kind, "kind");
        if (summary == null || summary.isBlank()) {
            throw new IllegalArgumentException("summary 不能为空");
        }
        detail = detail == null ? "" : detail;
    }

    /** 数据目录无法创建或写入探测失败时进入只读模式的持续警告。 */
    public static PersistenceNotice readOnlyMode(Path dataDirectory, Throwable cause) {
        Objects.requireNonNull(dataDirectory, "dataDirectory");
        String tech = "数据目录：" + dataDirectory
                + (cause == null ? "" : "\n原因：" + cause);
        return new PersistenceNotice(
                Kind.READ_ONLY_MODE,
                "数据目录不可写，当前处于只读模式",
                "无法向数据目录写入文件，已有数据仍可查看；本次运行中的修改不会保存到磁盘。请检查目录权限或磁盘空间。",
                true,
                true,
                tech);
    }

    /** 运行期写盘失败的非崩溃提示。 */
    public static PersistenceNotice writeFailed(Throwable cause) {
        return new PersistenceNotice(
                Kind.WRITE_FAILED,
                "保存数据文件失败（本次修改暂未写入磁盘）",
                "写入本地数据文件时发生错误，当前内容仍保留在内存中。请检查磁盘空间、目录权限或杀毒软件占用。",
                false,
                true,
                cause == null ? null : cause.toString());
    }
}
