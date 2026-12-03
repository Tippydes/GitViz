package edu.pbl.gitviz.persistence;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import edu.pbl.gitviz.model.BookmarkRules;
import edu.pbl.gitviz.model.CommitBookmark;

import java.nio.file.Path;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * bookmarks.json 的内存副本与写入（§3.4.5）。
 *
 * <p>启动时经 {@link JsonDocumentLoader} 完成版本检查、损坏隔离、备份恢复与逐条字段校验。
 * 同一仓库的同一提交最多一条书签，由 {@code (repoId, commitHash)} 联合唯一约束保证。
 */
public final class BookmarkStore {

    /** bookmarks.json 的顶层结构。 */
    static final class FileFormat {

        int schemaVersion;
        List<CommitBookmark> bookmarks;

        FileFormat(int schemaVersion, List<CommitBookmark> bookmarks) {
            this.schemaVersion = schemaVersion;
            this.bookmarks = bookmarks;
        }
    }

    private final Consumer<String> writeSink;
    private final int schemaVersion;
    private final boolean persistent;

    private final List<CommitBookmark> bookmarks = new ArrayList<>();
    private final Map<String, CommitBookmark> byBookmarkId = new HashMap<>();
    private final Map<RepoCommitKey, CommitBookmark> byRepoAndCommit = new HashMap<>();

    private record RepoCommitKey(String repoId, String commitHash) {
    }

    private BookmarkStore(Consumer<String> writeSink, int schemaVersion, boolean persistent) {
        this.writeSink = Objects.requireNonNull(writeSink, "writeSink");
        this.schemaVersion = schemaVersion;
        this.persistent = persistent;
    }

    /** 读取共享运行时中的 bookmarks.json。 */
    public static BookmarkStore load(PersistenceRuntime runtime) {
        Objects.requireNonNull(runtime, "runtime");
        Path file = runtime.dataDirectory().bookmarksFile();
        JsonDocumentLoader.LoadOutcome<List<CommitBookmark>> outcome =
                JsonDocumentLoader.load(runtime, documentSpec(file, GitVizJson.SCHEMA_VERSION, Map.of()));
        return buildStore(outcome, content -> runtime.submitWrite(file, content));
    }

    /** 直接指定目录与写线程的便捷入口（供持久化层单测使用）。 */
    public static BookmarkStore load(DataDirectory data, PersistenceExecutor executor, Clock clock) {
        Objects.requireNonNull(data, "data");
        Objects.requireNonNull(executor, "executor");
        Objects.requireNonNull(clock, "clock");
        Path file = data.bookmarksFile();
        JsonDocumentLoader.LoadOutcome<List<CommitBookmark>> outcome = JsonDocumentLoader.load(
                clock, AppLog.disabled(), false, executor::submit, notice -> { },
                documentSpec(file, GitVizJson.SCHEMA_VERSION, Map.of()));
        return buildStore(outcome, content -> executor.submit(file, content));
    }

    private static BookmarkStore buildStore(
            JsonDocumentLoader.LoadOutcome<List<CommitBookmark>> outcome, Consumer<String> writeSink) {
        BookmarkStore store = new BookmarkStore(writeSink, outcome.loadedSchemaVersion(), outcome.persistent());
        for (CommitBookmark bookmark : outcome.value()) {
            store.add(bookmark);
        }
        return store;
    }

    private static JsonDocumentLoader.JsonDocumentSpec<List<CommitBookmark>> documentSpec(
            Path file, int currentVersion, Map<Integer, SchemaMigration> migrations) {
        return new JsonDocumentLoader.JsonDocumentSpec<>(
                file,
                "书签",
                "空列表",
                currentVersion,
                migrations,
                BookmarkStore::decodeBookmarks,
                List::of,
                bookmarks -> serialize(currentVersion, bookmarks),
                JsonDocumentLoader.ValidationMode.LIST
        );
    }

    private static String serialize(int schemaVersion, List<CommitBookmark> bookmarks) {
        return GitVizJson.toJson(new FileFormat(schemaVersion, new ArrayList<>(bookmarks)));
    }

