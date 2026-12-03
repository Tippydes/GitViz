package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.RepositoryRecord;

/**
 * P1 最近仓库列表上的操作（§2.2.1 ④）。界面只负责发指令，具体流程放在 {@link MainWindow}：
 * 它持有窗口、服务层与后台线程，能弹出输入框和 P9。
 */
interface RecentRepoActions {

    /** 打开（双击或右键"打开"）。 */
    void open(RepositoryRecord record);

    /** 置顶 / 取消置顶，立即写盘。 */
    void setPinned(RepositoryRecord record, boolean pinned);

    /** 重命名：弹出输入框，只改显示名称，不影响磁盘上的文件夹。 */
    void rename(RepositoryRecord record);

    /** 重新定位：选择新位置、校验仓库并比较根提交哈希。 */
    void relocate(RepositoryRecord record);

    /** 从列表移除：弹出 P9 确认框，由用户选择"保留书签与方案"或"一并删除"（T24）。 */
    void remove(RepositoryRecord record);
}
