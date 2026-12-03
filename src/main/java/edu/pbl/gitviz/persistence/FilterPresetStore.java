package edu.pbl.gitviz.persistence;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import edu.pbl.gitviz.model.FilterPreset;
import edu.pbl.gitviz.model.FilterPresetRules;
import edu.pbl.gitviz.model.RangeType;

import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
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
 * filter_presets.json 的内存副本与写入（§3.4.4）。
 *
 * <p>启动时经 {@link JsonDocumentLoader} 完成版本检查、损坏隔离、备份恢复与逐条字段校验。
 * 同一仓库内方案名称（去掉首尾空白）唯一，且每个仓库最多 20 个方案。
 */
public final class FilterPresetStore {

    /** filter_presets.json 的顶层结构。 */
    static final class FileFormat {

        int schemaVersion;
        List<FilterPreset> presets;

        FileFormat(int schemaVersion, List<FilterPreset> presets) {
            this.schemaVersion = schemaVersion;
            this.presets = presets;
        }
    }

    private record RepoNameKey(String repoId, String name) {
    }

    private final Consumer<String> writeSink;
    private final int schemaVersion;
    private final boolean persistent;

    private final List<FilterPreset> presets = new ArrayList<>();
    private final Map<String, FilterPreset> byPresetId = new HashMap<>();
    private final Map<RepoNameKey, FilterPreset> byRepoAndName = new HashMap<>();

    private FilterPresetStore(Consumer<String> writeSink, int schemaVersion, boolean persistent) {
        this.writeSink = Objects.requireNonNull(writeSink, "writeSink");
        this.schemaVersion = schemaVersion;
        this.persistent = persistent;
    }

    /** 读取共享运行时中的 filter_presets.json。 */
    public static FilterPresetStore load(PersistenceRuntime runtime) {
        Objects.requireNonNull(runtime, "runtime");
        Path file = runtime.dataDirectory().filterPresetsFile();
        JsonDocumentLoader.LoadOutcome<List<FilterPreset>> outcome =
                JsonDocumentLoader.load(runtime, documentSpec(file, GitVizJson.SCHEMA_VERSION, Map.of()));
        return buildStore(outcome, content -> runtime.submitWrite(file, content));
    }

    /** 直接指定目录与写线程的便捷入口（供持久化层单测使用）。 */
    public static FilterPresetStore load(DataDirectory data, PersistenceExecutor executor, Clock clock) {
        Objects.requireNonNull(data, "data");
        Objects.requireNonNull(executor, "executor");
        Objects.requireNonNull(clock, "clock");
        Path file = data.filterPresetsFile();
        JsonDocumentLoader.LoadOutcome<List<FilterPreset>> outcome = JsonDocumentLoader.load(
                clock, AppLog.disabled(), false, executor::submit, notice -> { },
                documentSpec(file, GitVizJson.SCHEMA_VERSION, Map.of()));
        return buildStore(outcome, content -> executor.submit(file, content));
    }

    private static FilterPresetStore buildStore(
            JsonDocumentLoader.LoadOutcome<List<FilterPreset>> outcome, Consumer<String> writeSink) {
        FilterPresetStore store = new FilterPresetStore(
                writeSink, outcome.loadedSchemaVersion(), outcome.persistent());
        for (FilterPreset preset : outcome.value()) {
            store.add(preset);
        }
        return store;
    }

    private static JsonDocumentLoader.JsonDocumentSpec<List<FilterPreset>> documentSpec(
            Path file, int currentVersion, Map<Integer, SchemaMigration> migrations) {
        return new JsonDocumentLoader.JsonDocumentSpec<>(
                file,
                "筛选方案",
                "空列表",
                currentVersion,
                migrations,
                FilterPresetStore::decodePresets,
                List::of,
                presets -> serialize(currentVersion, presets),
                JsonDocumentLoader.ValidationMode.LIST
        );
    }

    private static String serialize(int schemaVersion, List<FilterPreset> presets) {
        return GitVizJson.toJson(new FileFormat(schemaVersion, new ArrayList<>(presets)));
    }

