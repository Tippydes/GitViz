package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.FileChange;
import edu.pbl.gitviz.model.FileDiff;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitException;
import edu.pbl.gitviz.service.git.GitService;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 提交说明正文与文件差异的按需读取服务（§1.3 表 1、§2.2.4 ② ④）。
 *
 * <p>提交说明正文缓存在内存中的小型 LRU 缓存（默认最多 100 条），不写盘；
 * 差异文本按文件即时调用 {@link GitService#readFileDiff} 读取，二进制文件直接跳过 git 调用。
 * 本类线程安全，可在后台线程中并发调用。
 */
public final class DiffService {

    public static final int DEFAULT_BODY_CACHE_CAPACITY = 100;

    private final GitService git;
    private final Map<BodyKey, String> bodyCache;

    public DiffService(GitService git) {
        this(git, DEFAULT_BODY_CACHE_CAPACITY);
    }

    public DiffService(GitService git, int bodyCacheCapacity) {
        this.git = Objects.requireNonNull(git, "git");
        if (bodyCacheCapacity <= 0) {
            throw new IllegalArgumentException("缓存容量必须为正: " + bodyCacheCapacity);
        }
        this.bodyCache = new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<BodyKey, String> eldest) {
                return size() > bodyCacheCapacity;
            }
        };
    }

    /**
     * 读取一次提交的说明正文（不含首行标题）。命中内存缓存时直接返回，不调用 git。
     */
    public String readCommitBody(Path repoRoot, String commitHash, CancellationToken token) throws GitException {
        Objects.requireNonNull(repoRoot, "repoRoot");
        Objects.requireNonNull(commitHash, "commitHash");
        Objects.requireNonNull(token, "token");

        BodyKey key = new BodyKey(repoRoot.toAbsolutePath().normalize(), commitHash);
        synchronized (bodyCache) {
            String cached = bodyCache.get(key);
            if (cached != null) {
                return cached;
            }
        }

        String body = git.readCommitBody(key.repoRoot(), commitHash, token);
        synchronized (bodyCache) {
            bodyCache.put(key, body);
        }
        return body;
    }

    /**
     * 读取一次提交中单个文件的差异。二进制文件直接返回二进制标记，不启动 git。
     */
    public FileDiff readFileDiff(Path repoRoot, String commitHash, FileChange change, CancellationToken token)
            throws GitException {
        Objects.requireNonNull(repoRoot, "repoRoot");
        Objects.requireNonNull(commitHash, "commitHash");
        Objects.requireNonNull(change, "change");
        Objects.requireNonNull(token, "token");
        if (change.binary()) {
            return FileDiff.binary(change);
        }
        return git.readFileDiff(repoRoot.toAbsolutePath().normalize(), commitHash, change, token);
    }

    private record BodyKey(Path repoRoot, String commitHash) {
    }
}
