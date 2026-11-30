package edu.pbl.gitviz.service;

import java.util.List;
import java.util.Objects;

/**
 * P5 提交详情页的导航状态（§2.2.4 ①、§2.3.1 T08～T10、§2.3.3 列表快照）。
 *
 * <p>进入 P5 时捕获当时列表的哈希快照；此后即便外部筛选条件变化，快照顺序保持稳定。
 * 若用户点击父提交链接跳到不在快照中的提交，{@link #lastInSnapshotHash} 会记住离开快照前的那条提交，
 * 以便用户点击"回到原快照提交"快速返回。
 */
public final class CommitNavigation {

    private final List<String> snapshotHashes;
    private final String currentHash;
    private final int snapshotIndex;
    private final String lastInSnapshotHash;

    private CommitNavigation(List<String> snapshotHashes, String currentHash, int snapshotIndex,
                             String lastInSnapshotHash) {
        this.snapshotHashes = snapshotHashes;
        this.currentHash = currentHash;
        this.snapshotIndex = snapshotIndex;
        this.lastInSnapshotHash = lastInSnapshotHash;
    }

    /**
     * 从 P3（或其他入口）进入 P5 时构造初始导航状态。
     *
     * @param commitHash     当前查看的提交哈希
     * @param snapshotHashes 进入时列表筛选结果的哈希快照（会做不可变拷贝）
     */
    public static CommitNavigation open(String commitHash, List<String> snapshotHashes) {
        Objects.requireNonNull(commitHash, "commitHash");
        Objects.requireNonNull(snapshotHashes, "snapshotHashes");
        List<String> snapshot = List.copyOf(snapshotHashes);
        int index = snapshot.indexOf(commitHash);
        String anchor = index >= 0 ? commitHash : (snapshot.isEmpty() ? null : snapshot.get(0));
        return new CommitNavigation(snapshot, commitHash, index, anchor);
    }

    public String currentHash() {
        return currentHash;
    }

    public List<String> snapshotHashes() {
        return snapshotHashes;
    }

    public boolean isInSnapshot() {
        return snapshotIndex >= 0;
    }

    public String positionText() {
        if (isInSnapshot()) {
            return "第 " + (snapshotIndex + 1) + " / " + snapshotHashes.size() + " 条";
        }
        return "不在当前筛选中（快照共 " + snapshotHashes.size() + " 条）";
    }

    public boolean canPrevious() {
        return isInSnapshot() && snapshotIndex > 0;
    }

    public boolean canNext() {
        return isInSnapshot() && snapshotIndex < snapshotHashes.size() - 1;
    }

    public CommitNavigation previous() {
        if (!canPrevious()) {
            throw new IllegalStateException("已经是第一条，没有上一条提交");
        }
        int targetIndex = snapshotIndex - 1;
        String targetHash = snapshotHashes.get(targetIndex);
        return new CommitNavigation(snapshotHashes, targetHash, targetIndex, targetHash);
    }

    public CommitNavigation next() {
        if (!canNext()) {
            throw new IllegalStateException("已经是最后一条，没有下一条提交");
        }
        int targetIndex = snapshotIndex + 1;
        String targetHash = snapshotHashes.get(targetIndex);
        return new CommitNavigation(snapshotHashes, targetHash, targetIndex, targetHash);
    }

    /**
     * 跳转到任意提交（如点击父提交链接 T10）。目标在快照内时同步更新位置与返回锚点；
     * 不在快照内时保留原来的返回锚点，方便后续"回到原快照提交"。
     */
    public CommitNavigation jumpToCommit(String targetHash) {
        Objects.requireNonNull(targetHash, "targetHash");
        int targetIndex = snapshotHashes.indexOf(targetHash);
        String anchor = targetIndex >= 0 ? targetHash : lastInSnapshotHash;
        return new CommitNavigation(snapshotHashes, targetHash, targetIndex, anchor);
    }

    public boolean canReturnToSnapshot() {
        return !isInSnapshot() && lastInSnapshotHash != null;
    }

    public CommitNavigation returnToSnapshot() {
        if (!canReturnToSnapshot()) {
            throw new IllegalStateException("当前已在快照中，或没有可返回的快照提交");
        }
        int targetIndex = snapshotHashes.indexOf(lastInSnapshotHash);
        return new CommitNavigation(snapshotHashes, lastInSnapshotHash, targetIndex, lastInSnapshotHash);
    }
}
