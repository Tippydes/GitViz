package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.RepositoryRecord;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * 「从最近列表移除」的流程编排（§2.2.6(c)、§2.3.1 T24、§3.7）。
 *
 * <p>一次移除跨三个文件和一个目录：{@code bookmarks.json}、{@code filter_presets.json}、
 * {@code repositories.json} 与 {@code cache/{repoId}}。原子写入只能保证单个文件完整，
 * 多文件的正确性靠**顺序**：<b>引用方先删，被引用方后删</b>——
 * 书签 → 方案 → 仓库记录 → 缓存目录。这样无论在哪一步崩溃，最坏只是"记录还在、书签和方案没了"
 * 或"缓存目录残留"，都不会出现"书签还在、所属仓库却消失"的孤儿。
 *
 * <p>两种方式（{@link Mode}）的区别只在于是否删用户数据：
 * {@link Mode#KEEP_USER_DATA} 把记录标记为归档并删缓存，书签与方案原样保留；
 * {@link Mode#DELETE_USER_DATA} 把四样东西全部删掉。
 *
 * <p>线程：{@link #inspect} 与 {@link #remove} 都要遍历或删除目录，<b>只能在后台线程调用</b>；
 * 结果是不变的 record，交给界面线程显示。
 */
public final class RepositoryRemovalService {

    /** 移除方式（§2.2.6(c) 的两个选项）。 */
    public enum Mode {
        /** 保留书签与方案：记录标记为归档，删除缓存；再次打开同一路径时自动恢复。 */
        KEEP_USER_DATA,
        /** 一并删除书签与方案：按 §3.7 的顺序删干净。 */
        DELETE_USER_DATA
    }

    /** 移除的四个步骤，按 §3.7 的顺序执行；每个仓库只走其中一部分。 */
    public enum Step {
        BOOKMARKS,
        PRESETS,
        RECORD,
        CACHE
    }

    /**
     * P9 确认框里要写明的数字（§2.2.6(c)）：将删除的缓存大小、关联的书签数与方案数。
     *
     * @param cacheBytes 该仓库缓存目录占用的字节数；没有缓存时为 0
     */
    public record InUse(int bookmarkCount, int presetCount, long cacheBytes) {

        public InUse {
            if (bookmarkCount < 0 || presetCount < 0 || cacheBytes < 0) {
                throw new IllegalArgumentException("关联数量不能为负数");
            }
        }
    }

    /**
     * 执行结果，供界面在状态栏或提示里说明"删了什么"。
     *
     * @param archived 是否按归档处理（{@link Mode#KEEP_USER_DATA} 为 true）
     */
    public record Result(Mode mode, int bookmarksRemoved, int presetsRemoved, boolean archived,
                         boolean recordRemoved, boolean cacheRemoved) {
    }

    private final RepositoryRegistry registry;
    private final BookmarkService bookmarks;
    private final FilterPresetService presets;

    public RepositoryRemovalService(RepositoryRegistry registry, BookmarkService bookmarks,
                                    FilterPresetService presets) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.bookmarks = Objects.requireNonNull(bookmarks, "bookmarks");
        this.presets = Objects.requireNonNull(presets, "presets");
    }

    /**
     * 统计这次移除会波及多少东西，供 P9 写进说明（§2.2.6(c)）。
     *
     * <p>缓存字节数要遍历 {@code cache/{repoId}}，所以只能在后台线程调用；书签与方案数来自内存。
     */
    public InUse inspect(RepositoryRecord record) {
        Objects.requireNonNull(record, "record");
        return new InUse(bookmarks.forRepository(record.repoId()).size(),
                presets.forRepository(record.repoId()).size(),
                registry.cacheSize(record.repoId()));
    }

    /**
     * 按所选的移除方式执行（后台线程）。
     *
     * @return 实际删掉的条数与目录；记录在执行前已被移除时，各字段都是 0 / false
     */
    public Result remove(RepositoryRecord record, Mode mode) {
        return remove(record, mode, step -> { });
    }

    /**
     * 带断点的版本：每完成一步就回调一次。生产代码用上面那个入口（空回调），
     * 测试用它在任意两步之间抛出异常，模拟"到这里崩溃了"，再检查有没有孤儿数据。
     */
    Result remove(RepositoryRecord record, Mode mode, Consumer<Step> afterStep) {
        Objects.requireNonNull(record, "record");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(afterStep, "afterStep");
        // 菜单里的 record 可能是一次耗时读取之前的快照：以存储中的最新状态为准；
        // 期间已经在别处删掉时什么都不做，避免把刚重建的记录又删一遍
        RepositoryRecord current = registry.findById(record.repoId()).orElse(null);
        if (current == null) {
            return new Result(mode, 0, 0, false, false, false);
        }
        if (mode == Mode.KEEP_USER_DATA) {
            return archive(current, afterStep);
        }
        return deleteAll(current, afterStep);
    }

    /** 保留式归档：记录置 archived（不删用户数据）→ 删缓存。 */
    private Result archive(RepositoryRecord record, Consumer<Step> afterStep) {
        registry.archive(record);
        afterStep.accept(Step.RECORD);
        boolean cacheRemoved = registry.deleteCache(record.repoId());
        afterStep.accept(Step.CACHE);
        return new Result(Mode.KEEP_USER_DATA, 0, 0, true, false, cacheRemoved);
    }

    /** 一并删除：书签 → 方案 → 记录 → 缓存（§3.7 跨文件一致性的顺序）。 */
    private Result deleteAll(RepositoryRecord record, Consumer<Step> afterStep) {
        int bookmarksRemoved = bookmarks.deleteAllFor(record.repoId());
        afterStep.accept(Step.BOOKMARKS);
        int presetsRemoved = presets.deleteAllFor(record.repoId());
        afterStep.accept(Step.PRESETS);
        boolean recordRemoved = registry.deleteRecord(record);
        afterStep.accept(Step.RECORD);
        boolean cacheRemoved = registry.deleteCache(record.repoId());
        afterStep.accept(Step.CACHE);
        return new Result(Mode.DELETE_USER_DATA, bookmarksRemoved, presetsRemoved, false, recordRemoved,
                cacheRemoved);
    }
}
