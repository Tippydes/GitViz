package edu.pbl.gitviz.service;

/**
 * P9 对话框可以为一种错误提供的操作（§2.2.6 表 3"提供的操作"一列）。
 */
public enum ErrorAction {

    /** 重新选择…：直接弹出目录选择器（T05）。 */
    RESELECT,
    /** 重新定位…：仓库文件夹被移动过时，把它指到新位置（§2.2.6 表 3 第一行，仅最近仓库记录）。 */
    RELOCATE,
    /** 打开设置：跳到 P8 的"Git 环境"分组（§2.2.6 表 3）。 */
    OPEN_SETTINGS,
    /** 重试：用同一个路径再读一次。 */
    RETRY,
    /** 复制命令：复制 safe.directory 命令，由用户自己执行。 */
    COPY_COMMAND,
    /** 复制详情：复制技术详情，便于向老师或同学求助。 */
    COPY_DETAILS,
    /** 关闭：什么都不做。 */
    CLOSE
}
