package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.CommitRecord;

import java.util.List;
import java.util.Objects;

/**
 * 列表与时间线共用的选中哈希（§2.2.2 ④⑤）：切换视图时按哈希在两份视图中定位同一条提交。
 *
 * <p>纯逻辑、不依赖 JavaFX 控件，便于测试"切换视图后选中项保持"；实际滚动由各视图自行决定。
 */
public final class ViewSelection {

    private String hash;

    /** 当前选中的完整哈希；未选中时为 {@code null}。 */
    public String hash() {
        return hash;
    }

    /** 选中一条提交（单击或显式定位都走这里）。 */
    public void select(String hash) {
        this.hash = hash;
    }

    public void clear() {
        hash = null;
    }

    /**
     * 把当前选中项按哈希解析到新的筛选结果中，供切换视图或筛选变化后复用。
     *
     * @return 仍是可见提交时返回该提交；否则清空选中并返回 {@code null}
     */
    public CommitRecord resolve(List<CommitRecord> visible) {
        Objects.requireNonNull(visible, "visible");
        if (hash == null) {
            return null;
        }
        for (CommitRecord commit : visible) {
            if (commit.hash().equals(hash)) {
                return commit;
            }
        }
        hash = null;
        return null;
    }
}
