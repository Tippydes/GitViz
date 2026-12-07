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
 * <p><b>路径比较分两层，按线程选对入口</b>（§3.3.3 第 1 步、§3.4.3）：
 * <ul>
 *   <li>{@link #findByPath} 只做内存比较，绝不访问磁盘，可以在 JavaFX 应用线程上调用；</li>
 *   <li>{@link #findByPathResolved} 会解析真实路径（含“最深存在祖先”回溯），只允许在后台线程调用；</li>
 *   <li>{@link #refreshRealKeyIndex} 在后台把每条记录的真实路径键登记成别名索引，
 *       之后界面线程的 {@link #findByPath} 也能识破链接 / 8.3 短名的老记录。</li>
 * </ul>
 * 这样拆开的原因：{@code toRealPath()} 遇到断开的网络盘会阻塞很久，而界面线程上一卡就是整个窗口无响应
 * （AGENTS.md「Git 调用和文件读写在后台线程」、§1.2）。
 *
 * <p>线程约定：{@link #commit} 与 {@link #update} 在写盘场景下按序调用，与 {@link #records()}、
 * {@link #findById}、{@link #findByPath} 及 {@link #save} 一同内部同步；{@link #records()} 也会被后台的
 * 失效路径检查（{@code RepositoryRegistry.findMissingRepoIds}）读取，因此允许在后台线程安全调用。
 * 所有同步块里都只做内存操作——解析真实路径的磁盘访问一律发生在进入同步块之前。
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
    /**
     * 记录里写的路径 → 记录，键是 {@link #memoryKey}（不访问磁盘）。启动建索引只用它。
     */
    private final Map<String, RepositoryRecord> byMemoryKey = new HashMap<>();
    /**
     * 记录解析后的真实路径 → 记录，键是 {@link #realKeyOf} 的结果。只由 {@link #refreshRealKeyIndex}
     * 在后台填，让界面线程的 {@link #findByPath} 也能识破“记录里存的是链接 / 8.3 短名”的老数据。
     *
     * <p>刷新时整表换引用而不是原地 {@code clear() + putAll()}：换引用在一个同步块里一步完成，
     * 读到的要么是旧的完整一版、要么是新的完整一版。
     */
    private Map<String, RepositoryRecord> byRealKey = new HashMap<>();

    /**
     * 别名表是否覆盖了当前全部记录——刷新跑完置位，路径发生变动就失效。
     *
     * <p>成立时，“按真实路径查不到”就是真的没有：别名表的建表口径与逐条比较完全相同
     * （都走 {@link #realKeyOrNull}），既然每条记录都登记过，再逐条解析一遍不会多出任何命中。
     * {@link #findByPathResolved} 因此可以跳过全表扫描——打开任何一个新仓库都不必为全部记录
     * （可能包含断开的网络盘）付一次 {@code toRealPath()}（#31 三轮复审）。
     *
     * <p>失效后回到“扫描兜底”，由下一次后台刷新重新置位。写入路径变化时不做保守解析：
     * {@code commit} / {@code update} 在界面线程上跑，那里不能碰磁盘。
     */
    private volatile boolean realKeyIndexComplete;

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
                String key = memoryKey(record.repoPath());
                if (!seenPathKeys.add(key)) {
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
        // 与记录构造器共用一条规则（§3.4.1 双端一致）：界面能写出的记录，这里一定读得回来
        String pathProblem = RepositoryRecord.pathProblem(path);
        if (pathProblem != null) {
            throw new IllegalArgumentException(pathProblem);
        }
        String displayName = JsonFieldReader.requireString(
                obj, "displayName", 1, RepositoryRecord.MAX_DISPLAY_NAME_LENGTH);
        String rootCommitHash = JsonFieldReader.optionalString(obj, "rootCommitHash", 64);
        OffsetDateTime firstOpenedAt = JsonFieldReader.requireOffsetDateTime(obj, "firstOpenedAt");
        OffsetDateTime lastOpenedAt = JsonFieldReader.requireOffsetDateTime(obj, "lastOpenedAt");
        int openCount = JsonFieldReader.requireInt(obj, "openCount", 1, Integer.MAX_VALUE);
        int lastCommitCount = JsonFieldReader.requireInt(obj, "lastCommitCount", 0, Integer.MAX_VALUE);
        String rootProblem = RepositoryRecord.rootCommitProblem(lastCommitCount, rootCommitHash);
        if (rootProblem != null) {
            throw new IllegalArgumentException(rootProblem);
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
     * 按路径查找记录，<b>只做内存比较，不访问磁盘</b>，因此可以在 JavaFX 应用线程上调用（§3.4.3）。
     *
     * <p>比较两条线索：记录里写的路径（{@link #memoryKey}，启动时建好），以及后台
     * {@link #refreshRealKeyIndex} 登记的真实路径（{@link #byRealKey}）。前者覆盖“按记录里的写法打开”，
     * 后者覆盖“老记录存的是链接 / 8.3 短名、用户按真实路径打开”。
     *
     * <p>链接写法需要解析真实路径才能命中，那是磁盘操作：这张表由后台刷新，界面线程只读。
     * 后台（打开仓库、重新定位的检查任务）要用能当场解析的口径，请调 {@link #findByPathResolved}。
     */
    public synchronized Optional<RepositoryRecord> findByPath(Path path) {
        String key = memoryKey(path);
        RepositoryRecord hit = byMemoryKey.get(key);
        if (hit != null) {
            return Optional.of(hit);
        }
        return Optional.ofNullable(byRealKey.get(key));
    }

    /**
     * 按真实路径查找记录，<b>会访问磁盘</b>：只允许在后台线程调用。
     *
     * <p>先用 {@link #resolveRealPath} 把查询路径解析成真实路径（路径已失效时回溯到最深存在的祖先，
     * 再拼回剩下的相对段——失效记录的叶目录被删掉、父目录是 8.3 短名或链接时，仍然要能命中，
     * 否则 P9 不会给出“重新定位…”），再在内存里查；仍然落空才逐条解析记录路径做老数据兼容。
     *
     * <p>整条路径连根都解析不到（断开的网络盘）时退回字符串比较：这类查询本来也指不到任何记录。
     *
     * <p>内存两条线索都落空时，只有别名表<b>尚未覆盖全部记录</b>才做全表扫描（{@link #scanRecordsByRealKey}）。
     * 后台刷新跑完之后扫描是冗余的：刷新用的就是同一套 {@link #realKeyOrNull} 口径，能解析出来的记录
     * 都已经在别名表里了。这样新仓库的首次打开不必为每条老记录付一次 {@code toRealPath()}，
     * 记录里存着断开的网络盘时也不会把 P2 拖住（#31 三轮复审）。
     */
    public Optional<RepositoryRecord> findByPathResolved(Path path) {
        Optional<Path> resolved = resolveRealPath(path);
        if (resolved.isEmpty()) {
            return findByPath(path);
        }
        Optional<RepositoryRecord> hit = findByPath(resolved.get());
        if (hit.isPresent() || realKeyIndexComplete) {
            return hit;
        }
        return scanRecordsByRealKey(foldedKey(resolved.get()));
    }

    /**
     * 后台重建真实路径索引：把每条记录的路径解析成真实路径，登记为 {@link #findByPath} 的第二条线索。
     *
     * <p>调用方必须在后台线程（启动后的失效路径检查已经要 stat 每条记录，顺带做这件事）。
     * 磁盘访问全部发生在同步块之外：先按快照算好新条目，再在锁内与当前记录对账。
     *
     * <p><b>不能直接 {@code clear() + putAll(快照)}</b>：解析期间界面线程可能已经置顶、改名、
     * 重新定位或打开成功（{@link #commit} / {@link #update}）。那样做会把陈旧的记录快照、甚至
     * 已被搬走的旧路径别名重新写回索引。锁内逐个核对 {@code byRepoId}：记录已删除、或路径在
     * 刷新期间变过的条目一律丢弃；仍然有效的条目改指 {@code byRepoId} 里的最新对象，
     * 并发新增的别名也保留下来（下一轮刷新再补解析结果）。
     *
     * <p>解析不出来的记录（断开的网络盘）不进这张表，不影响其他记录：它们的真实路径本来就无从得知，
     * 逐条比较也解析不出来，因此不影响 {@link #realKeyIndexComplete} 的成立。
     */
    public void refreshRealKeyIndex() {
        List<RepositoryRecord> snapshot = records();
        Map<String, RepositoryRecord> resolved = new HashMap<>();
        for (RepositoryRecord record : snapshot) {
            String key = realKeyOrNull(record);
            if (key != null) {
                resolved.putIfAbsent(key, record);
            }
        }
        synchronized (this) {
            Map<String, RepositoryRecord> next = new HashMap<>();
            // 先保留已有的、仍然有效的别名：解析期间并发写入的条目不能丢，值换成本次核对到的最新对象
            for (Map.Entry<String, RepositoryRecord> entry : byRealKey.entrySet()) {
                RepositoryRecord current = byRepoId.get(entry.getValue().repoId());
                if (current != null && current.path().equals(entry.getValue().path())) {
                    next.putIfAbsent(entry.getKey(), current);
                }
            }
            // 再叠加本轮解析结果；同样只接受路径未变、仍存在的记录
            for (Map.Entry<String, RepositoryRecord> entry : resolved.entrySet()) {
                RepositoryRecord current = byRepoId.get(entry.getValue().repoId());
                if (current != null && current.path().equals(entry.getValue().path())) {
                    next.putIfAbsent(entry.getKey(), current);
                }
            }
            byRealKey = next;
            realKeyIndexComplete = true;
        }
    }

    /**
     * 老数据兼容：记录存的是链接或 8.3 短路径时，两条内存线索都可能对不上。
     * 逐条把记录的路径解析成真实路径再比较，命中就返回，不改写记录也不改索引。
     *
     * <p>真实路径在解析过程中已算好，直接比较字符串；同步块只在取快照时短暂持有。
     */
    private Optional<RepositoryRecord> scanRecordsByRealKey(String key) {
        for (RepositoryRecord record : records()) {
            if (key.equals(realKeyOrNull(record))) {
                return Optional.of(record);
            }
        }
        return Optional.empty();
    }

    /**
     * 记录路径的真实路径键。
     *
     * <p>正常情况不会失败：构造器已经拒绝不可解析的路径。{@code null} 只是给“加载时被手工改坏、
     * 校验又恰好放过”的极端情况留的出口，让一条坏记录不至于连累整张表（#31 三轮复审）。
     */
    private static String realKeyOrNull(RepositoryRecord record) {
        try {
            return realKeyOf(record.repoPath());
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /**
     * 任意路径的真实路径键：先 {@link #resolveRealPath 解析}（含最深存在祖先回溯），再折叠大小写。
     *
     * <p>别名索引与逐条比较都必须用这个口径——只折叠字符串（不解析）的话，记录里存的链接写法
     * 永远不会等于真实路径，别名索引就白建了（CI 上的 Linux 用例正好抓到了这一点）。
     * 解析不出来（断开的网络盘）时退回内存键。
     */
    private static String realKeyOf(Path path) {
        return resolveRealPath(path).map(RepositoryStore::foldedKey).orElseGet(() -> memoryKey(path));
    }

    /** 已经解析过的真实路径 → 比较键：只折叠大小写。 */
    private static String foldedKey(Path realPath) {
        return caseFold(realPath.toString());
    }

    /**
     * 解析真实路径：先直接 {@code toRealPath()}；路径已经不存在（记录失效、叶目录被删或移走）时
     * 逐级向上找到最深的存在祖先再解析，最后拼回剩下的相对段（#31 验收第 3 条）。
     *
     * <p>例：{@code D:\链接\仓库} 里的 {@code 仓库} 已删除、{@code D:\链接} 是指向 {@code D:\真实} 的链接，
     * 解析结果是 {@code D:\真实\仓库}——与记录里存真实路径的写法落在同一个键上，因此 P9 仍能给出“重新定位…”。
     *
     * <p>连根都解析不到（断开的网络盘）时返回 empty，由调用方决定回退策略。
     */
    static Optional<Path> resolveRealPath(Path path) {
        Path existing = path.toAbsolutePath().normalize();
        Path remainder = null;
        while (existing != null) {
            try {
                Path real = existing.toRealPath();
                return Optional.of(remainder == null ? real : real.resolve(remainder));
            } catch (IOException | SecurityException e) {
                Path name = existing.getFileName();
                if (name != null) {
                    remainder = remainder == null ? name : name.resolve(remainder);
                }
                existing = existing.getParent();
            }
        }
        return Optional.empty();
    }

    /**
     * 内存比较键：只做字符串层面的规范化（绝对化、去 {@code .} 与 {@code ..}、Windows 下转小写），
     * <b>不访问磁盘</b>。
     *
     * <p>启动时给每条记录建索引只能用这个键——{@code toRealPath()} 在断开的网络盘上可能阻塞很久，
     * 而加载 repositories.json 发生在 JavaFX 应用线程（§AGENTS.md）。链接写法的等价性由
     * {@link #refreshRealKeyIndex} 与 {@link #findByPathResolved} 补上。
     */
    public static String memoryKey(Path path) {
        return caseFold(path.toAbsolutePath().normalize().toString());
    }

    /** Windows 路径不区分大小写，比较键统一转小写；其他平台保持原样。 */
    private static String caseFold(String key) {
        return Platform.isWindows() ? key.toLowerCase(Locale.ROOT) : key;
    }

    /**
     * 计算这次打开应该落到的记录：已有记录则更新（打开次数 +1、取消归档），没有则新建一条。
     * 只返回内存中的对象，不写入文件——只有打开成功后才调用 {@link #commit}。
     *
     * <p>用 {@link #findByPathResolved}：本方法由 {@code RepositoryLoader} 在后台线程调用，
     * 在这里解析真实路径既能识别链接写法的老记录，也不受后台别名索引刷新进度影响（打开的瞬间就能对上）。
     *
     * @param repoRoot       已经规范化的仓库根目录
     * @param rootCommitHash 没有父提交的最早一条提交；空仓库为 null
     */
    public RepositoryRecord prepareOpen(Path repoRoot, String rootCommitHash, int commitCount) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        return findByPathResolved(repoRoot)
                .map(existing -> existing.reopened(repoRoot, rootCommitHash, commitCount, now))
                .orElseGet(() -> RepositoryRecord.firstOpened(UUID.randomUUID(), repoRoot, rootCommitHash,
                        commitCount, now));
    }

    /**
     * 刷新（F5、T22）应该落到的记录：只更新提交数与根提交，打开次数和时间不变。
     * 找不到记录时（例如记录被手工删除）退回新建一条，保证刷新后仍能正常显示。
     */
    public RepositoryRecord prepareRefresh(Path repoRoot, String rootCommitHash, int commitCount) {
        return findByPathResolved(repoRoot)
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
            removeRecordIndex(previous);
        } else {
            records.add(record);
        }
        byRepoId.put(record.repoId(), record);
        indexRecord(record);
        syncRealAliases(previous, record);
        save();
    }

    /**
     * 修改一条已有记录并立即写盘：置顶、重命名、重新定位（§3.6 ⑥）。
     *
     * <p>与 {@link #commit} 的区别是语义：commit 处理“打开成功”的结果，允许新增记录；
     * 这里只更新已经存在的记录，repoId 不变，因此书签、方案与缓存目录不受影响。
     *
     * <p>新记录里的 {@code path} 应当是解析过的真实路径（界面从 {@code RepositoryLocation.root()}
     * 拿到、或来自打开流程的仓库根目录）。内存查找不会再解析它，8.3 短名这类写法要在后台预查阶段解决。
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
        // 文案，服务层或以后的功能直接调用 update 时也必须被挡住，否则内存索引会被另一条记录顶掉。
        // 这里只查内存（界面线程不能解析真实路径）；链接写法的老记录由后台刷新好的别名索引覆盖，
        // 界面在重新定位前也已经在后台任务里查过一次（MainWindow.applyRelocation）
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
        removeRecordIndex(previous);
        indexRecord(record);
        syncRealAliases(previous, record);
        save();
    }

    /**
     * 真正删掉一条记录并立即写盘（§3.6 ⑥"一并删除"的最后一步）。
     *
     * <p>只负责 repositories.json 这一份文件：挂在它下面的书签、筛选方案与缓存目录属于别的文件，
     * 由服务层按 §3.7 的顺序先删——这样任何一步崩溃都不会留下"数据还在、所属仓库却消失"的孤儿。
     *
     * @return 是否找到并删除了这条记录
     */
    public synchronized boolean remove(String repoId) {
        Objects.requireNonNull(repoId, "repoId");
        RepositoryRecord removed = byRepoId.remove(repoId);
        if (removed == null) {
            return false;
        }
        records.remove(removed);
        removeRecordIndex(removed);
        save();
        return true;
    }

    /**
     * 仅在内存中替换一条已有记录，不立即写盘（§3.3.3 第 3 步：启动时修复悬空 {@code defaultPresetId}
     * 为 null，等到下次正常保存 repositories.json 时一并写回）。
     */
    public synchronized void replaceInMemory(RepositoryRecord record) {
        Objects.requireNonNull(record, "record");
        RepositoryRecord previous = byRepoId.get(record.repoId());
        if (previous == null) {
            return;
        }
        int index = records.indexOf(previous);
        if (index >= 0) {
            records.set(index, record);
        }
        byRepoId.put(record.repoId(), record);
        removeRecordIndex(previous);
        indexRecord(record);
        syncRealAliases(previous, record);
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

    /** 当前运行是否允许把 repositories.json 写回磁盘。 */
    public boolean canPersist() {
        return persistent;
    }

    private void add(RepositoryRecord record) {
        records.add(record);
        byRepoId.put(record.repoId(), record);
        indexRecord(record);
    }

    /**
     * 建立内存路径索引。
     *
     * <p>{@code catch} 不可达（构造器已拒绝不可解析的路径），保留为纯防御：一条坏记录只该导致它自己
     * 查不到，不该让整个存储构造失败（#31 三轮复审）。
     */
    private void indexRecord(RepositoryRecord record) {
        try {
            byMemoryKey.put(memoryKey(record.repoPath()), record);
        } catch (InvalidPathException e) {
            // 纯防御：坏记录仍留在列表中，只是无法通过路径打开
        }
    }

    /**
     * 新路径当前被哪条记录占着。
     *
     * <p>参数收整个记录而不是 {@code Path}：{@code record.repoPath()} 会先于方法体求值，收 {@code Path}
     * 的话调用方就得多写一次 try。历史上记录可能存着无法解析的路径（#6 三轮审查 P2 加固），
     * 现在构造器已拦住这类数据，{@code catch} 是纯防御——置顶或重命名一条坏记录不该把异常甩到
     * JavaFX 应用线程上。
     */
    private RepositoryRecord occupantOf(RepositoryRecord record) {
        try {
            return findByPath(record.repoPath()).orElse(null);
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /**
     * 让真实路径别名表与刚写入的记录保持一致。
     *
     * <p>路径没变（置顶、改名、更新子页、同一位置重新打开）时别名键仍然有效，只需把值换成新对象：
     * 无条件清空会让链接写法的老记录在下一次后台刷新之前失去占用保护，重新定位时可能漏判
     * “这个位置已经是另一条记录”（#31 复审）。路径变了才丢弃旧别名——旧路径不该再命中已经搬走的记录。
     *
     * <p>路径变了或是新记录时，新路径的别名要等下一次后台刷新才补得上，在那之前
     * {@link #realKeyIndexComplete} 不再成立，{@link #findByPathResolved} 会退回逐条扫描。
     * 不在这里补解析：本方法跑在界面线程（打开成功、置顶、重新定位），那里不能碰磁盘。
     */
    private void syncRealAliases(RepositoryRecord previous, RepositoryRecord record) {
        if (previous != null && previous.path().equals(record.path())) {
            byRealKey.replaceAll((key, value) -> value.repoId().equals(record.repoId()) ? record : value);
            return;
        }
        dropRealAliases(record.repoId());
        realKeyIndexComplete = false;
    }

    /**
     * 丢掉这条记录在真实路径别名表里的旧条目。
     *
     * <p>只在路径刚变过（重新打开到新位置、重新定位）时调用：别名表里可能还留着旧路径的键，
     * 不清理的话，按旧路径查找会命中这条已经搬走的记录。新路径的别名由下一次后台刷新补上，
     * 而新路径本来就是解析过的真实路径，内存索引已经覆盖。
     */
    private void dropRealAliases(String repoId) {
        byRealKey.values().removeIf(record -> record.repoId().equals(repoId));
    }

    /**
     * 移除旧路径的索引。
     *
     * <p>{@code catch} 是纯防御：构造器已拒绝不可解析的路径，正常不会有记录没建过索引。
     */
    private void removeRecordIndex(RepositoryRecord record) {
        try {
            byMemoryKey.remove(memoryKey(record.repoPath()));
        } catch (InvalidPathException e) {
            // 纯防御：原本就没能建立索引，无需移除
        }
    }
}
