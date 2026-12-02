package edu.pbl.gitviz.persistence;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import edu.pbl.gitviz.model.CommitRecord;

import java.time.OffsetDateTime;
import java.util.Objects;

/**
 * 缓存元信息 {@code cache/{repoId}/meta.json}（§3.4.6 表 14）。
 *
 * <p>它回答两个问题：这份缓存还能不能用（{@code schemaVersion}、{@code repoId}、{@code headHash}），
 * 以及读取时用来核对两个 CSV 的完整性（{@code commitCount}、{@code fileChangeCount}）。
 * 因为它总是最后写入，所以它同时也是"缓存完整"的标记。
 *
 * <p>解析走 {@link JsonFieldReader} 的严格校验：{@code "1"} 不会被当成整数、数字不会被当成字符串、
 * 顶层多余的尾随文本会被拒绝——缓存坏了就该重建，不能靠宽松解析"猜"出字段（§3.7 表 18）。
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

    /** gitVersion 的长度上限（§3.4.6）。 */
    static final int MAX_GIT_VERSION_LENGTH = 64;
    /** headRef 的长度上限（§3.4.6）。 */
    static final int MAX_HEAD_REF_LENGTH = 255;

    public CacheMeta {
        if (schemaVersion <= 0) {
            throw new IllegalArgumentException("schemaVersion 必须为正: " + schemaVersion);
        }
        requireCanonicalUuid(repoId);
        if (headRef != null && (headRef.isEmpty() || headRef.length() > MAX_HEAD_REF_LENGTH)) {
            throw new IllegalArgumentException("headRef 长度不合法: " + headRef);
        }
        if (!CommitRecord.isValidHash(headHash)) {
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
        try {
            JsonObject root = JsonFieldReader.parseStrictObject(json);
            return new CacheMeta(
                    JsonFieldReader.requireInt(root, "schemaVersion", 1, Integer.MAX_VALUE),
                    JsonFieldReader.requireUuid(root, "repoId"),
                    JsonFieldReader.optionalString(root, "headRef", MAX_HEAD_REF_LENGTH),
                    JsonFieldReader.requireString(root, "headHash", 1, 64),
                    JsonFieldReader.requireInt(root, "commitCount", 1, Integer.MAX_VALUE),
                    JsonFieldReader.requireInt(root, "fileChangeCount", 0, Integer.MAX_VALUE),
                    JsonFieldReader.requireString(root, "gitVersion", 1, MAX_GIT_VERSION_LENGTH),
                    JsonFieldReader.requireOffsetDateTime(root, "builtAt"),
                    parseBuildMode(root));
        } catch (JsonParseException | IllegalStateException | IllegalArgumentException e) {
            // JsonParseException 是 JsonSyntaxException 的父类：坏 JSON 由 JsonParser 抛出，
            // 它不是 IllegalState/IllegalArgument 的子类，漏捕就会从 read() 里漏成未受检异常
            throw new CacheCorruptedException("meta.json 的字段不合法：" + e.getMessage(), e);
        }
    }

    /** buildMode 不做回退：读不出构建方式说明文件不是本程序写的，整份缓存都不该信。 */
    private static BuildMode parseBuildMode(JsonObject root) {
        String raw = JsonFieldReader.requireString(root, "buildMode", 1, 16);
        try {
            return BuildMode.valueOf(raw);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知的 buildMode: " + raw, e);
        }
    }

    /**
     * repoId 必须是规范的 36 位小写 UUID：它同时是缓存目录名，随便一个字符串就能把读写引到
     * 数据目录之外（{@code ".."}）。判断本身复用 {@link JsonFieldReader}，解析与构造共用一份实现。
     */
    static String requireCanonicalUuid(String value) {
        Objects.requireNonNull(value, "repoId");
        if (!JsonFieldReader.isCanonicalLowerUuid(value)) {
            throw new IllegalArgumentException("repoId 不是规范的 36 位小写 UUID: " + value);
        }
        return value;
    }
}
