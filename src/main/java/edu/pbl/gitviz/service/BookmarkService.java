package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.BookmarkRules;
import edu.pbl.gitviz.model.CommitBookmark;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.persistence.BookmarkStore;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 书签服务门面：持有 bookmarks.json 的内存副本，并结合仓库索引完成孤儿过滤、创建快照与保存。
 *
 * <p>书签在应用启动时读入一次；孤儿 repoId 的书签不删除也不显示，只记录日志（§3.3.3 第 2 步）。
 */
public final class BookmarkService {

    /** 保存结果：内存中的新对象，以及本次修改是否允许写回磁盘。 */
    public record SaveResult(CommitBookmark bookmark, boolean persisted) {
        public SaveResult {
            Objects.requireNonNull(bookmark, "bookmark");
        }
    }

    /** 删除结果：是否确实删除了内存记录，以及本次修改是否允许写回磁盘。 */
    public record DeleteResult(boolean removed, boolean persisted) {
    }

    private final BookmarkStore store;
    private final Clock clock;
    private final RepositoryRegistry registry;
    private final Map<String, List<CommitBookmark>> byRepoId;

    private BookmarkService(BookmarkStore store, Clock clock, RepositoryRegistry registry,
                            Map<String, List<CommitBookmark>> byRepoId) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.byRepoId = new HashMap<>(byRepoId);
    }

    /** 在共享持久化生命周期上加载书签，只保留能在仓库索引中找到 repoId 的分组。 */
    public static BookmarkService open(PersistenceService persistence, RepositoryRegistry registry) {
        Objects.requireNonNull(persistence, "persistence");
        Objects.requireNonNull(registry, "registry");
        BookmarkStore store = BookmarkStore.load(persistence.runtime());
        Map<String, List<CommitBookmark>> grouped = new HashMap<>();
        for (CommitBookmark bookmark : store.bookmarks()) {
            Optional<RepositoryRecord> repository = registry.findById(bookmark.repoId());
            if (repository.isEmpty()) {
                persistence.runtime().log().warn(
                        "书签 " + bookmark.bookmarkId() + " 的 repoId 找不到所属仓库，已保留但不显示");
                continue;
            }
            grouped.computeIfAbsent(bookmark.repoId(), ignored -> new ArrayList<>()).add(bookmark);
        }
        Map<String, List<CommitBookmark>> immutable = new HashMap<>();
        for (Map.Entry<String, List<CommitBookmark>> entry : grouped.entrySet()) {
            immutable.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return new BookmarkService(store, persistence.runtime().clock(), registry, Map.copyOf(immutable));
    }

    /** 某仓库可显示的书签；未知仓库（孤儿）返回空列表。 */
    public List<CommitBookmark> forRepository(String repoId) {
        return byRepoId.getOrDefault(repoId, List.of());
    }

    /**
     * 把本仓库的书签与本次打开的提交表逐条匹配（§3.3.3 第 7 步）：匹配到为有效，匹配不到为失效。
     *
     * <p>使用会话内存中的提交表，所以关闭分析缓存（提交直接来自 {@code git log}）时同样正确；
     * 匹配结果不写回磁盘。
     */
    public List<BookmarkEntry> entries(String repoId, RepositorySession session) {
        Objects.requireNonNull(repoId, "repoId");
        Objects.requireNonNull(session, "session");
        if (!session.record().repoId().equals(repoId)) {
            throw new IllegalArgumentException("会话与书签不属于同一个仓库");
        }
        List<BookmarkEntry> entries = new ArrayList<>();
        for (CommitBookmark bookmark : forRepository(repoId)) {
            entries.add(new BookmarkEntry(bookmark, session.findCommit(bookmark.commitHash()).orElse(null)));
        }
        return List.copyOf(entries);
    }

    /** 当前仓库已加书签的提交哈希集合，供 P3 的 ★ 使用。 */
    public Set<String> bookmarkedHashes(String repoId) {
        Set<String> hashes = new LinkedHashSet<>();
        for (CommitBookmark bookmark : forRepository(repoId)) {
            hashes.add(bookmark.commitHash());
        }
        return Set.copyOf(hashes);
    }

    /** 当前仓库已有的标签，按不区分大小写去重后自然排序，供 P7 输入提示。 */
    public List<String> existingTags(String repoId) {
        List<String> tags = new ArrayList<>();
        for (CommitBookmark bookmark : forRepository(repoId)) {
            tags.addAll(bookmark.tags());
        }
        return BookmarkRules.distinctSortedTags(tags);
    }

    /** 查找当前仓库中某次提交的书签。 */
    public Optional<CommitBookmark> find(String repoId, String commitHash) {
        if (registry.findById(repoId).isEmpty()) {
            return Optional.empty();
        }
        return store.find(repoId, commitHash);
    }

    /**
     * 为 P7 准备编辑副本：已有书签时返回它本身（模型不可变，可直接编辑出新副本）；
     * 没有时创建带提交快照的新草稿。只有点击保存才会写入存储。
     */
    public CommitBookmark draftFor(String repoId, CommitRecord commit) {
        Objects.requireNonNull(repoId, "repoId");
        Objects.requireNonNull(commit, "commit");
        if (registry.findById(repoId).isEmpty()) {
            throw new IllegalArgumentException("找不到这条仓库记录，无法创建书签");
        }
        Optional<CommitBookmark> existing = store.find(repoId, commit.hash());
        if (existing.isPresent()) {
            return existing.get();
        }
        OffsetDateTime commitTime = commit.authorTime()
                .map(authorTime -> OffsetDateTime.ofInstant(
                        Instant.ofEpochSecond(authorTime.epochSecond()), authorTime.zoneOffset()))
                .orElse(null);
        OffsetDateTime now = OffsetDateTime.now(clock);
        return new CommitBookmark(
                UUID.randomUUID().toString(),
                repoId,
                commit.hash(),
                BookmarkRules.truncateSnapshot(commit.subject(),
                        BookmarkRules.MAX_SUBJECT_SNAPSHOT_LENGTH),
                BookmarkRules.truncateSnapshot(commit.authorName(),
                        BookmarkRules.MAX_AUTHOR_SNAPSHOT_LENGTH),
                commitTime,
                "",
                List.of(),
                now,
                now);
    }

    /** 保存书签并立即排队写盘；只读或高版本文件返回 persisted=false。 */
    public SaveResult save(CommitBookmark bookmark) {
        Objects.requireNonNull(bookmark, "bookmark");
        if (registry.findById(bookmark.repoId()).isEmpty()) {
            throw new IllegalArgumentException("找不到书签所属的仓库记录");
        }
        boolean persisted = store.put(bookmark);
        refreshGroup(bookmark.repoId());
        return new SaveResult(bookmark, persisted);
    }

    /** 把 P7 的笔记与标签写入编辑副本，并立即尝试持久化。 */
    public SaveResult saveEdits(CommitBookmark draft, String note, List<String> tags) {
        Objects.requireNonNull(draft, "draft");
        OffsetDateTime now = OffsetDateTime.now(clock);
        OffsetDateTime editedAt = now.isBefore(draft.createdAt()) ? draft.createdAt() : now;
        return save(draft.edited(note, tags, editedAt));
    }

    /** 删除书签并立即排队写盘。 */
    public DeleteResult delete(String repoId, String bookmarkId) {
        Objects.requireNonNull(repoId, "repoId");
        Objects.requireNonNull(bookmarkId, "bookmarkId");
        if (registry.findById(repoId).isEmpty()) {
            return new DeleteResult(false, store.canPersist());
        }
        Optional<CommitBookmark> target = store.findByBookmarkId(bookmarkId)
                .filter(bookmark -> bookmark.repoId().equals(repoId));
        if (target.isEmpty()) {
            return new DeleteResult(false, store.canPersist());
        }
        boolean persisted = store.delete(bookmarkId);
        refreshGroup(repoId);
        return new DeleteResult(true, persisted);
    }

    /**
     * 删除某仓库的全部书签并只写一次盘（§3.7"一并删除仓库"的第一步：引用方先删）。
     *
     * <p>逐条 {@link #delete} 会重写 {@code bookmarks.json} N 次，且中途失败会留下删了一半的状态。
     *
     * @return 删除的条数；只读模式下内存同样清空，但磁盘不变
     */
    public int deleteAllFor(String repoId) {
        Objects.requireNonNull(repoId, "repoId");
        int removed = store.deleteForRepository(repoId);
        if (removed > 0) {
            refreshGroup(repoId);
        }
        return removed;
    }

    /** 当前运行是否允许写回 bookmarks.json。 */
    public boolean canPersist() {
        return store.canPersist();
    }

    private void refreshGroup(String repoId) {
        List<CommitBookmark> current = store.forRepository(repoId);
        Map<String, List<CommitBookmark>> updated = new HashMap<>(byRepoId);
        if (current.isEmpty()) {
            updated.remove(repoId);
        } else {
            updated.put(repoId, current);
        }
        byRepoId.clear();
        byRepoId.putAll(updated);
    }
}