    private static List<FilterPreset> decodePresets(JsonObject root, JsonDocumentLoader.DecodeContext ctx) {
        JsonElement presetsEl = root.get("presets");
        if (presetsEl == null || !presetsEl.isJsonArray()) {
            throw new IllegalStateException("presets 必须是 JSON 数组");
        }
        JsonArray array = presetsEl.getAsJsonArray();
        List<FilterPreset> loaded = new ArrayList<>(array.size());
        Set<String> seenIds = new HashSet<>();
        Set<RepoNameKey> seenRepoNames = new HashSet<>();
        Map<String, Integer> countByRepo = new HashMap<>();

        for (int i = 0; i < array.size(); i++) {
            JsonElement item = array.get(i);
            if (!item.isJsonObject()) {
                ctx.markRecordSkipped("第 " + i + " 条不是 JSON 对象");
                continue;
            }
            try {
                FilterPreset preset = decodePreset(item.getAsJsonObject(), ctx);
                if (!seenIds.add(preset.presetId())) {
                    throw new IllegalArgumentException("重复 presetId：" + preset.presetId());
                }
                RepoNameKey nameKey = new RepoNameKey(preset.repoId(), preset.name());
                if (!seenRepoNames.add(nameKey)) {
                    seenIds.remove(preset.presetId());
                    throw new IllegalArgumentException("同一仓库内存在同名方案：" + preset.name());
                }
                int count = countByRepo.getOrDefault(preset.repoId(), 0);
                if (count >= FilterPresetRules.MAX_PRESETS_PER_REPO) {
                    seenIds.remove(preset.presetId());
                    seenRepoNames.remove(nameKey);
                    throw new IllegalArgumentException(
                            "仓库 " + preset.repoId() + " 的筛选方案超出上限 " + FilterPresetRules.MAX_PRESETS_PER_REPO);
                }
                countByRepo.put(preset.repoId(), count + 1);
                loaded.add(preset);
            } catch (IllegalArgumentException e) {
                ctx.markRecordSkipped("第 " + i + " 条无效（" + e.getMessage() + "）");
            }
        }
        return List.copyOf(loaded);
    }

    private static FilterPreset decodePreset(JsonObject obj, JsonDocumentLoader.DecodeContext ctx) {
        String presetId = JsonFieldReader.requireUuid(obj, "presetId");
        String repoId = JsonFieldReader.requireUuid(obj, "repoId");
        // 去首尾空白后的长度校验统一由 FilterPreset / FilterPresetRules 执行，避免带空白的 30 字名称被提前拒绝
        String name = JsonFieldReader.requireString(obj, "name", 1, Integer.MAX_VALUE);
        List<String> authorEmails = requireAuthorEmails(obj, "authorEmails");
        boolean[] enumFallback = {false};
        RangeType rangeType = JsonFieldReader.requireEnumWithFallback(
                obj, "rangeType", RangeType.class, RangeType.ALL,
                reason -> {
                    enumFallback[0] = true;
                    ctx.markFieldRepaired("rangeType " + reason);
                });
        LocalDate dateFrom = enumFallback[0] ? null : JsonFieldReader.optionalLocalDate(obj, "dateFrom");
        LocalDate dateTo = enumFallback[0] ? null : JsonFieldReader.optionalLocalDate(obj, "dateTo");
        String keyword = JsonFieldReader.optionalString(obj, "keyword", Integer.MAX_VALUE);
        boolean includeMerges = JsonFieldReader.requireBoolean(obj, "includeMerges");
        OffsetDateTime createdAt = JsonFieldReader.requireOffsetDateTime(obj, "createdAt");
        OffsetDateTime updatedAt = JsonFieldReader.requireOffsetDateTime(obj, "updatedAt");

        return new FilterPreset(presetId, repoId, name, authorEmails, rangeType,
                dateFrom, dateTo, keyword, includeMerges, createdAt, updatedAt);
    }

