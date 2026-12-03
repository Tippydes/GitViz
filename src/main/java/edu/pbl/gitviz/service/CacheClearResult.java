package edu.pbl.gitviz.service;

/**
 * "清除全部缓存"的结果（#19、§3.6⑤）。
 *
 * <p>{@link #notRun()} 与"删了 0 个仓库"是两件事：前者表示这次根本没有执行（只读模式、
 * 写线程已关闭或程序正在退出），界面要说明"未能清除"，不能显示成"已清除"。
 *
 * @param repos   删除的仓库目录数
 * @param bytes   这些目录原本占用的字节数
 * @param skipped 没有执行
 */
public record CacheClearResult(int repos, long bytes, boolean skipped) {

    public CacheClearResult {
        if (repos < 0 || bytes < 0) {
            throw new IllegalArgumentException("清除结果不能为负数：repos=" + repos + ", bytes=" + bytes);
        }
    }

    public static CacheClearResult notRun() {
        return new CacheClearResult(0, 0, true);
    }
}
