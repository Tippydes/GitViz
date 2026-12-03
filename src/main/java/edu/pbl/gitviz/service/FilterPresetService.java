package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.FilterPreset;
import edu.pbl.gitviz.model.FilterPresetRules;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.persistence.FilterPresetStore;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 筛选方案服务门面（§2.2.7(b)、§3.3.3 第 2/3 步、§3.4.4、§3.6 ④、§3.7）：
 *
 * <ul>
 *   <li>启动时加载 {@code filter_presets.json} 并按 {@code repoId} 分组；孤儿方案只写日志，不显示也不删除；</li>
 *   <li>校验每条仓库记录的 {@code defaultPresetId}：找不到或属于其他仓库时先在内存中修复为 {@code null}；</li>
 *   <li>提供保存（含同名覆盖与设为默认）、按顺序删除（先解除默认引用再删方案）与在仓库会话上应用方案。</li>
 * </ul>
 */
public final class FilterPresetService {

    /** 保存请求。 */
    public record SaveRequest(
            String repoId,
            String name,
            FilterSnapshot snapshot,
            boolean overwriteExisting,
            boolean setAsDefault) {

        public SaveRequest {
            Objects.requireNonNull(repoId, "repoId");
            Objects.requireNonNull(snapshot, "snapshot");
        }
    }

    /** 保存结果：新/更新后的方案、是否覆盖了同名方案、是否已成为当前默认方案，以及是否已写入磁盘。 */
    public record SaveResult(
            FilterPreset preset,
            boolean overwritten,
            boolean isDefault,
            boolean persisted) {

        public SaveResult {
            Objects.requireNonNull(preset, "preset");
        }
    }

    /** 删除结果：是否删掉了记录、删前是否为默认方案，以及是否允许写回磁盘。 */
    public record DeleteResult(boolean removed, boolean wasDefault, boolean persisted) {
    }

    /** 应用方案的结果：被忽略的不存在作者邮箱列表（按方案内顺序）。 */
    public record ApplyResult(FilterPreset preset, List<String> missingAuthorEmails) {
        public ApplyResult {
            Objects.requireNonNull(preset, "preset");
            missingAuthorEmails = List.copyOf(missingAuthorEmails);
        }
    }

    private final FilterPresetStore store;
    private final Clock clock;
    private final RepositoryRegistry registry;
    private final Map<String, List<FilterPreset>> byRepoId;

