package edu.pbl.gitviz.persistence;

import edu.pbl.gitviz.model.AuthorTime;
import edu.pbl.gitviz.model.ChangeType;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.FileChange;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;

import java.io.IOException;
import java.io.PushbackReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * 分析缓存 {@code cache/{repoId}/}（§1.3 表 1 的 AnalysisCache、§3.2 表 7、§3.4.6～§3.4.8）。
 *
 * <p>缓存是"打开仓库"的加速手段，不是数据的来源：Git 仓库始终是唯一的数据来源，所以缓存出现任何
 * 问题（文件缺失、格式不认识、行数不符、孤儿行）都直接丢弃、转为全量构建，不做任何修复（§3.7）。
 *
 * <p>三个文件的写入顺序是刻意安排的：先删除旧的 {@code meta.json}，再把两个 CSV 写到 {@code .tmp}
 * 并原子替换，最后写入新的 {@code meta.json}。因此 {@code meta.json} 相当于"缓存完整"的标记——
 * 任何时刻崩溃或取消，下次打开都找不到它，也就不会读到"新 CSV + 旧 meta"或"半个 CSV"的组合（§2.3.2②）。
 *
 * <p>线程约定：{@link #inspect}、{@link #read} 在打开仓库的后台线程调用；{@link #write}、
 * {@link #delete}、{@link #deleteOrphanedCaches} 都会把实际的文件操作排到单线程
 * {@link PersistenceExecutor} 上并等它完成（§3.6"每次写盘都经单线程排队"），所以删除与写入不会
 * 互相踩到半个目录，也保证"缓存写完才写 repositories.json"。只读模式下排不进队列，一律拒绝写与删。
 */
public final class AnalysisCache {

    /** 缓存格式版本（§3.4.6 schemaVersion）。与程序不一致时直接全量重建。 */
    public static final int SCHEMA_VERSION = 1;

    /** 缓存元信息，既是有效性判定依据，也是"缓存完整"的标记。 */
    public static final String META_FILE = "meta.json";
    /** 提交元数据，每次提交一行。 */
    public static final String COMMITS_FILE = "commits.csv";
    /** 文件变更，每次提交的每个文件一行。 */
    public static final String CHANGES_FILE = "file_changes.csv";

    /** commits.csv 的列顺序（§3.4.7 表 15）。 */
    private static final List<String> COMMIT_COLUMNS = List.of(
            "hash", "parent_hashes", "author_name", "author_email", "author_time", "tz_offset",
            "subject", "files_changed", "additions", "deletions");

    /** file_changes.csv 的列顺序（§3.4.8 表 16）。 */
    private static final List<String> CHANGE_COLUMNS = List.of(
            "commit_hash", "path", "old_path", "change_type", "additions", "deletions", "binary");

    /** 写入用的格式：RFC 4180，CRLF 换行，必要时加引号并把内部引号写成两个。 */
    private static final CSVFormat WRITE_FORMAT = CSVFormat.RFC4180.builder()
            .setRecordSeparator("\r\n")
            .get();

    /** 读取用的格式：表头从第一行读取（只用于拿列名，实际列序由调用方核对）。 */
    private static final CSVFormat READ_FORMAT = CSVFormat.RFC4180.builder()
            .setHeader()
            .setSkipHeaderRecord(true)
            .get();

    /** 列长度上限（§3.4.7），超出时截断。 */
    private static final int MAX_AUTHOR_NAME = 255;
    private static final int MAX_AUTHOR_EMAIL = 255;
    private static final int MAX_SUBJECT = 1000;
    /** 路径长度上限（§3.4.8）。 */
    private static final int MAX_PATH = 4096;

    /**
     * 一次写入的结果。
     *
     * <ul>
     *   <li>{@link #WRITTEN}：三个文件都已写好；</li>
     *   <li>{@link #SKIPPED}：没有写——缓存被关闭、处于只读模式，或程序正在退出；</li>
     *   <li>{@link #CANCELLED}：写的过程中用户取消，残留的 {@code .tmp} 已删除，{@code meta.json} 不存在；</li>
     *   <li>{@link #FAILED}：写盘失败；数据已在内存中，本次打开不受影响（§3.7 表 18）。</li>
     * </ul>
     */
    public enum WriteOutcome {
        WRITTEN, SKIPPED, CANCELLED, FAILED
    }

    /**
     * 缓存判定的结论（§2.3.2②）。{@link Kind#HIT} 之外的每一种都要全量构建，分开只是为了
     * 让 P2 的"检查缓存"能写明原因，用户才明白这次为什么慢（§2.2.6(a)）。
     *
     * <p>这里只给原因，不拼界面文案：怎么措辞是服务层的事（见 {@code CacheStatus.conclusionOf}）。
     */
    public record Lookup(Kind kind, CacheMeta meta) {

        public enum Kind {
            /** 缓存被关闭（开关由 #19 接入）。 */
            DISABLED,
            /** 没有 meta.json：第一次打开，或上次写到一半就中断了。 */
            MISSING,
            /** meta.json 存在但读不出来或字段不合法。 */
            UNREADABLE,
            /** 缓存格式版本与程序不一致（程序升级过）。 */
            VERSION_MISMATCH,
            /** meta.json 里的 repoId 与目录名不同：目录被手工复制过。 */
            REPO_ID_MISMATCH,
            /** HEAD 与构建时不同：本 ticket 一律全量重建，增量由 #14 加入。 */
            HEAD_CHANGED,
            /** 命中，可以直接读 CSV。 */
            HIT
        }

        static Lookup of(Kind kind) {
            return new Lookup(kind, null);
        }

        /** 缓存被关闭：任何仓库都不读也不建，与有没有记录无关。 */
        public static Lookup disabled() {
            return of(Kind.DISABLED);
        }

        /**
         * 无法判定，按"没有缓存"处理：没有缓存组件（单元测试），或这个仓库还没有记录
         * （第一次打开时必然如此，因为没有记录就没有以 repoId 命名的缓存目录）。
         */
        public static Lookup notAvailable() {
            return of(Kind.MISSING);
        }

        public boolean isHit() {
            return kind == Kind.HIT;
        }
    }

    /**
     * 一次全量构建的结果，交给 {@link #write} 落盘。
     *
     * @param commits 不可变的提交列表（按显示顺序），写线程只遍历、不修改
     */
    public record BuildRequest(String repoId, String headRef, String headHash, String gitVersion,
                               List<CommitRecord> commits) {

        public BuildRequest {
            CacheMeta.requireCanonicalUuid(repoId);
            Objects.requireNonNull(headHash, "headHash");
            Objects.requireNonNull(gitVersion, "gitVersion");
            commits = List.copyOf(commits);
            if (commits.isEmpty()) {
                throw new IllegalArgumentException("空仓库不建缓存");
            }
        }
    }

    private final DataDirectory data;
    private final Clock clock;
    /** 只读模式下为 null：缓存可以读，但不能写、不能删（§3.7 表 18）。 */
    private final PersistenceExecutor executor;
    private final AtomicFileWriter writer = new AtomicFileWriter();

    /** 缓存总开关；默认开启，设置页（#19）接进来后由它改写。 */
    private volatile boolean enabled = true;

    AnalysisCache(DataDirectory data, Clock clock, PersistenceExecutor executor) {
        this.data = Objects.requireNonNull(data, "data");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.executor = executor;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** 缓存开关（#19 的设置项）。关闭后只读取 Git，不再读写缓存。 */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** 某个仓库的缓存目录；不存在时也返回路径，供 #19 显示占用与删除。 */
    public Path directory(String repoId) {
        return data.cacheDirectory(CacheMeta.requireCanonicalUuid(repoId));
    }

    /**
     * 判定缓存是否可用（§2.3.2②）。只读 meta.json，不读 CSV：判定要尽可能快，
     * 两个 CSV 等到真命中之后才读。
     *
     * @param headHash 当前 HEAD；与 meta 中记录的一致才算命中
     */
    public Lookup inspect(String repoId, String headHash) {
        Objects.requireNonNull(headHash, "headHash");
        String id = CacheMeta.requireCanonicalUuid(repoId);
        if (!enabled) {
            return Lookup.disabled();
        }
        Path metaFile = data.cacheDirectory(id).resolve(META_FILE);
        if (!Files.isRegularFile(metaFile)) {
            return Lookup.of(Lookup.Kind.MISSING);
        }
        CacheMeta meta;
        try {
            meta = CacheMeta.parse(GitVizJson.readString(metaFile));
        } catch (IOException | CacheCorruptedException | RuntimeException e) {
            // 读不出来、JSON 写坏了、字段越界：都按"没有缓存"处理
            return Lookup.of(Lookup.Kind.UNREADABLE);
        }
        if (meta.schemaVersion() != SCHEMA_VERSION) {
            return new Lookup(Lookup.Kind.VERSION_MISMATCH, meta);
        }
        if (!meta.repoId().equals(id)) {
            return new Lookup(Lookup.Kind.REPO_ID_MISMATCH, meta);
        }
        if (!meta.headHash().equals(headHash)) {
            return new Lookup(Lookup.Kind.HEAD_CHANGED, meta);
        }
        return new Lookup(Lookup.Kind.HIT, meta);
    }

    /**
     * 读取一份已命中的缓存（§3.3.3 第 4～6 步）。
     *
     * <p>提交按文件中的顺序返回（新到旧），排序由调用方统一进行——这样缓存路径与 git log 路径
     * 走的是同一个比较器，两条路径的结果不会因为各排一次而不一致。
     *
     * @throws CacheCorruptedException 行数与 meta 不符、存在孤儿行、内容不合法
     */
    public List<CommitRecord> read(String repoId) throws CacheCorruptedException {
        String id = CacheMeta.requireCanonicalUuid(repoId);
        Path dir = data.cacheDirectory(id);
        CacheMeta meta;
        try {
            meta = CacheMeta.parse(GitVizJson.readString(dir.resolve(META_FILE)));
        } catch (IOException e) {
            throw new CacheCorruptedException("读不到 meta.json", e);
        }
        // 先读文件变更、再读提交：CommitRecord 不可变，构造时就要拿到它的文件变更列表
        Map<String, List<FileChange>> changes = readChanges(dir.resolve(CHANGES_FILE), meta);
        return readCommits(dir.resolve(COMMITS_FILE), meta, changes);
    }

    /**
     * 全量构建的结果写盘（§2.3.2②）。阻塞到写线程把三个文件写完，调用方因此可以在之后才写
     * repositories.json，保证"缓存写完才有仓库记录"。
     *
     * @param cancelled 写入过程中轮询的取消标志；取消时删除 {@code .tmp}、不写 {@code meta.json}
     */
    public WriteOutcome write(BuildRequest request, BooleanSupplier cancelled) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(cancelled, "cancelled");
        if (!enabled) {
            return WriteOutcome.SKIPPED;
        }
        if (executor == null) {
            // 只读模式：状态栏已经有持续的只读提示，这里不再重复报"未能写入缓存"
            return WriteOutcome.SKIPPED;
        }
        AtomicReference<WriteOutcome> outcome = new AtomicReference<>(WriteOutcome.FAILED);
        CompletableFuture<Void> done;
        try {
            done = executor.submitJob(() -> outcome.set(writeAll(request, cancelled)));
        } catch (IllegalStateException closing) {
            return WriteOutcome.SKIPPED;
        }
        try {
            // 用 get() 而不是 join()：程序退出时写线程可能被强停，join() 既等不到完成也不响应中断，
            // 会把打开仓库的后台线程一起挂住（§3.6 ⑧ 退出最坏只等 3 秒）
            done.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return WriteOutcome.FAILED;
        } catch (ExecutionException e) {
            return WriteOutcome.FAILED;
        } catch (CancellationException discarded) {
            // 退出时被丢弃的排队任务：这就是"没有写"，不是失败，状态栏不必报警
            return WriteOutcome.SKIPPED;
        }
        return outcome.get();
    }

    /**
     * 删除一个仓库的整个缓存目录（#19"清除全部缓存"、#20 移除仓库时使用）。
     *
     * <p>与写 CSV 排在同一条写线程队列上：并发删除与写入不会互相踩到"删了一半的目录"（§3.6）。
     *
     * @return 目录存在且已删除时为 true；不存在、只读模式或写线程已关闭时为 false
     */
    public boolean delete(String repoId) {
        Path dir = directory(repoId);
        return runQueued(() -> deleteRecursively(dir), false);
    }

    /**
     * 启动时清理残留的缓存目录（§3.6①）：只列出 {@code cache/} 下的子目录名，删掉没有对应仓库记录的，
     * 不读取任何缓存内容——否则启动时间会随仓库数量增长。
     *
     * @param liveRepoIds 仍然存在的仓库记录（含已归档的）
     * @return 删除的目录数
     */
    public int deleteOrphanedCaches(Set<String> liveRepoIds) {
        Objects.requireNonNull(liveRepoIds, "liveRepoIds");
        Set<String> live = Set.copyOf(liveRepoIds);
        return runQueued(() -> deleteOrphanedNow(live), 0);
    }

    /** 在写线程上删掉没有记录的缓存目录；只在写线程执行。 */
    private int deleteOrphanedNow(Set<String> liveRepoIds) {
        Path cache = data.cacheDirectory();
        if (!Files.isDirectory(cache)) {
            return 0;
        }
        int deleted = 0;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(cache)) {
            for (Path entry : entries) {
                if (!Files.isDirectory(entry)) {
                    // 只认目录；散落的文件不动，免得误删用户自己放进去的东西
                    continue;
                }
                if (liveRepoIds.contains(entry.getFileName().toString())) {
                    continue;
                }
                if (deleteRecursively(entry)) {
                    deleted++;
                }
            }
        } catch (IOException e) {
            // 清理失败不影响启动：残留目录会在下次启动时再试
            return deleted;
        }
        return deleted;
    }

    /**
     * 把一次目录操作排到写线程并等它结束。只读模式（没有执行器）或执行器已关闭时返回 {@code fallback}。
     */
    private <T> T runQueued(Supplier<T> action, T fallback) {
        if (executor == null) {
            return fallback;
        }
        AtomicReference<T> result = new AtomicReference<>(fallback);
        CompletableFuture<Void> done;
        try {
            done = executor.submitJob(() -> result.set(action.get()));
        } catch (IllegalStateException closing) {
            return fallback;
        }
        try {
            done.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return fallback;
        } catch (ExecutionException | CancellationException e) {
            return fallback;
        }
        return result.get();
    }

    // ---------------------------------------------------------------- 写入

    private WriteOutcome writeAll(BuildRequest request, BooleanSupplier cancelled) {
        Path dir = data.cacheDirectory(CacheMeta.requireCanonicalUuid(request.repoId()));
        Path metaFile = dir.resolve(META_FILE);
        Path commitsFile = dir.resolve(COMMITS_FILE);
        Path changesFile = dir.resolve(CHANGES_FILE);
        try {
            Files.createDirectories(dir);
            // 第一步：先让旧缓存作废。此后任何时刻中断，读到的都是"没有 meta"→ 下次全量重建
            Files.deleteIfExists(metaFile);
            Path commitsTemp = writer.writeTemp(commitsFile,
                    out -> writeCommits(out, request.commits(), cancelled));
            Path changesTemp;
            try {
                changesTemp = writer.writeTemp(changesFile,
                        out -> writeChanges(out, request.commits(), cancelled));
            } catch (IOException | RuntimeException e) {
                AtomicFileWriter.deleteQuietly(commitsTemp);
                throw e;
            }
            // 两个 CSV 都写完了，但用户可能正好在这一刻点了取消：不能再往磁盘上落任何东西
            checkCancelled(cancelled);
            AtomicFileWriter.moveIntoPlace(commitsTemp, commitsFile);
            AtomicFileWriter.moveIntoPlace(changesTemp, changesFile);
            // 最后写 meta.json：它一出现，缓存就是完整的。写之前再查一次取消，
            // 否则"CSV 已就位、meta 也写了"就说明取消被吞掉了（§2.3.2 取消、§3.7 表 18）
            checkCancelled(cancelled);
            CacheMeta meta = new CacheMeta(SCHEMA_VERSION, request.repoId(), request.headRef(),
                    request.headHash(), request.commits().size(), countFileChanges(request.commits()),
                    request.gitVersion(), OffsetDateTime.now(clock), CacheMeta.BuildMode.FULL);
            writer.writeStreaming(metaFile, out -> out.write(meta.toJson()));
            return WriteOutcome.WRITTEN;
        } catch (WriteCancelled cancelledWrite) {
            deleteLeftovers(metaFile, commitsFile, changesFile);
            return WriteOutcome.CANCELLED;
        } catch (IOException | RuntimeException e) {
            deleteLeftovers(metaFile, commitsFile, changesFile);
            return WriteOutcome.FAILED;
        }
    }

    /** 收尾阶段也要能取消：只剩 meta.json 没写时点取消，这次就当作没写过。 */
    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            throw new WriteCancelled();
        }
    }

    /** 提交说明、作者名等按 §3.4.7 截断；按字符数算，一个汉字算一个字符。 */
    private static void writeCommits(Writer out, List<CommitRecord> commits, BooleanSupplier cancelled)
            throws IOException {
        writeCsv(out, COMMIT_COLUMNS, printer -> {
            for (CommitRecord commit : commits) {
                if (cancelled.getAsBoolean()) {
                    throw new WriteCancelled();
                }
                printer.printRecord(commitValues(commit));
            }
        });
    }

    private static List<Object> commitValues(CommitRecord commit) {
        List<Object> values = new ArrayList<>(COMMIT_COLUMNS.size());
        values.add(commit.hash());
        values.add(String.join(" ", commit.parentHashes()));
        values.add(truncate(commit.authorName(), MAX_AUTHOR_NAME));
        values.add(truncate(commit.authorEmail(), MAX_AUTHOR_EMAIL));
        if (commit.authorTime().isPresent()) {
            AuthorTime time = commit.authorTime().get();
            values.add(time.epochSecond());
            values.add(time.tzOffsetMinutes());
        } else {
            // 时间未知的提交（1970 年以前）：两列同时为空（§3.4.7）
            values.add(null);
            values.add(null);
        }
        values.add(truncate(commit.subject(), MAX_SUBJECT));
        values.add(commit.filesChanged());
        values.add(commit.additions());
        values.add(commit.deletions());
        return values;
    }

    private static void writeChanges(Writer out, List<CommitRecord> commits, BooleanSupplier cancelled)
            throws IOException {
        writeCsv(out, CHANGE_COLUMNS, printer -> {
            for (CommitRecord commit : commits) {
                for (FileChange change : commit.fileChanges()) {
                    if (cancelled.getAsBoolean()) {
                        throw new WriteCancelled();
                    }
                    printer.printRecord(List.of(
                            commit.hash(),
                            truncate(change.path(), MAX_PATH),
                            change.oldPath() == null ? "" : truncate(change.oldPath(), MAX_PATH),
                            change.changeType().name(),
                            change.additions(),
                            change.deletions(),
                            change.binary()));
                }
            }
        });
    }

    /** 两个 CSV 的骨架完全一样：BOM、表头、若干行、flush（不能 close，见 {@link AtomicFileWriter}）。 */
    private static void writeCsv(Writer out, List<String> columns, CsvBody body) throws IOException {
        // 带 BOM：Excel 打开时中文才不乱码（§3.4.1）
        out.write('\uFEFF');
        CSVPrinter printer = new CSVPrinter(out, WRITE_FORMAT);
        printer.printRecord(columns);
        body.print(printer);
        // 只 flush 不 close：关闭会把底层的 channel 一起关掉，force 还没调用
        printer.flush();
    }

    private static int countFileChanges(List<CommitRecord> commits) {
        int total = 0;
        for (CommitRecord commit : commits) {
            total += commit.fileChanges().size();
        }
        return total;
    }

    /** 截断到 {@code max} 个字符，且不把一个代理对（Emoji 等）切成两半。 */
    static String truncate(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int end = max;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    // ---------------------------------------------------------------- 读取

    private static Map<String, List<FileChange>> readChanges(Path file, CacheMeta meta)
            throws CacheCorruptedException {
        Map<String, List<FileChange>> byCommit = new LinkedHashMap<>();
        // (commit_hash, path) 联合唯一（§3.4.8 表 16）：同一提交里出现两条相同路径，说明文件被改坏了
        Set<String> keys = new HashSet<>();
        int rows = readRows(file, CHANGE_COLUMNS, row -> {
            String hash = row.get("commit_hash");
            FileChange change = parseChange(row);
            if (!keys.add(hash + '\u0000' + change.path())) {
                throw new IllegalStateException("重复的文件变更：" + hash + " / " + change.path());
            }
            byCommit.computeIfAbsent(hash, key -> new ArrayList<>()).add(change);
        });
        if (rows != meta.fileChangeCount()) {
            throw new CacheCorruptedException(CHANGES_FILE + " 有 " + rows + " 行，meta.json 记录的是 "
                    + meta.fileChangeCount() + " 行");
        }
        return byCommit;
    }

    private static FileChange parseChange(CSVRecord row) {
        String oldPath = row.get("old_path");
        return new FileChange(
                row.get("path"),
                oldPath.isEmpty() ? null : oldPath,
                parseChangeType(row.get("change_type")),
                parseInt(row, "additions"),
                parseInt(row, "deletions"),
                parseBoolean(row, "binary"));
    }

    /**
     * 变更类型必须是单个枚举名（{@code A/M/D/R/C/T}）。这里不用
     * {@link ChangeType#fromRawStatus}：那个方法接受 git 的原始状态字段（如 {@code R100}），
     * 而缓存里写的一直是枚举名，出现别的东西就说明文件不是本程序写的。
     */
    private static ChangeType parseChangeType(String text) {
        if (text == null || text.length() != 1) {
            throw new IllegalArgumentException("change_type 不是单个字母: " + text);
        }
        try {
            return ChangeType.valueOf(text);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知的 change_type: " + text, e);
        }
    }

    /** binary 只接受 {@code true} / {@code false}：空串或 {@code yes} 会被 Boolean.parseBoolean 悄悄当成 false。 */
    private static boolean parseBoolean(CSVRecord row, String column) {
        String text = row.get(column);
        if ("true".equals(text)) {
            return true;
        }
        if ("false".equals(text)) {
            return false;
        }
        throw new IllegalArgumentException(column + " 必须是 true 或 false：" + text);
    }

    private static List<CommitRecord> readCommits(Path file, CacheMeta meta,
                                                  Map<String, List<FileChange>> changes)
            throws CacheCorruptedException {
        List<CommitRecord> commits = new ArrayList<>(meta.commitCount());
        Set<String> hashes = new HashSet<>();
        int rows = readRows(file, COMMIT_COLUMNS, row -> {
            CommitRecord commit = parseCommit(row, changes);
            if (!hashes.add(commit.hash())) {
                throw new IllegalStateException("重复的提交 " + commit.hash());
            }
            commits.add(commit);
        });
        if (rows != meta.commitCount()) {
            throw new CacheCorruptedException(COMMITS_FILE + " 有 " + rows + " 行，meta.json 记录的是 "
                    + meta.commitCount() + " 行");
        }
        for (String hash : changes.keySet()) {
            if (!hashes.contains(hash)) {
                // 孤儿行：文件变更指向一条不在 commits.csv 里的提交（§3.3.3 第 5 步）
                throw new CacheCorruptedException(CHANGES_FILE + " 中有找不到所属提交的行：" + hash);
            }
        }
        return List.copyOf(commits);
    }

    private static CommitRecord parseCommit(CSVRecord row, Map<String, List<FileChange>> changes) {
        String hash = row.get("hash");
        String parents = row.get("parent_hashes");
        CommitRecord commit = new CommitRecord(
                hash,
                parents.isBlank() ? List.of() : List.of(parents.split(" ")),
                row.get("author_name"),
                row.get("author_email"),
                parseAuthorTime(row),
                row.get("subject"),
                changes.getOrDefault(hash, List.of()));
        // 汇总列必须与文件变更对得上（§3.4.7 表 15）：这三列被改成别的数字时，界面上的
        // "改了 N 个文件、+X/−Y"就会与文件列表矛盾，只能整份丢弃
        requireSummary(row, "files_changed", commit.filesChanged());
        requireSummary(row, "additions", commit.additions());
        requireSummary(row, "deletions", commit.deletions());
        return commit;
    }

    private static void requireSummary(CSVRecord row, String column, int expected) {
        int actual = parseInt(row, column);
        if (actual != expected) {
            throw new IllegalStateException(column + " 写的是 " + actual + "，文件变更算出的是 " + expected);
        }
    }

    /** 两列要么都有、要么都没有；只有一列说明文件被改坏了。 */
    private static Optional<AuthorTime> parseAuthorTime(CSVRecord row) {
        String seconds = row.get("author_time");
        String offset = row.get("tz_offset");
        if (seconds.isEmpty() && offset.isEmpty()) {
            return Optional.empty();
        }
        if (seconds.isEmpty() || offset.isEmpty()) {
            throw new IllegalArgumentException("author_time 与 tz_offset 必须同时为空或同时有值");
        }
        return Optional.of(new AuthorTime(parseLong(row, "author_time"), parseInt(row, "tz_offset")));
    }

    /**
     * 逐行读取并核对表头，返回数据行数。
     *
     * <p>表头按列名比对而不是按位置：列序变了说明文件是不认识的版本，直接作废比"读到错位的字段"安全。
     */
    private static int readRows(Path file, List<String> columns, RowConsumer consumer)
            throws CacheCorruptedException {
        int rows = 0;
        try (Reader reader = readerWithoutBom(file);
             CSVParser parser = CSVParser.parse(reader, READ_FORMAT)) {
            List<String> header = parser.getHeaderNames();
            if (!header.equals(columns)) {
                throw new CacheCorruptedException(file.getFileName() + " 的表头与约定不符：" + header);
            }
            for (CSVRecord row : parser) {
                if (row.size() != columns.size()) {
                    throw new CacheCorruptedException(file.getFileName() + " 第 " + (rows + 2)
                            + " 行有 " + row.size() + " 列，应为 " + columns.size() + " 列");
                }
                consumer.accept(row);
                rows++;
            }
        } catch (IOException | UncheckedIOException | IllegalArgumentException | IllegalStateException e) {
            throw new CacheCorruptedException(file.getFileName() + " 读取失败：" + e.getMessage(), e);
        }
        return rows;
    }

    /** 读取时跳过可能存在的 BOM（文件由本程序写出时一定有，见 {@link #writeCsv}）。 */
    private static Reader readerWithoutBom(Path file) throws IOException {
        PushbackReader reader = new PushbackReader(Files.newBufferedReader(file, StandardCharsets.UTF_8), 1);
        int first = reader.read();
        if (first != -1 && first != '\uFEFF') {
            reader.unread(first);
        }
        return reader;
    }

    @FunctionalInterface
    private interface RowConsumer {
        void accept(CSVRecord row);
    }

    /** 往 CSV 里写行；允许抛 {@link IOException}（{@code Consumer} 不行）。 */
    @FunctionalInterface
    private interface CsvBody {
        void print(CSVPrinter printer) throws IOException;
    }

    // ---------------------------------------------------------------- 工具

    private static int parseInt(CSVRecord row, String column) {
        String text = row.get(column);
        if (text.isEmpty()) {
            throw new IllegalArgumentException(column + " 不能为空");
        }
        return Integer.parseInt(text);
    }

    private static long parseLong(CSVRecord row, String column) {
        String text = row.get(column);
        if (text.isEmpty()) {
            throw new IllegalArgumentException(column + " 不能为空");
        }
        return Long.parseLong(text);
    }

    /** 三个文件的临时文件都清掉：取消或失败时不能留下任何 {@code .tmp}。 */
    private static void deleteLeftovers(Path metaFile, Path commitsFile, Path changesFile) {
        AtomicFileWriter.deleteQuietly(AtomicFileWriter.tempFileFor(metaFile));
        AtomicFileWriter.deleteQuietly(AtomicFileWriter.tempFileFor(commitsFile));
        AtomicFileWriter.deleteQuietly(AtomicFileWriter.tempFileFor(changesFile));
    }

    private static boolean deleteRecursively(Path directory) {
        try (var paths = Files.walk(directory)) {
            List<Path> all = paths.sorted(Comparator.reverseOrder()).toList();
            for (Path path : all) {
                Files.deleteIfExists(path);
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** 写缓存期间用户点了取消（§2.3.2"取消"）；不是错误，只是这次不写了。 */
    private static final class WriteCancelled extends RuntimeException {

        private static final long serialVersionUID = 1L;

        WriteCancelled() {
            super("写入缓存时被取消");
        }
    }
}