    private static List<CommitBookmark> decodeBookmarks(JsonObject root, JsonDocumentLoader.DecodeContext ctx) {
        JsonElement bookmarksEl = root.get("bookmarks");
        if (bookmarksEl == null || !bookmarksEl.isJsonArray()) {
            throw new IllegalStateException("bookmarks 必须是 JSON 数组");
        }
        JsonArray array = bookmarksEl.getAsJsonArray();
        List<CommitBookmark> loaded = new ArrayList<>(array.size());
        Set<String> seenIds = new HashSet<>();
        Set<RepoCommitKey> seenRepoCommits = new HashSet<>();

        for (int i = 0; i < array.size(); i++) {
            JsonElement item = array.get(i);
            if (!item.isJsonObject()) {
                ctx.markRecordSkipped("第 " + i + " 条不是 JSON 对象");
                continue;
            }
            try {
                CommitBookmark bookmark = decodeBookmark(item.getAsJsonObject());
                if (!seenIds.add(bookmark.bookmarkId())) {
                    throw new IllegalArgumentException("重复 bookmarkId：" + bookmark.bookmarkId());
                }
                RepoCommitKey repoCommitKey = new RepoCommitKey(bookmark.repoId(), bookmark.commitHash());
                if (!seenRepoCommits.add(repoCommitKey)) {
                    seenIds.remove(bookmark.bookmarkId());
                    throw new IllegalArgumentException("同一仓库的同一提交存在多条书签");
                }
                loaded.add(bookmark);
            } catch (IllegalArgumentException e) {
                ctx.markRecordSkipped("第 " + i + " 条无效（" + e.getMessage() + "）");
            }
        }
        return List.copyOf(loaded);
    }

    private static CommitBookmark decodeBookmark(JsonObject obj) {
        String bookmarkId = JsonFieldReader.requireUuid(obj, "bookmarkId");
        String repoId = JsonFieldReader.requireUuid(obj, "repoId");
        String commitHash = JsonFieldReader.requireString(obj, "commitHash", 40, 64);
        String subjectSnapshot = JsonFieldReader.optionalString(
                obj, "subjectSnapshot", BookmarkRules.MAX_SUBJECT_SNAPSHOT_LENGTH);
        String authorSnapshot = JsonFieldReader.requireString(
                obj, "authorSnapshot", 0, BookmarkRules.MAX_AUTHOR_SNAPSHOT_LENGTH);
        OffsetDateTime commitTimeSnapshot = JsonFieldReader.optionalOffsetDateTime(obj, "commitTimeSnapshot");
        String note = JsonFieldReader.optionalString(
                obj, "note", BookmarkRules.MAX_NOTE_LENGTH);
        List<String> tags = requireTags(obj, "tags");
        OffsetDateTime createdAt = JsonFieldReader.requireOffsetDateTime(obj, "createdAt");
        OffsetDateTime updatedAt = JsonFieldReader.requireOffsetDateTime(obj, "updatedAt");

        return new CommitBookmark(bookmarkId, repoId, commitHash, subjectSnapshot, authorSnapshot,
                commitTimeSnapshot, note, tags, createdAt, updatedAt);
    }

