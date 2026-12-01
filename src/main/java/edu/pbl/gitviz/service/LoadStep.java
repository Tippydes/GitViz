package edu.pbl.gitviz.service;

/**
 * "打开仓库"流程（§2.3.2）在 P2 中列出的步骤。声明顺序就是执行顺序，所以 {@code ordinal()} 同时表示"第几步"。
 *
 * <p>本 ticket 只有三步；#13 会在"读取提交"前后加入"检查缓存""写入缓存与仓库记录"，届时同样按执行顺序插入，
 * 界面层不需要改：P2 按 {@code values()} 逐行画出步骤清单。
 */
public enum LoadStep {

    /** 校验路径与 Git 环境：路径存在且是文件夹；git 可执行且版本 ≥ 2.31（§2.3.2①）。 */
    VALIDATE,

    /** 确认 Git 仓库并定位根目录：{@code rev-parse --show-toplevel}（§2.3.2①）。 */
    LOCATE_ROOT,

    /** 读取提交：先数总数，再逐条读取（§2.3.2②）。 */
    READ_COMMITS
}
