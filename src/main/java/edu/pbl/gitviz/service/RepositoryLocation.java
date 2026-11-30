package edu.pbl.gitviz.service;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 一次“只问位置、不建会话”的检查结果：仓库根目录、根提交哈希与提交数。
 *
 * <p>用于 P1 的“重新定位”（§2.2.1 ④）：用户选一个新文件夹后，程序先确认它是 Git 仓库并取得
 * 根提交哈希，再与记录中保存的值比较，决定是直接改路径还是先请用户确认。
 *
 * @param root           规范化后的仓库根目录
 * @param rootCommitHash 没有父提交的最早一条提交；空仓库为 null
 * @param commitCount    提交数；空仓库为 0
 */
public record RepositoryLocation(Path root, String rootCommitHash, int commitCount) {

    public RepositoryLocation {
        Objects.requireNonNull(root, "root");
        if (commitCount < 0) {
            throw new IllegalArgumentException("commitCount 不能为负: " + commitCount);
        }
    }

    /** 仓库是否已经有提交。空仓库没有根提交，无法用它判断是不是同一个仓库。 */
    public boolean hasCommits() {
        return rootCommitHash != null;
    }
}
