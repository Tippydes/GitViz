package edu.pbl.gitviz.persistence;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 缓存元信息 {@code cache/{repoId}/meta.json}（§3.4.6 表 14）。
 *
 * <p>它回答两个问题：这份缓存还能不能用（{@code schemaVersion}、{@code repoId}、{@code headHash}），
 * 以及读取时用来核对两个 CSV 的完整性（{@code commitCount}、{@code fileChangeCount}）。
 * 因为它总是最后写入，所以它同时也是"缓存完整"的标记。
 *
 * @param schemaVersion   缓存格式版本；与程序不一致时直接全量重建
 * @param repoId          所属仓库，必须与所在目录名相同，防止目录被手工复制后张冠李戴
 * @param headRef         构建时的分支引用，如 {@code refs/heads/main}；分离头指针时为 null
 * @param headHash        构建时的 HEAD，与当前 HEAD 比较决定是否命中
 * @param commitCount     {@code commits.csv} 的数据行数，≥ 1（空仓库不建缓存）
 * @param fileChangeCount {@code file_changes.csv} 的数据行数，≥ 0
 * @param gitVersion      构建时的 Git 版本，仅用于排查问题，不参与判定
 * @param builtAt         构建时间，显示在 P3 状态栏中
 * @param buildMode       构建方式；本 ticket 只会写出 FULL，INCREMENTAL 由 #14 加入
 */
public record CacheMeta(int schemaVersion, String repoId, String headRef, String headHash,
                        int commitCount, int fileChangeCount, String gitVersion,
                        OffsetDateTime builtAt, BuildMode buildMode) {

    /** 构建方式（§3.4.6 的 buildMode）。 */
    public enum BuildMode {
        /** 从头读取全部历史。 */
        FULL,
        /** 只读取新增的提交，并把旧缓存的数据行接在后面。 */
        INCREMENTAL
    }

    /** 提交哈希：40 位（SHA-1 仓库）或 64 位（SHA-256 仓库）小写十六进制。 */
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    /** gitVersion 的长度上限（§3.4.6）。 */
    private static final int MAX_GIT_VERSION_LENGTH = 64;
    /** headRef 的长度上限（§3.4.6）。 */
    private static final int MAX_HEAD_REF_LENGTH = 255;

    public CacheMeta {
        if (schemaVersion <= 0) {
            throw new IllegalArgumentException("schemaVersion 必须为正: " + schemaVersion);
        }
        requireUuid(repoId, "repoId");
        if (headRef != null && (headRef.isEmpty() || headRef.length() > MAX_HEAD_REF_LENGTH)) {
            throw new IllegalArgumentException("headRef 长度不合法: " + headRef);
        }
        if (headHash == null || !HASH.matcher(headHash).matches()) {
            throw new IllegalArgumentException("headHash 不是有效的提交哈希: " + headHash);
        }
        if (commitCount < 1) {
            throw new IllegalArgumentException("空仓库不建缓存，commitCount 必须 ≥ 1: " + commitCount);
        }
        if (fileChangeCount < 0) {
            throw new IllegalArgumentException("fileChangeCount 不能为负: " + fileChangeCount);
        }
        Objects.requireNonNull(gitVersion, "gitVersion");
        if (gitVersion.isEmpty() || gitVersion.length() > MAX_GIT_VERSION_LENGTH) {
            throw new IllegalArgumentException("gitVersion 长度不合法: " + gitVersion);
        }
        Objects.requireNonNull(builtAt, "builtAt");
        Objects.requireNonNull(buildMode, "buildMode");
    }

    /** 序列化为 JSON 文本（字段与 §3.4.6 的示例文件一致）。 */
    String toJson() {
        return GitVizJson.toJson(this);
    }

    /**
     * 解析 meta.json。
     *
     * @throws CacheCorruptedException 内容不是合法 JSON、缺少必填字段或取值越界
     */
    static CacheMeta parse(String json) throws CacheCorruptedException {
        JsonObject root;
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                throw new CacheCorruptedException("meta.json 的顶层不是 JSON 对象");
            }
            root = parsed.getAsJsonObject();
        } catch (JsonSyntaxException e) {
            throw new CacheCorruptedException("meta.json 不是合法的 JSON", e);
        } catch (IllegalStateException e) {
            throw new CacheCorruptedException("meta.json 不是合法的 JSON", e);
        }
        try {
            return new CacheMeta(
                    requireInt(root, "schemaVersion"),
                    requireString(root, "repoId"),
                    optionalString(root, "headRef"),
                    requireString(root, "headHash"),
                    requireInt(root, "commitCount"),
                    requireInt(root, "fileChangeCount"),
                    requireString(root, "gitVersion"),
                    OffsetDateTime.parse(requireString(root, "builtAt")),
                    BuildMode.valueOf(requireString(root, "buildMode")));
        } catch (IllegalArgumentException | NullPointerException | DateTimeParseException e) {
            throw new CacheCorruptedException("meta.json 的字段不合法：" + e.getMessage(), e);
        }
    }

    private static String requireString(JsonObject root, String name) {
        JsonElement element = root.get(name);
        if (element == null || !element.isJsonPrimitive()) {
            throw new IllegalArgumentException(name + " 缺失或不是字符串");
        }
        return element.getAsString();
    }

    private static String optionalString(JsonObject root, String name) {
        JsonElement element = root.get(name);
        return element == null || !element.isJsonPrimitive() ? null : element.getAsString();
    }

    private static int requireInt(JsonObject root, String name) {
        JsonElement element = root.get(name);
        if (element == null || !element.isJsonPrimitive()) {
            throw new IllegalArgumentException(name + " 缺失或不是数字");
        }
        return element.getAsInt();
    }

    /** repoId 必须是 UUID：它同时是缓存目录名，随便一个字符串就能把读取引到数据目录之外。 */
    private static void requireUuid(String value, String name) {
        Objects.requireNonNull(value, name);
        try {
            UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(name + " 不是 UUID: " + value);
        }
    }
}