    private static List<String> requireAuthorEmails(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonArray()) {
            throw new IllegalArgumentException(key + " 必须是字符串数组");
        }
        JsonArray array = el.getAsJsonArray();
        List<String> emails = new ArrayList<>(array.size());
        for (JsonElement item : array) {
            if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException(key + " 中的每一项都必须是字符串");
            }
            emails.add(item.getAsString());
        }
        return emails;
    }

    /** 全部方案，顺序与文件中的一致。 */
    public synchronized List<FilterPreset> presets() {
        return List.copyOf(presets);
    }

    /** 按主键查找。 */
    public synchronized Optional<FilterPreset> findById(String presetId) {
        return Optional.ofNullable(byPresetId.get(presetId));
    }

    /** 按仓库与去空白后的名称查找。 */
    public synchronized Optional<FilterPreset> findByName(String repoId, String name) {
        if (repoId == null || name == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(byRepoAndName.get(new RepoNameKey(repoId, name.strip())));
    }

    /** 某仓库的全部方案；孤儿 repoId 的过滤在服务层结合仓库索引完成。 */
    public synchronized List<FilterPreset> forRepository(String repoId) {
        return presets.stream().filter(preset -> preset.repoId().equals(repoId)).toList();
    }

    /**
     * 写入内存并立即排队整文件重写。
     *
     * @return 是否允许写回磁盘；只读或高版本文件为 false，内存修改仍保留
     * @throws IllegalArgumentException 违反唯一性或每仓库 20 个上限
     */
    public synchronized boolean put(FilterPreset preset) {
        Objects.requireNonNull(preset, "preset");
        FilterPreset sameId = byPresetId.get(preset.presetId());
        RepoNameKey nameKey = new RepoNameKey(preset.repoId(), preset.name());
        FilterPreset sameName = byRepoAndName.get(nameKey);

        if (sameId != null && !sameId.repoId().equals(preset.repoId())) {
            throw new IllegalArgumentException("已有筛选方案不能改挂到另一仓库");
        }
        if (sameName != null && !sameName.presetId().equals(preset.presetId())) {
            throw new IllegalArgumentException("该仓库已存在同名方案：" + preset.name());
        }
        if (sameId == null) {
            long count = presets.stream().filter(p -> p.repoId().equals(preset.repoId())).count();
            if (count >= FilterPresetRules.MAX_PRESETS_PER_REPO) {
                throw new IllegalArgumentException(
                        "每个仓库最多保存 " + FilterPresetRules.MAX_PRESETS_PER_REPO + " 个筛选方案，请先删除旧方案");
            }
            presets.add(preset);
        } else {
            int index = presets.indexOf(sameId);
            if (index >= 0) {
                presets.set(index, preset);
            } else {
                presets.add(preset);
            }
            byRepoAndName.remove(new RepoNameKey(sameId.repoId(), sameId.name()));
        }
        byPresetId.put(preset.presetId(), preset);
        byRepoAndName.put(nameKey, preset);
        save();
        return persistent;
    }

    /**
     * 按主键删除并立即写盘。
     *
     * @return 是否允许写回磁盘；记录不存在时仍返回当前可写状态
     */
    public synchronized boolean delete(String presetId) {
        FilterPreset removed = byPresetId.remove(presetId);
        if (removed != null) {
            presets.remove(removed);
            byRepoAndName.remove(new RepoNameKey(removed.repoId(), removed.name()));
            save();
        }
        return persistent;
    }

    /**
     * 删除某仓库的全部方案，只写一次盘（§3.7"一并删除仓库"的第二步）。
     *
     * @return 删除的条数
     */
    public synchronized int deleteForRepository(String repoId) {
        Objects.requireNonNull(repoId, "repoId");
        List<FilterPreset> removed = presets.stream()
                .filter(preset -> preset.repoId().equals(repoId))
                .toList();
        if (removed.isEmpty()) {
            return 0;
        }
        presets.removeAll(removed);
        for (FilterPreset preset : removed) {
            byPresetId.remove(preset.presetId());
            byRepoAndName.remove(new RepoNameKey(preset.repoId(), preset.name()));
        }
        save();
        return removed.size();
    }

    /** 当前运行是否允许把 filter_presets.json 写回磁盘。 */
    public boolean canPersist() {
        return persistent;
    }

    private void add(FilterPreset preset) {
        presets.add(preset);
        byPresetId.put(preset.presetId(), preset);
        byRepoAndName.put(new RepoNameKey(preset.repoId(), preset.name()), preset);
    }

    private void save() {
        if (persistent) {
            writeSink.accept(serialize(schemaVersion, presets));
        }
    }
}
