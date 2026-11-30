package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.AuthorTime;
import edu.pbl.gitviz.model.CommitRecord;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * 测试用的提交构造器：{@link CommitFilterTest} 与 {@link FilterStateTest} 共用。
 *
 * <p>参数顺序固定为（哈希、作者名、邮箱、提交说明、时间）。以前两个类各写一份，
 * 且"提交说明"和"作者名"的位置正好相反，改测试时很容易把两者写反。
 */
final class TestCommits {

    private TestCommits() {
    }

    static CommitRecord commit(String hash, String authorName, String email, String subject, String isoTime) {
        return commit(hash, authorName, email, subject, isoTime, 1);
    }

    /**
     * @param parentCount 父提交数量：2 表示合并提交，0 表示根提交
     */
    static CommitRecord commit(String hash, String authorName, String email, String subject, String isoTime,
                               int parentCount) {
        List<String> parents = IntStream.range(0, parentCount)
                .mapToObj(i -> String.format("%040x", 999_000 + i))
                .toList();
        return new CommitRecord(hash, parents, authorName, email, authorTime(isoTime), subject, List.of());
    }

    /** 时间未知（1970 年以前）的提交传 {@code null}。 */
    static Optional<AuthorTime> authorTime(String isoTime) {
        if (isoTime == null) {
            return Optional.empty();
        }
        OffsetDateTime time = OffsetDateTime.parse(isoTime);
        return Optional.of(new AuthorTime(time.toEpochSecond(), time.getOffset().getTotalSeconds() / 60));
    }
}
