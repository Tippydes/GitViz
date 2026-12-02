package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.RepositoryRecord;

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

    /**
     * 记录与新位置是否指同一个仓库：两边都有根提交且相同才算确定（§2.2.1 ④）。
     *
     * <p>空仓库没有根提交，单凭路径无法判断身份，所以两份都为空时也当作"不确定"，
     * 让用户确认一次——否则一条空仓库记录可以被指到任意另一个空仓库，书签和方案会跟着搬过去。
     *
     * <p>判定放在服务层而不是 {@code MainWindow}：它是"是不是同一个仓库"的业务规则，
     * 与界面无关，放这里才能脱离界面单测（#6 三轮审查）。
     */
    public boolean matchesRecord(RepositoryRecord record) {
        Objects.requireNonNull(record, "record");
        return record.rootCommitHash() != null
                && hasCommits()
                && record.rootCommitHash().equals(rootCommitHash);
    }
}
