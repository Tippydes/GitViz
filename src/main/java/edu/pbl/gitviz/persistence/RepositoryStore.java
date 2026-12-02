package edu.pbl.gitviz.persistence;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import edu.pbl.gitviz.common.Platform;
import edu.pbl.gitviz.model.ActiveTab;
import edu.pbl.gitviz.model.RepositoryRecord;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * repositories.json 的内存副本与写入（§3.4.3）。
 *
 * <p>启动时经 {@link JsonDocumentLoader} 完成版本检查、损坏隔离与备份恢复、逐条字段校验，
 * 之后所有查找都在内存中进行：按 {@code repoId} 和按路径比较键各建一个 HashMap（§3.3.3 第 1 步）。
 * 仓库记录只在“打开成功”之后才 {@link #commit 提交}，所以校验失败或用户取消时不会新增也不会修改任何记录。
 *
 * <p>线程约定：{@link #commit} 与 {@link #update} 在写盘场景下按序调用，与 {@link #records()}、
 * {@link #findById}、{@link #findByPath} 及 {@link #save} 一同内部同步；{@link #records()} 也会被后台的
 * 失效路径检查（{@code RepositoryRegistry.findMissingRepoIds}）读取，因此允许在后台线程安全调用。
 */
public final class RepositoryStore {

    /** repositories.json 的顶层结构。 */
    static final class FileFormat {

        int schemaVersion;
        List<RepositoryRecord> repositories;

        FileFormat(int schemaVersion, List<RepositoryRecord> repositories) {
            this.schemaVersion = schemaVersion;
            this.repositories = repositories;
        }
    }

    private final Consumer<String> writeSink;
    private final Clock clock;
    private final int schemaVersion;

    /** 是否允许写盘。只读模式或文件版本高于当前程序时为 false，绝不覆盖磁盘文件与备份。 */
    private final boolean persistent;

    private final List<RepositoryRecord> records = new ArrayList<>();
    private final Map<String, RepositoryRecord> byRepoId = new HashMap<>();
    private final Map<String, RepositoryRecord> byPathKey = new HashMap<>();

    private RepositoryStore(Consumer<String> writeSink, Clock clock, int schemaVersion, boolean persistent) {
        this.writeSink = Objects.requireNonNull(writeSink, "writeSink");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.schemaVersion = schemaVersion;
        this.persistent = persistent;
    }

    /** 读取共享运行时中的 repositories.json，包含损坏恢复、备份回退、版本检查与逐条约束校验。 */
    public static RepositoryStore load(PersistenceRuntime runtime) {
        return load(runtime, GitVizJson.SCHEMA_VERSION, Map.of());
    }

    /** 供测试构造指定格式版本与迁移链验证升级和降级路径。 */
    static RepositoryStore load(PersistenceRuntime runtime, int currentVersion,
                                Map<Integer, SchemaMigration> migrations) {
        Objects.requireNonNull(runtime, "runtime");
        Path file = runtime.dataDirectory().repositoriesFile();
        JsonDocumentLoader.LoadOutcome<List<RepositoryRecord>> outcome =
                JsonDocumentLoader.load(runtime, documentSpec(file, currentVersion, migrations));
        return buildStore(outcome, content -> runtime.submitWrite(file, content), runtime.clock());
    }

    /** 直接指定目录与写线程的便捷入口（供持久化层单测使用）。 */
    public static RepositoryStore load(DataDirectory data, PersistenceExecutor executor, Clock clock) {
        Objects.requireNonNull(data, "data");
        Objects.requireNonNull(executor, "executor");
        Objects.requireNonNull(clock, "clock");
        Path file = data.repositoriesFile();
        JsonDocumentLoader.LoadOutcome<List<RepositoryRecord>> outcome = JsonDocumentLoader.load(
                clock, AppLog.disabled(), false, executor::submit, notice -> { },
                documentSpec(file, GitVizJson.SCHEMA_VERSION, Map.of()));
        return buildStore(outcome, content -> executor.submit(file, content), clock);
    }

    private static RepositoryStore buildStore(JsonDocumentLoader.LoadOutcome<List<RepositoryRecord>> outcome,
                                              Consumer<String> writeSink, Clock clock) {
        RepositoryStore store = new RepositoryStore(
                writeSink, clock, outcome.loadedSchemaVersion(), outcome.persistent());
        for (RepositoryRecord record : outcome.value()) {
            store.add(record);
        }
        return store;
    }

    private static JsonDocumentLoader.JsonDocumentSpec<List<RepositoryRecord>> documentSpec(
            Path file, int currentVersion, Map<Integer, SchemaMigration> migrations) {
        return new JsonDocumentLoader.JsonDocumentSpec<>(
                file,
                "仓库列表",
                "空列表",
                currentVersion,
                migrations,
                RepositoryStore::decodeRecords,
                List::of,
                records -> serialize(currentVersion, records),
                JsonDocumentLoader.ValidationMode.LIST
        );
    }

    private static String serialize(int schemaVersion, List<RepositoryRecord> records) {
        return GitVizJson.toJson(new FileFormat(schemaVersion, new ArrayList<>(records)));
    }

    private static List<RepositoryRecord> decodeRecords(JsonObject root, JsonDocumentLoader.DecodeContext ctx) {
        JsonElement reposEl = root.get("repositories");
        if (reposEl == null || !reposEl.isJsonArray()) {
            throw new IllegalStateException("repositories 必须是 JSON 数组");
        }
        JsonArray array = reposEl.getAsJsonArray();
        List<RepositoryRecord> loaded = new ArrayList<>(array.size());
        Set<String> seenIds = new HashSet<>();
        Set<String> seenPathKeys = new HashSet<>();

        for (int i = 0; i < array.size(); i++) {
            JsonElement item = array.get(i);
            if (!item.isJsonObject()) {
                ctx.markRecordSkipped("第 " + i + " 条不是 JSON 对象");
                continue;
            }
            try {
                RepositoryRecord record = decodeRecord(item.getAsJsonObject(), ctx);
                if (!seenIds.add(record.repoId())) {
                    throw new IllegalArgumentException("重复 repoId: " + record.repoId());
                }
                String pathKey = indexKey(record.repoPath());
                if (!seenPathKeys.add(pathKey)) {
                    seenIds.remove(record.repoId());
                    throw new IllegalArgumentException("重复路径: " + record.path());
                }
                loaded.add(record);
            } catch (IllegalArgumentException e) {
                ctx.markRecordSkipped("第 " + i + " 条无效（" + e.getMessage() + "）");
            }
        }
        return List.copyOf(loaded);
    }

    private static RepositoryRecord decodeRecord(JsonObject obj, JsonDocumentLoader.DecodeContext ctx) {
        String repoId = JsonFieldReader.requireUuid(obj, "repoId");
        String path = JsonFieldReader.requireString(obj, "path", 1, RepositoryRecord.MAX_PATH_LENGTH);
        if (path.isBlank()) {
            throw new IllegalArgumentException("path 不能为空白");
        }
        Path parsedPath = Path.of(path);
        if (!parsedPath.isAbsolute() || !parsedPath.equals(parsedPath.normalize())) {
            throw new IllegalArgumentException("path 必须是规范化的绝对路径：" + path);
        }
        String displayName = JsonFieldReader.requireString(
                obj, "displayName", 1, RepositoryRecord.MAX_DISPLAY_NAME_LENGTH);
        String rootCommitHash = JsonFieldReader.optionalString(obj, "rootCommitHash", 64);
        OffsetDateTime firstOpenedAt = JsonFieldReader.requireOffsetDateTime(obj, "firstOpenedAt");
        OffsetDateTime lastOpenedAt = JsonFieldReader.requireOffsetDateTime(obj, "lastOpenedAt");
        int openCount = JsonFieldReader.requireInt(obj, "openCount", 1, Integer.MAX_VALUE);
        int lastCommitCount = JsonFieldReader.requireInt(obj, "lastCommitCount", 0, Integer.MAX_VALUE);
        if (lastCommitCount > 0 && rootCommitHash == null) {
            throw new IllegalArgumentException("仓库有提交时 rootCommitHash 不能为空");
        }
        if (lastCommitCount == 0 && rootCommitHash != null) {
            throw new IllegalArgumentException("空仓库的 rootCommitHash 必须为 null");
        }
        boolean pinned = JsonFieldReader.requireBoolean(obj, "pinned");
        boolean archived = JsonFieldReader.requireBoolean(obj, "archived");
        ActiveTab lastActiveTab = JsonFieldReader.requireEnumWithFallback(
                obj, "lastActiveTab", ActiveTab.class, ActiveTab.HISTORY,
                reason -> ctx.markFieldRepaired("lastActiveTab " + reason));
        String defaultPresetId = JsonFieldReader.optionalUuidWithRepair(
                obj, "defaultPresetId",
                reason -> ctx.markFieldRepaired("defaultPresetId " + reason));

        return new RepositoryRecord(repoId, path, displayName, rootCommitHash, firstOpenedAt, lastOpenedAt,
                openCount, lastCommitCount, pinned, archived, lastActiveTab, defaultPresetId);
    }

    /**
     * 全部记录（含已归档的），顺序与文件中的一致。调用方拿到的是只读副本。
     *
     * <p>同步的原因：失效路径检查在后台线程调用它（{@code RepositoryRegistry.findMissingRepoIds}），
     * 而 {@link #commit} / {@link #update} 在 JavaFX 应用线程上改同一个 {@code ArrayList}。
     * 只读副本照样要加锁，否则可能读到"改到一半"的列表（#6 三轮审查 P2）。
     */
    public synchronized List<RepositoryRecord> records() {
        return List.copyOf(records);
    }

    /** 按主键查找记录（§3.3.3 的 repoId 索引）。 */
    public synchronized Optional<RepositoryRecord> findById(String repoId) {
        return Optional.ofNullable(byRepoId.get(repoId));
    }

    /**
     * 按路径查找记录：经子目录、符号链接、8.3 短名或大小写不同的路径打开同一个仓库，都得到同一条（§3.4.3）。
     *
     * <p>先试不做磁盘访问的比较键（启动时建立的索引用的就是它，见 {@link #indexKey}），再试
     * {@link #pathKey} 解析出的真实路径。手工改坏或早期版本留下的记录可能存的是链接路径，
     * 两种键都命中不了，此时才逐条解析记录的路径——只有这里会为老数据付一次磁盘访问，
     * 正常命中都在内存里完成（§AGENTS.md：文件读写不放在界面线程）。
     */
    public synchronized Optional<RepositoryRecord> findByPath(Path path) {
        String direct = indexKey(path);
        RepositoryRecord hit = byPathKey.get(direct);
        if (hit != null) {
            return Optional.of(hit);
        }
        Path real = realPathOrNull(path);
        if (real == null) {
            // 路径已经不存在：记录只可能是原样命中（上面查过了），换一种写法也解析不到它。
            // 不往下走可以避免一次无用的逐条扫描——失效路径往往就在断开的网络盘上
            return Optional.empty();
        }
        String resolved = normalizeKey(real);
        if (!resolved.equals(direct)) {
            hit = byPathKey.get(resolved);
            if (hit != null) {
                return Optional.of(hit);
            }
        }
        return findResolvedPath(resolved);
    }

    /**
     * 老数据兼容：记录存的是链接或 8.3 短路径时，索引键也是那种写法，上面的直接查找对不上。
     * 逐条把记录的路径解析成真实路径再比较，命中就返回，不改写记录也不改索引。
     */
    private Optional<RepositoryRecord> findResolvedPath(String key) {
        for (RepositoryRecord record : records) {
            try {
                if (pathKey(record.repoPath()).equals(key)) {
                    return Optional.of(record);
                }
            } catch (InvalidPathException e) {
                // 记录被手工改坏：无法参与路径比较，跳过即可
            }
        }
        return Optional.empty();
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
     * 修改一条已有记录并立即写盘：置顶、重命名、重新定位（§3.6 ⑥）。
     *
     * <p>与 {@link #commit} 的区别是语义：commit 处理“打开成功”的结果，允许新增记录；
     * 这里只更新已经存在的记录，repoId 不变，因此书签、方案与缓存目录不受影响。
     *
     * @throws IllegalArgumentException 记录不存在（例如数据文件被手工删除），
     *                                  或新路径已属于另一条记录（§3.4.3：path 全局唯一）
     */
    public synchronized void update(RepositoryRecord record) {
        Objects.requireNonNull(record, "record");
        RepositoryRecord previous = byRepoId.get(record.repoId());
        if (previous == null) {
            throw new IllegalArgumentException("没有这条仓库记录：" + record.repoId());
        }
        // §3.4.3 的"path 全局唯一"是持久化层自己的不变量：界面层的重复检查只是为了给出更友好的
        // 文案，服务层或以后的功能直接调用 update 时也必须被挡住，否则 byPathKey 会被另一条记录顶掉。
        // 用 findByPath 而不是直接查索引：老记录可能存的是链接路径，纯字符串比较会漏判
        RepositoryRecord occupant = occupantOf(record);
        if (occupant != null && !occupant.repoId().equals(record.repoId())) {
            throw new IllegalArgumentException("这个位置已经是另一条仓库记录：" + record.path());
        }
        int index = records.indexOf(previous);
        if (index < 0) {
            records.add(record);
        } else {
            records.set(index, record);
        }
        byRepoId.put(record.repoId(), record);
        removePathIndex(previous);
        indexPath(record);
        save();
    }

    /**
     * 把内存中的完整数据序列化成字符串快照，交给写线程整文件重写。在调用线程（JavaFX 应用线程）上序列化。
     *
     * <p>只读模式或文件版本高于当前程序时直接返回，绝不覆写磁盘上的高版本字段或用户数据。
     */
    public synchronized void save() {
        if (!persistent) {
            return;
        }
        writeSink.accept(serialize(schemaVersion, records));
    }

    /**
     * 路径比较键：解析到真实路径（§3.4.3 的 {@code Path.toRealPath()}），再按 Windows 不区分大小写转小写。
     *
     * <p>解析真实路径才能让同一仓库的链接写法、8.3 短名与真实路径落到同一个键上。路径已经不存在
     * （记录失效、断开的网络盘）或没有权限时退回 {@code toAbsolutePath().normalize()}：
     * 这类路径本来就查不到记录，回退只是为了不抛异常（#31）。
     */
    public static String pathKey(Path path) {
        Path real = realPathOrNull(path);
        return normalizeKey(real != null ? real : path.toAbsolutePath().normalize());
    }

    /** 解析真实路径；路径不存在、没有权限或断开的网络盘返回 null。 */
    private static Path realPathOrNull(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    /**
     * 索引键：只做字符串层面的规范化，不访问磁盘。
     *
     * <p>启动时给每条记录建索引只能用这个键——{@code toRealPath()} 在断开的网络盘上可能阻塞很久，
     * 而加载 repositories.json 发生在 JavaFX 应用线程（§AGENTS.md）。匹配由 {@link #findByPath}
     * 补上真实路径那一步，结果与直接用 {@link #pathKey} 建索引一致。
     */
    private static String indexKey(Path path) {
        return normalizeKey(path.toAbsolutePath().normalize());
    }

    private static String normalizeKey(Path path) {
        String key = path.toString();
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
            byPathKey.put(indexKey(record.repoPath()), record);
        } catch (InvalidPathException e) {
            // 路径无法解析：记录仍保留在列表中，只是无法通过路径打开
        }
    }

    /**
     * 新路径当前被哪条记录占着；路径无法解析时返回 null（记录被手工改坏）。
     *
     * <p>参数收整个记录而不是 {@code Path}：{@code record.repoPath()} 自己就会抛
     * {@link InvalidPathException}，如果它在进方法前求值，这个 try 就形同虚设——置顶或重命名
     * 一条坏记录会直接把异常甩到 JavaFX 应用线程上（#6 三轮审查 P2）。
     */
    private RepositoryRecord occupantOf(RepositoryRecord record) {
        try {
            return findByPath(record.repoPath()).orElse(null);
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /** 移除旧路径的索引；路径改坏时同样忽略。 */
    private void removePathIndex(RepositoryRecord record) {
        try {
            byPathKey.remove(indexKey(record.repoPath()));
        } catch (InvalidPathException e) {
            // 原本就没能建立索引，无需移除
        }
    }
}