    private FilterPresetService(FilterPresetStore store, Clock clock, RepositoryRegistry registry,
                                Map<String, List<FilterPreset>> byRepoId) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.byRepoId = new HashMap<>(byRepoId);
    }

    /**
     * 在共享持久化生命周期上加载筛选方案：按 {@code repoId} 分组（孤儿只记日志不删除），
     * 并检查修复悬空或跨仓库的 {@code RepositoryRecord.defaultPresetId}（§3.3.3 第 2、3 步）。
     */
    public static FilterPresetService open(PersistenceService persistence, RepositoryRegistry registry) {
        Objects.requireNonNull(persistence, "persistence");
        Objects.requireNonNull(registry, "registry");
        FilterPresetStore store = FilterPresetStore.load(persistence.runtime());
        Map<String, List<FilterPreset>> grouped = new HashMap<>();

        for (FilterPreset preset : store.presets()) {
            if (registry.findById(preset.repoId()).isEmpty()) {
                persistence.runtime().log().warn(
                        "筛选方案 " + preset.presetId() + " 的 repoId 找不到所属仓库，已保留但不显示");
                continue;
            }
            grouped.computeIfAbsent(preset.repoId(), ignored -> new ArrayList<>()).add(preset);
        }

        // §3.3.3 第 3 步：defaultPresetId 找不到或属于其他仓库时在内存中修复为 null，下次写 repositories.json 时写回
        for (RepositoryRecord record : registry.records()) {
            String defaultId = record.defaultPresetId();
            if (defaultId == null) {
                continue;
            }
            List<FilterPreset> repoPresets = grouped.getOrDefault(record.repoId(), List.of());
            boolean validForRepo = repoPresets.stream().anyMatch(p -> p.presetId().equals(defaultId));
            if (!validForRepo) {
                persistence.runtime().log().warn(
                        "仓库 " + record.repoId() + " 的默认筛选方案 " + defaultId
                                + " 不存在或不属于该仓库，已修复为 null");
                registry.repairDefaultPresetInMemory(record.repoId());
            }
        }

        Map<String, List<FilterPreset>> immutable = new HashMap<>();
        for (Map.Entry<String, List<FilterPreset>> entry : grouped.entrySet()) {
            immutable.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return new FilterPresetService(store, persistence.runtime().clock(), registry, immutable);
    }

    /** 某仓库可显示的筛选方案；未知仓库（孤儿）返回空列表。 */
    public List<FilterPreset> forRepository(String repoId) {
        return byRepoId.getOrDefault(repoId, List.of());
    }

    public Optional<FilterPreset> findById(String repoId, String presetId) {
        if (repoId == null || presetId == null || registry.findById(repoId).isEmpty()) {
            return Optional.empty();
        }
        return store.findById(presetId).filter(preset -> preset.repoId().equals(repoId));
    }

    public Optional<FilterPreset> findByName(String repoId, String name) {
        if (repoId == null || name == null || registry.findById(repoId).isEmpty()) {
            return Optional.empty();
        }
        return store.findByName(repoId, name);
    }

    /** 该仓库当前设置的默认筛选方案；找不到或未设置时为空。 */
    public Optional<FilterPreset> defaultPresetFor(String repoId) {
        if (repoId == null) {
            return Optional.empty();
        }
        return registry.findById(repoId)
                .map(RepositoryRecord::defaultPresetId)
                .flatMap(presetId -> findById(repoId, presetId));
    }

    /** 是否已达到该仓库最多 20 个方案的上限。 */
    public boolean isAtLimit(String repoId) {
        return forRepository(repoId).size() >= FilterPresetRules.MAX_PRESETS_PER_REPO;
    }

    /** 当前运行是否允许写回 {@code filter_presets.json}。 */
    public boolean canPersist() {
        return store.canPersist();
    }

    /** 当前运行是否同时允许写回 {@code filter_presets.json} 与 {@code repositories.json}。 */
    public boolean canPersistDefault() {
        return store.canPersist() && registry.canPersist();
    }

    /**
     * 保存或同名覆盖筛选方案（§2.2.7(b)、§3.6 ④、T17）。
     *
     * <p>同名覆盖时保留原 {@code presetId} 与 {@code createdAt}；若原方案已是仓库默认且本次未勾选
     * “设为默认”，保持原默认状态不变。
     */
    public SaveResult save(SaveRequest request) {
        Objects.requireNonNull(request, "request");
        RepositoryRecord repository = registry.findById(request.repoId())
                .orElseThrow(() -> new IllegalArgumentException("找不到方案所属的仓库记录"));

        String normalizedName = FilterPresetRules.normalizeName(request.name());
        String snapshotProblem = request.snapshot().validationProblem();
        if (snapshotProblem != null) {
            throw new IllegalArgumentException(snapshotProblem);
        }

        Optional<FilterPreset> existing = findByName(request.repoId(), normalizedName);
        OffsetDateTime now = OffsetDateTime.now(clock);
        FilterPreset toSave;
        boolean overwritten;
        if (existing.isPresent()) {
            if (!request.overwriteExisting()) {
                throw new IllegalArgumentException("已存在同名方案：" + normalizedName);
            }
            FilterPreset previous = existing.get();
            OffsetDateTime editedAt = now.isBefore(previous.createdAt()) ? previous.createdAt() : now;
            toSave = previous.overwritten(
                    request.snapshot().authorEmails(),
                    request.snapshot().rangeType(),
                    request.snapshot().dateFrom(),
                    request.snapshot().dateTo(),
                    request.snapshot().keyword(),
                    request.snapshot().includeMerges(),
                    editedAt);
            overwritten = true;
        } else {
            if (isAtLimit(request.repoId())) {
                throw new IllegalArgumentException(
                        "每个仓库最多保存 " + FilterPresetRules.MAX_PRESETS_PER_REPO + " 个方案，请先删除旧方案");
            }
            toSave = new FilterPreset(
                    UUID.randomUUID().toString(),
                    request.repoId(),
                    normalizedName,
                    request.snapshot().authorEmails(),
                    request.snapshot().rangeType(),
                    request.snapshot().dateFrom(),
                    request.snapshot().dateTo(),
                    request.snapshot().keyword(),
                    request.snapshot().includeMerges(),
                    now,
                    now);
            overwritten = false;
        }

        boolean presetsPersisted = store.put(toSave);
        refreshGroup(request.repoId());

        boolean repoPersisted = true;
        boolean isDefaultNow = toSave.presetId().equals(repository.defaultPresetId());
        if (request.setAsDefault()) {
            if (presetsPersisted) {
                registry.setDefaultPreset(request.repoId(), toSave.presetId());
                repoPersisted = registry.canPersist();
                isDefaultNow = true;
            } else {
                // filter_presets.json 处于只读或高版本时，不向 repositories.json 写入未落盘方案的默认引用
                repoPersisted = false;
            }
        }
        return new SaveResult(toSave, overwritten, isDefaultNow, presetsPersisted && repoPersisted);
    }

    /**
     * 删除筛选方案（§3.7 跨文件一致性）：若该方案是仓库默认方案，先将 {@code defaultPresetId} 置为
     * {@code null} 并写盘，再从 {@code filter_presets.json} 删除方案。
     */
    public DeleteResult delete(String repoId, String presetId) {
        Objects.requireNonNull(repoId, "repoId");
        Objects.requireNonNull(presetId, "presetId");
        Optional<RepositoryRecord> repoOpt = registry.findById(repoId);
        if (repoOpt.isEmpty()) {
            return new DeleteResult(false, false, store.canPersist());
        }
        Optional<FilterPreset> target = findById(repoId, presetId);
        if (target.isEmpty()) {
            return new DeleteResult(false, false, store.canPersist());
        }

        boolean wasDefault = presetId.equals(repoOpt.get().defaultPresetId());
        boolean repoPersisted = true;
        if (wasDefault) {
            registry.setDefaultPreset(repoId, null);
            repoPersisted = registry.canPersist();
        }
        boolean presetPersisted = store.delete(presetId);
        refreshGroup(repoId);
        return new DeleteResult(true, wasDefault, presetPersisted && repoPersisted);
    }

    /**
     * 删除某仓库的全部方案并只写一次盘（§3.7"一并删除仓库"的第二步）。
     *
     * <p>{@code defaultPresetId} 不必在这里逐个清空：这个方法只用在"仓库记录马上也要删掉"的场景，
     * 记录消失后引用自然不存在；万一在这两步之间崩溃，§3.3.3 第 3 步的启动修复也会把悬空默认方案改回 null。
     *
     * @return 删除的条数
     */
    public int deleteAllFor(String repoId) {
        Objects.requireNonNull(repoId, "repoId");
        int removed = store.deleteForRepository(repoId);
        if (removed > 0) {
            refreshGroup(repoId);
        }
        return removed;
    }

    /**
     * 将方案写入 {@link FilterState}（§3.4.4、T03）：忽略当前仓库中已不存在的作者邮箱并返回提示列表。
     */
    public ApplyResult apply(FilterPreset preset, List<Authors.Summary> repoAuthors, FilterState state) {
        Objects.requireNonNull(preset, "preset");
        Objects.requireNonNull(repoAuthors, "repoAuthors");
        Objects.requireNonNull(state, "state");

        Set<String> availableEmails = new LinkedHashSet<>();
        for (Authors.Summary author : repoAuthors) {
            availableEmails.add(author.email().toLowerCase(Locale.ROOT));
        }
        List<String> missing = state.applyPreset(preset, availableEmails);
        return new ApplyResult(preset, missing);
    }

    private void refreshGroup(String repoId) {
        List<FilterPreset> current = store.forRepository(repoId);
        Map<String, List<FilterPreset>> updated = new HashMap<>(byRepoId);
        if (current.isEmpty()) {
            updated.remove(repoId);
        } else {
            updated.put(repoId, current);
        }
        byRepoId.clear();
        byRepoId.putAll(updated);
    }
}
