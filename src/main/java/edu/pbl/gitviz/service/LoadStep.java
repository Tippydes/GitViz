package edu.pbl.gitviz.service;

/**
 * "打开仓库"流程（§2.3.2）在 P2 中列出的步骤。声明顺序就是执行顺序，所以 {@code ordinal()} 同时表示"第几步"。
 *
 * <p>P2 按 {@code values()} 逐行画出步骤清单，界面层不需要知道共有几步。
 */
public enum LoadStep {

    /** 校验路径与 Git 环境：路径存在且是文件夹；git 可执行且版本 ≥ 2.31（§2.3.2①）。 */
    VALIDATE,

    /** 确认 Git 仓库并定位根目录：{@code rev-parse --show-toplevel}（§2.3.2①）。 */
    LOCATE_ROOT,

    /**
     * 检查缓存：读 meta.json 判定命中还是需要全量构建；命中时顺便把两个 CSV 读进来（§2.3.2②）。
     * 这一步的结论会写进 P2 的步骤行，让用户明白这次为什么快或慢。
     */
    CACHE_CHECK,

    /** 读取提交：先数总数，再逐条读取（§2.3.2②）；缓存命中时改为从缓存读。 */
    READ_COMMITS,

    /** 写入缓存与仓库记录：缓存写完才写 repositories.json（§2.3.2②③）。 */
    WRITE_CACHE
}