    private static List<String> requireTags(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonArray()) {
            throw new IllegalArgumentException(key + " 必须是字符串数组");
        }
        JsonArray array = el.getAsJsonArray();
        List<String> tags = new ArrayList<>(array.size());
        for (JsonElement item : array) {
            if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException(key + " 中的每一项都必须是字符串");
            }
            tags.add(item.getAsString());
        }
        return tags;
    }

    /** 全部书签，顺序与文件中的一致。 */
    public synchronized List<CommitBookmark> bookmarks() {
        return List.copyOf(bookmarks);
    }

    /** 按联合唯一键查找。 */
    public synchronized Optional<CommitBookmark> find(String repoId, String commitHash) {
        return Optional.ofNullable(byRepoAndCommit.get(new RepoCommitKey(repoId, commitHash)));
    }

    /** 按主键查找。 */
    public synchronized Optional<CommitBookmark> findByBookmarkId(String bookmarkId) {
        return Optional.ofNullable(byBookmarkId.get(bookmarkId));
    }

    /** 某仓库的全部书签；孤儿 repoId 的过滤在服务层结合仓库索引完成。 */
    public synchronized List<CommitBookmark> forRepository(String repoId) {
        return bookmarks.stream().filter(bookmark -> bookmark.repoId().equals(repoId)).toList();
    }

    /**
     * 写入内存并立即排队整文件重写。
     *
     * @return 是否允许写回磁盘；只读或高版本文件为 false，内存修改仍保留
     * @throws IllegalArgumentException bookmarkId 或 (repoId, commitHash) 与另一条记录冲突
     */
    public synchronized boolean put(CommitBookmark bookmark) {
        Objects.requireNonNull(bookmark, "bookmark");
        CommitBookmark sameId = byBookmarkId.get(bookmark.bookmarkId());
        CommitBookmark sameRepoCommit = byRepoAndCommit.get(
                new RepoCommitKey(bookmark.repoId(), bookmark.commitHash()));
        if (sameId != null && (!sameId.repoId().equals(bookmark.repoId())
                || !sameId.commitHash().equals(bookmark.commitHash()))) {
            throw new IllegalArgumentException("已有书签不能改挂到另一仓库或提交");
        }
        if (sameRepoCommit != null && !sameRepoCommit.bookmarkId().equals(bookmark.bookmarkId())) {
            throw new IllegalArgumentException("该仓库的这次提交已经有书签");
        }
        if (sameId == null) {
            bookmarks.add(bookmark);
        } else {
            int index = bookmarks.indexOf(sameId);
            if (index >= 0) {
                bookmarks.set(index, bookmark);
            } else {
                bookmarks.add(bookmark);
            }
            byRepoAndCommit.remove(new RepoCommitKey(sameId.repoId(), sameId.commitHash()));
        }
        byBookmarkId.put(bookmark.bookmarkId(), bookmark);
        byRepoAndCommit.put(new RepoCommitKey(bookmark.repoId(), bookmark.commitHash()), bookmark);
        save();
        return persistent;
    }

    /**
     * 按主键删除并立即写盘。
     *
     * @return 是否允许写回磁盘；记录不存在时仍返回当前可写状态
     */
    public synchronized boolean delete(String bookmarkId) {
        CommitBookmark removed = byBookmarkId.remove(bookmarkId);
        if (removed != null) {
            bookmarks.remove(removed);
            byRepoAndCommit.remove(new RepoCommitKey(removed.repoId(), removed.commitHash()));
            save();
        }
        return persistent;
    }

    /**
     * 删除某仓库的全部书签，只写一次盘（§3.7"一并删除仓库"的第一步）。
     *
     * <p>逐条 {@link #delete} 会把整文件重写 N 次，而且中途失败会留下删了一半的状态；
     * 这里先在内存里筛出来，一次写完。
     *
     * @return 删除的条数
     */
    public synchronized int deleteForRepository(String repoId) {
        Objects.requireNonNull(repoId, "repoId");
        List<CommitBookmark> removed = bookmarks.stream()
                .filter(bookmark -> bookmark.repoId().equals(repoId))
                .toList();
        if (removed.isEmpty()) {
            return 0;
        }
        bookmarks.removeAll(removed);
        for (CommitBookmark bookmark : removed) {
            byBookmarkId.remove(bookmark.bookmarkId());
            byRepoAndCommit.remove(new RepoCommitKey(bookmark.repoId(), bookmark.commitHash()));
        }
        save();
        return removed.size();
    }

    /** 当前运行是否允许把 bookmarks.json 写回磁盘。 */
    public boolean canPersist() {
        return persistent;
    }

    private void add(CommitBookmark bookmark) {
        bookmarks.add(bookmark);
        byBookmarkId.put(bookmark.bookmarkId(), bookmark);
        byRepoAndCommit.put(new RepoCommitKey(bookmark.repoId(), bookmark.commitHash()), bookmark);
    }

    private void save() {
        if (persistent) {
            writeSink.accept(serialize(schemaVersion, bookmarks));
        }
    }
}
