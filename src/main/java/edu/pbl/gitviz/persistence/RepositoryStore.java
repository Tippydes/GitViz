package edu.pbl.gitviz.persistence;

import com.google.gson.JsonParseException;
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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * repositories.json 的内存副本与写入（§3.4.3）。
 *
 * <p>启动时一次读入，之后所有查找都在内存中进行：按 repoId 和按路径比较键各建一个 HashMap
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

    private final DataDirectory data;
    private final PersistenceExecutor executor;
    private final Clock clock;
    private final boolean writable;

    private final List<RepositoryRecord> records = new ArrayList<>();
    private final Map<String, RepositoryRecord> byPathKey = new HashMap<>();

    private RepositoryStore(DataDirectory data, PersistenceExecutor executor, Clock clock, boolean writable) {
        this.data = data;
        this.executor = executor;
        this.clock = clock;
        this.writable = writable;
    }

    /**
     * 读取数据目录中的 repositories.json；文件不存在时视为空列表（首次启动）。
     *
     * @throws IOException 文件存在但无法读取或解析。此时调用方应进入只读模式，避免覆盖用户数据
     */
    public static RepositoryStore load(DataDirectory data, PersistenceExecutor executor, Clock clock)
            throws IOException {
        RepositoryStore store = new RepositoryStore(data, executor, clock, true);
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

    /** 不读取文件、也不写盘的空存储；用于数据文件损坏时的只读运行（损坏恢复由 #5 实现）。 */
    public static RepositoryStore readOnly(DataDirectory data, PersistenceExecutor executor, Clock clock) {
        return new RepositoryStore(data, executor, clock, false);
    }

    /** 全部记录（含已归档的），顺序与文件中的一致。调用方拿到的是只读副本。 */
    public List<RepositoryRecord> records() {
        return List.copyOf(records);
    }

    public boolean writable() {
        return writable;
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
        int index = indexOfRepoId(record.repoId());
        if (index >= 0) {
            RepositoryRecord previous = records.get(index);
            byPathKey.remove(pathKey(previous.repoPath()));
            records.set(index, record);
        } else {
            records.add(record);
        }
        indexPath(record);
        if (writable) {
            save();
        }
    }

    /**
     * 把内存中的完整数据序列化成字符串快照，交给写线程整文件重写。在调用线程（JavaFX 应用线程）上序列化。
     */
    public synchronized void save() {
        FileFormat format = new FileFormat();
        format.repositories = new ArrayList<>(records);
        executor.submit(data.repositoriesFile(), GitVizJson.toJson(format));
    }

    /** 路径比较键：绝对化、规范化；Windows 下再转小写（路径不区分大小写）。 */
    public static String pathKey(Path path) {
        String key = path.toAbsolutePath().normalize().toString();
        return isWindows() ? key.toLowerCase(java.util.Locale.ROOT) : key;
    }

    private void add(RepositoryRecord record) {
        records.add(record);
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

    private int indexOfRepoId(String repoId) {
        for (int i = 0; i < records.size(); i++) {
            if (records.get(i).repoId().equals(repoId)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("windows");
    }
}
