package edu.pbl.gitviz.persistence;

import com.google.gson.JsonParseException;
import edu.pbl.gitviz.common.Platform;
import edu.pbl.gitviz.model.RepositoryRecord;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * repositories.json 的内存副本与写入（§3.4.3）。
 *
 * <p>启动时一次读入，之后所有查找都在内存中进行：按 {@code repoId} 和按路径比较键各建一个 HashMap
 * （§3.3.3 第 1 步）。仓库记录只在“打开成功”之后才 {@link #commit 提交}，所以校验失败或用户取消时
 * 不会新增也不会修改任何记录。
 *
 * <p>线程约定：{@link #commit} 与 {@link #records()} 只在 JavaFX 应用线程调用；
 * {@link #findByPath} 允许在后台线程打开仓库时调用（内部同步）。
 */
public final class RepositoryStore {

    /** repositories.json 的顶层结构。 */
    static final class FileFormat {

        int schemaVersion = GitVizJson.SCHEMA_VERSION;
        List<RepositoryRecord> repositories = new ArrayList<>();
    }

    private final Consumer<String> writeSink;
    private final Clock clock;

    /** 是否允许写盘。读不出原文件或处于只读模式时为 false：本次运行的数据只在内存里，绝不覆盖用户文件与备份。 */
    private final boolean persistent;

    private final List<RepositoryRecord> records = new ArrayList<>();
    private final Map<String, RepositoryRecord> byRepoId = new HashMap<>();
    private final Map<String, RepositoryRecord> byPathKey = new HashMap<>();

    private RepositoryStore(Consumer<String> writeSink, Clock clock, boolean persistent) {
        this.writeSink = Objects.requireNonNull(writeSink, "writeSink");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.persistent = persistent;
    }

    /**
     * 读取共享运行时中的 repositories.json；文件不存在时视为空列表，只读模式下照常读取但不写盘。
     *
     * @throws IOException 文件存在但无法读取或解析
     */
    public static RepositoryStore load(PersistenceRuntime runtime) throws IOException {
        Objects.requireNonNull(runtime, "runtime");
        DataDirectory data = runtime.dataDirectory();
        return loadFrom(data,
                content -> runtime.submitWrite(data.repositoriesFile(), content),
                runtime.clock(),
                !runtime.isReadOnly());
    }

    /**
     * 读取数据目录中的 repositories.json；文件不存在时视为空列表（首次启动）。
     *
     * @throws IOException 文件存在但无法读取或解析
     */
    public static RepositoryStore load(DataDirectory data, PersistenceExecutor executor, Clock clock)
            throws IOException {
        Objects.requireNonNull(executor, "executor");
        return loadFrom(data, content -> executor.submit(data.repositoriesFile(), content), clock, true);
    }

    private static RepositoryStore loadFrom(DataDirectory data, Consumer<String> writeSink, Clock clock,
                                            boolean persistent) throws IOException {
        RepositoryStore store = new RepositoryStore(writeSink, clock, persistent);
        Path file = data.repositoriesFile();
        if (!Files.exists(file)) {
            return store;
        }
        FileFormat format;
        try {
            format = GitVizJson.fromJson(GitVizJson.readString(file), FileFormat.class);
        } catch (JsonParseException | IllegalStateException e) {
            throw new IOException("repositories.json 无法解析：" + file, e);
        }
        if (format.repositories != null) {
            for (RepositoryRecord record : format.repositories) {
                if (record != null) {
                    store.add(record);
                }
            }
        }
        return store;
    }

    /**
     * 原文件读不出来时的内存存储：照常提供记录，但<b>永不写盘</b>。
     *
     * <p>这样程序仍能启动，又不会因为下一次打开仓库就覆写用户的 {@code repositories.json}，
     * 也不会把损坏的内容复制成 {@code .bak} 顶掉原本完好的备份。
     */
    public static RepositoryStore unsaved(PersistenceRuntime runtime) {
        Objects.requireNonNull(runtime, "runtime");
        return new RepositoryStore(content -> { }, runtime.clock(), false);
    }

    /** 全部记录（含已归档的），顺序与文件中的一致。调用方拿到的是只读副本。 */
    public List<RepositoryRecord> records() {
        return List.copyOf(records);
    }

    /** 按主键查找记录（§3.3.3 的 repoId 索引）。 */
    public synchronized Optional<RepositoryRecord> findById(String repoId) {
        return Optional.ofNullable(byRepoId.get(repoId));
    }

    /** 按规范化路径查找记录：经子目录、符号链接或大小写不同的路径打开同一个仓库，都得到同一条。 */
    public synchronized Optional<RepositoryRecord> findByPath(Path path) {
        return Optional.ofNullable(byPathKey.get(pathKey(path)));
    }

    /**
     * 计算这次打开应该落到的记录：已有记录则更新（打开次数 +1、取消归档），没有则新建一条。
     * 只返回内存中的对象，不写入文件——只有打开成功后才调用 {@link #commit}。
     *
     * @param repoRoot       已经规范化的仓库根目录
     * @param rootCommitHash 没有父提交的最早一条提交；空仓库为 null
     */
    public RepositoryRecord prepareOpen(Path repoRoot, String rootCommitHash, int commitCount) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        return findByPath(repoRoot)
                .map(existing -> existing.reopened(repoRoot, rootCommitHash, commitCount, now))
                .orElseGet(() -> RepositoryRecord.firstOpened(UUID.randomUUID(), repoRoot, rootCommitHash,
                        commitCount, now));
    }

    /**
     * 刷新（F5、T22）应该落到的记录：只更新提交数与根提交，打开次数和时间不变。
     * 找不到记录时（例如记录被手工删除）退回新建一条，保证刷新后仍能正常显示。
     */
    public RepositoryRecord prepareRefresh(Path repoRoot, String rootCommitHash, int commitCount) {
        return findByPath(repoRoot)
                .map(existing -> existing.refreshed(repoRoot, rootCommitHash, commitCount))
                .orElseGet(() -> RepositoryRecord.firstOpened(UUID.randomUUID(), repoRoot, rootCommitHash,
                        commitCount, OffsetDateTime.now(clock)));
    }

    /**
     * 把打开成功的记录合并进列表并写盘。这是“打开仓库”流程的最后一步：放在这里，
     * 才能保证只有成功打开过的仓库出现在最近列表中。
     */
    public synchronized void commit(RepositoryRecord record) {
        Objects.requireNonNull(record, "record");
        RepositoryRecord previous = byRepoId.get(record.repoId());
        if (previous != null) {
            int index = records.indexOf(previous);
            if (index >= 0) {
                records.set(index, record);
            } else {
                records.add(record);
            }
            removePathIndex(previous);
        } else {
            records.add(record);
        }
        byRepoId.put(record.repoId(), record);
        indexPath(record);
        save();
    }

    /**
     * 把内存中的完整数据序列化成字符串快照，交给写线程整文件重写。在调用线程（JavaFX 应用线程）上序列化。
     *
     * <p>由 {@link #unsaved} 创建时直接返回：原文件读不出来，写下去只会覆盖用户数据与备份。
     */
    public synchronized void save() {
        if (!persistent) {
            return;
        }
        FileFormat format = new FileFormat();
        format.repositories = new ArrayList<>(records);
        writeSink.accept(GitVizJson.toJson(format));
    }

    /** 路径比较键：绝对化、规范化；Windows 下再转小写（路径不区分大小写）。 */
    public static String pathKey(Path path) {
        String key = path.toAbsolutePath().normalize().toString();
        return Platform.isWindows() ? key.toLowerCase(Locale.ROOT) : key;
    }

    private void add(RepositoryRecord record) {
        records.add(record);
        byRepoId.put(record.repoId(), record);
        indexPath(record);
    }

    /** 建立路径索引。手工改坏的路径不影响其他记录，只是查不到。 */
    private void indexPath(RepositoryRecord record) {
        try {
            byPathKey.put(pathKey(record.repoPath()), record);
        } catch (InvalidPathException e) {
            // 路径无法解析：记录仍保留在列表中，只是无法通过路径打开
        }
    }

    /** 移除旧路径的索引；路径改坏时同样忽略。 */
    private void removePathIndex(RepositoryRecord record) {
        try {
            byPathKey.remove(pathKey(record.repoPath()));
        } catch (InvalidPathException e) {
            // 原本就没能建立索引，无需移除
        }
    }
}
