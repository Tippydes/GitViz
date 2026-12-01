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
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * 分析缓存 {@code cache/{repoId}/}（§3.2 表 7、§3.4.6～§3.4.8）。
 *
 * <p>缓存是"打开仓库"的加速手段，不是数据的来源：Git 仓库始终是唯一的数据来源，所以缓存出现任何
 * 问题（文件缺失、格式不认识、行数不符、孤儿行）都直接丢弃、转为全量构建，不做任何修复（§3.7）。
 *
 * <p>三个文件的写入顺序是刻意安排的：先删除旧的 {@code meta.json}，再把两个 CSV 写到 {@code .tmp}
 * 并原子替换，最后写入新的 {@code meta.json}。因此 {@code meta.json} 相当于"缓存完整"的标记——
 * 任何时刻崩溃或取消，下次打开都找不到它，也就不会读到"新 CSV + 旧 meta"或"半个 CSV"的组合（§2.3.2②）。
 *
 * <p>线程约定：{@link #inspect}、{@link #read}、{@link #delete} 在打开仓库的后台线程调用；
 * {@link #write} 会把实际写入排到持久化的写线程上并等它完成，以保证"缓存写完才写 repositories.json"。
 * 所有方法都内部同步，{@link #setEnabled} 可以在界面线程调用（#19 的缓存开关）。
 */
public final class CacheStore {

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

        /**
         * 无法判定，按"没有缓存"处理：缓存被关闭、没有缓存组件（单元测试），或这个仓库还没有记录
         * （第一次打开时必然如此，因为没有记录就没有以 repoId 命名的缓存目录）。
         */
        public static Lookup notAvailable() {
            return of(Kind.MISSING);
        }

        public boolean isHit() {
            return kind == Kind.HIT;
        }

        /** P2"检查缓存"一行括号里的结论。 */
        public String conclusion() {
            return switch (kind) {
                case DISABLED -> "未启用缓存";
                case MISSING -> "需全量构建（还没有缓存）";
                case UNREADABLE -> "需全量构建（元信息无法读取）";
                case VERSION_MISMATCH -> "需全量构建（缓存格式版本不同）";
                case REPO_ID_MISMATCH -> "需全量构建（缓存不属于该仓库）";
                case HEAD_CHANGED -> "HEAD 已变化，需全量构建";
                case HIT -> "缓存命中";
            };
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
            requireUuid(repoId);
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
    /** 只读模式下为 null：缓存可以读，但不能写（§3.7 表 18）。 */
    private final PersistenceExecutor executor;
    private final AtomicFileWriter writer = new AtomicFileWriter();

    /** 缓存总开关；默认开启，设置页（#19）接进来后由它改写。 */
    private volatile boolean enabled = true;

    CacheStore(DataDirectory data, Clock clock, PersistenceExecutor executor) {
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
        return data.cacheDirectory(requireUuid(repoId));
    }

    /**
     * 判定缓存是否可用（§2.3.2②）。只读 meta.json，不读 CSV：判定要尽可能快，
     * 两个 CSV 等到真命中之后才读。
     *
     * @param headHash 当前 HEAD；与 meta 中记录的一致才算命中
     */
    public Lookup inspect(String repoId, String headHash) {
        Objects.requireNonNull(headHash, "headHash");
        String id = requireUuid(repoId);
        if (!enabled) {
            return Lookup.of(Lookup.Kind.DISABLED);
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
        String id = requireUuid(repoId);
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
            done.join();
        } catch (CompletionException e) {
            return WriteOutcome.FAILED;
        }
        return outcome.get();
    }

    /** 删除一个仓库的整个缓存目录（#19"清除全部缓存"、#20 移除仓库时使用）。 */
    public synchronized boolean delete(String repoId) {
        Path dir = directory(repoId);
        if (!Files.isDirectory(dir)) {
            return false;
        }
        return deleteRecursively(dir);
    }

    /**
     * 启动时清理残留的缓存目录（§3.6①）：只列出 {@code cache/} 下的子目录名，删掉没有对应仓库记录的，
     * 不读取任何缓存内容——否则启动时间会随仓库数量增长。
     *
     * @param liveRepoIds 仍然存在的仓库记录（含已归档的）
     * @return 删除的目录数
     */
    public synchronized int deleteOrphanedCaches(Set<String> liveRepoIds) {
        Objects.requireNonNull(liveRepoIds, "liveRepoIds");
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

    // ---------------------------------------------------------------- 写入

    private WriteOutcome writeAll(BuildRequest request, BooleanSupplier cancelled) {
        Path dir = data.cacheDirectory(requireUuid(request.repoId()));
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
                deleteQuietly(commitsTemp);
                throw e;
            }
            AtomicFileWriter.moveIntoPlace(commitsTemp, commitsFile);
            AtomicFileWriter.moveIntoPlace(changesTemp, changesFile);
            // 最后写 meta.json：它一出现，缓存就是完整的
            CacheMeta meta = new CacheMeta(SCHEMA_VERSION, request.repoId(), request.headRef(),
                    request.headHash(), request.commits().size(), countFileChanges(request.commits()),
                    request.gitVersion(), OffsetDateTime.now(clock), CacheMeta.BuildMode.FULL);
            writer.writeStreaming(metaFile, out -> out.write(meta.toJson()));
            return WriteOutcome.WRITTEN;
        } catch (WriteCancelled cancelledWrite) {
            deleteLeftovers(commitsFile, changesFile);
            return WriteOutcome.CANCELLED;
        } catch (IOException | RuntimeException e) {
            deleteLeftovers(commitsFile, changesFile);
            return WriteOutcome.FAILED;
        }
    }

    /** 提交说明、作者名等按 §3.4.7 截断；按字符数算，一个汉字算一个字符。 */
    private static void writeCommits(Writer out, List<CommitRecord> commits, BooleanSupplier cancelled)
            throws IOException {
        // 带 BOM：Excel 打开时中文才不乱码（§3.4.1）
        out.write('\uFEFF');
        CSVPrinter printer = new CSVPrinter(out, WRITE_FORMAT);
        printer.printRecord(COMMIT_COLUMNS);
        for (CommitRecord commit : commits) {
            if (cancelled.getAsBoolean()) {
                throw new WriteCancelled();
            }
            printer.printRecord(commitValues(commit));
        }
        // 只 flush 不 close：关闭会把底层的 channel 一起关掉，force 还没调用
        printer.flush();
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
        out.write('\uFEFF');
        CSVPrinter printer = new CSVPrinter(out, WRITE_FORMAT);
        printer.printRecord(CHANGE_COLUMNS);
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
        int rows = readRows(file, CHANGE_COLUMNS, row -> {
            String hash = row.get("commit_hash");
            FileChange change = parseChange(row);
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
                ChangeType.fromRawStatus(row.get("change_type")),
                parseInt(row, "additions"),
                parseInt(row, "deletions"),
                Boolean.parseBoolean(row.get("binary")));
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
        return new CommitRecord(
                hash,
                parents.isBlank() ? List.of() : List.of(parents.split(" ")),
                row.get("author_name"),
                row.get("author_email"),
                parseAuthorTime(row),
                row.get("subject"),
                changes.getOrDefault(hash, List.of()));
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

    /** 读取时跳过可能存在的 BOM（文件由本程序写出时一定有，见 {@link #writeCommits}）。 */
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

    private static String requireUuid(String repoId) {
        Objects.requireNonNull(repoId, "repoId");
        try {
            // 目录名直接用 repoId：不校验的话，一个被手工改成 ".." 的记录就能读到数据目录之外
            return UUID.fromString(repoId).toString();
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("repoId 不是 UUID: " + repoId, e);
        }
    }

    private static void deleteLeftovers(Path commitsFile, Path changesFile) {
        deleteQuietly(AtomicFileWriter.tempFileFor(commitsFile));
        deleteQuietly(AtomicFileWriter.tempFileFor(changesFile));
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // 删不掉也无妨：后缀是 .tmp，下次启动会清理
        }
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
