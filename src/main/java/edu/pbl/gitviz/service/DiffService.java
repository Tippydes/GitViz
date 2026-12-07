package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.ChangeType;
import edu.pbl.gitviz.model.DiffOptions;
import edu.pbl.gitviz.model.FileChange;
import edu.pbl.gitviz.model.FileDiff;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitException;
import edu.pbl.gitviz.service.git.GitService;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 提交说明正文与文件差异的按需读取服务（§1.3 表 1、§2.2.4 ② ④）。
 *
 * <p>提交说明正文缓存在内存中的小型 LRU 缓存（默认最多 100 条）；差异按"提交 + 文件 + 选项"
 * 缓存在另一个 LRU 里（默认约 20 份，§2.2.4 ⑤），来回切换文件时不必重复调用 git。
 * 两者都只在内存中，差异文本从不写盘（§3.1 表 6）。本类线程安全，可在后台线程中并发调用。
 */
public final class DiffService {

    public static final int DEFAULT_BODY_CACHE_CAPACITY = 100;
    public static final int DEFAULT_DIFF_CACHE_CAPACITY = 20;

    /** 用 Supplier 而不是固定实例：设置页改了 git 可执行文件后，新的调用立即生效（#18）。 */
    private final Supplier<GitService> git;
    private final Map<BodyKey, String> bodyCache;
    private final Map<BodyKey, List<FileChange>> fileChangesCache;
    private final Map<DiffKey, FileDiff> diffCache;

    public DiffService(GitService git) {
        this(git, DEFAULT_BODY_CACHE_CAPACITY, DEFAULT_DIFF_CACHE_CAPACITY);
    }

    public DiffService(GitService git, int bodyCacheCapacity) {
        this(git, bodyCacheCapacity, DEFAULT_DIFF_CACHE_CAPACITY);
    }

    /**
     * 每次调用时才取当前可用的 GitService：设置页更换 git 可执行文件后不需要重建界面与缓存。
     */
    public DiffService(Supplier<GitService> git) {
        this(git, DEFAULT_BODY_CACHE_CAPACITY, DEFAULT_DIFF_CACHE_CAPACITY);
    }

    public DiffService(GitService git, int bodyCacheCapacity, int diffCacheCapacity) {
        this(() -> git, bodyCacheCapacity, diffCacheCapacity);
    }

    public DiffService(Supplier<GitService> git, int bodyCacheCapacity, int diffCacheCapacity) {
        Objects.requireNonNull(git, "git");
        this.git = () -> Objects.requireNonNull(git.get(), "git.get()");
        this.bodyCache = lruCache(requirePositive(bodyCacheCapacity, "正文缓存容量"));
        this.fileChangesCache = lruCache(requirePositive(bodyCacheCapacity, "变更文件缓存容量"));
        this.diffCache = lruCache(requirePositive(diffCacheCapacity, "差异缓存容量"));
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

        String body = git.get().readCommitBody(key.repoRoot(), commitHash, token);
        synchronized (bodyCache) {
            bodyCache.put(key, body);
        }
        return body;
    }

    /**
     * 按需读取单条提交的文件变更列表（供阶段一后台统计尚未完成时在 P5 详情页使用）。
     */
    public List<FileChange> readCommitFileChanges(Path repoRoot, String commitHash, CancellationToken token)
            throws GitException {
        Objects.requireNonNull(repoRoot, "repoRoot");
        Objects.requireNonNull(commitHash, "commitHash");
        Objects.requireNonNull(token, "token");

        BodyKey key = new BodyKey(repoRoot.toAbsolutePath().normalize(), commitHash);
        synchronized (fileChangesCache) {
            List<FileChange> cached = fileChangesCache.get(key);
            if (cached != null) {
                return cached;
            }
        }

        List<FileChange> changes = List.copyOf(git.get().readCommitFileChanges(key.repoRoot(), commitHash, token));
        synchronized (fileChangesCache) {
            fileChangesCache.put(key, changes);
        }
        return changes;
    }

    /**
     * 读取一次提交中单个文件的差异。二进制文件直接返回二进制标记，不启动 git。
     */
    public FileDiff readFileDiff(Path repoRoot, String commitHash, FileChange change, CancellationToken token)
            throws GitException {
        return readFileDiff(repoRoot, commitHash, change, DiffOptions.DEFAULTS, token);
    }

    /**
     * 同 {@link #readFileDiff(Path, String, FileChange, CancellationToken)}，但带差异选项。
     * 缓存键包含仓库、提交、文件（含旧路径与变更类型）和两个选项，所以换选项会读到另一份结果，
     * 换回来时又能命中先前那份。
     *
     * <p>同一个键被两个线程同时请求时，可能各启动一次 git；结果相同，只是多读一次，不做额外同步。
     */
    public FileDiff readFileDiff(Path repoRoot, String commitHash, FileChange change, DiffOptions options,
                                 CancellationToken token) throws GitException {
        Objects.requireNonNull(repoRoot, "repoRoot");
        Objects.requireNonNull(commitHash, "commitHash");
        Objects.requireNonNull(change, "change");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(token, "token");

        // 二进制不产生 git 调用，结果也不值得占 20 份文本差异的缓存槽位（否则连看几个图片就会把
        // 之前读过的文本差异挤出去）。因此跳过缓存，但仍交给 GitService 返回标记：
        // "已取消就抛 CANCELLED"的约定只写在 GitService 一处，两个入口语义一致。
        if (change.binary()) {
            return git.get().readFileDiff(repoRoot.toAbsolutePath().normalize(), commitHash, change, options, token);
        }

        DiffKey key = new DiffKey(repoRoot.toAbsolutePath().normalize(), commitHash,
                change.path(), change.oldPath(), change.changeType(), options);
        synchronized (diffCache) {
            FileDiff cached = diffCache.get(key);
            if (cached != null) {
                return cached;
            }
        }

        FileDiff diff = git.get().readFileDiff(key.repoRoot(), commitHash, change, options, token);
        synchronized (diffCache) {
            diffCache.put(key, diff);
        }
        return diff;
    }

    private static int requirePositive(int capacity, String name) {
        if (capacity <= 0) {
            throw new IllegalArgumentException(name + "必须为正: " + capacity);
        }
        return capacity;
    }

    /** 按访问顺序淘汰的 LRU：{@code accessOrder=true} 让 {@code get} 也刷新顺序。 */
    private static <K, V> Map<K, V> lruCache(int capacity) {
        return new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > capacity;
            }
        };
    }

    private record BodyKey(Path repoRoot, String commitHash) {
    }

    private record DiffKey(Path repoRoot, String commitHash, String path, String oldPath,
                           ChangeType changeType, DiffOptions options) {
    }
}
