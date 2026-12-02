package edu.pbl.gitviz.service;

import edu.pbl.gitviz.persistence.AnalysisCache;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;

/**
 * 这次打开的数据是从哪来的（§2.2.2⑦ 状态栏、§2.2.6(a) P2 的"检查缓存"）。
 *
 * <p>界面只负责把它显示出来，判断都在服务层完成：状态栏不必知道"命中""增量""重建""写失败"分别怎么来的。
 *
 * @param kind             结论
 * @param builtAt          命中时缓存当初的构建时间，用于"已从本地缓存加载（构建于 …）"；其余情况为 null
 * @param incrementalCount 增量更新时新增读取并落盘的提交数（仅 {@link Kind#INCREMENTAL} 时 ≥ 1，其余为 0）
 */
public record CacheStatus(Kind kind, OffsetDateTime builtAt, int incrementalCount) {

    /** 状态栏的写法与含义。 */
    public enum Kind {
        /** 空仓库：不建缓存，状态栏不显示缓存信息。 */
        NONE,
        /** 缓存被关闭（开关由 #19 接入）。 */
        DISABLED,
        /** 命中：直接读了本地缓存，没有解析 git log。 */
        HIT,
        /** 增量更新：旧 head 是新 HEAD 的祖先，仅读取新增提交并追加到缓存（§2.3.2②、#14）。 */
        INCREMENTAL,
        /** 没有可用的缓存，或历史已改写，本次读取了全部提交并写入了缓存。 */
        FULL_BUILD,
        /** 缓存校验不通过（行数不符、孤儿行等），已丢弃并重新构建。 */
        REBUILT_CORRUPT,
        /** 读取正常，但缓存没写成功；数据已在内存中，本次打开不受影响（§3.7 表 18）。 */
        WRITE_FAILED,
        /** 没有写缓存：处于只读模式，或程序正在退出。数据已在内存中。 */
        SKIPPED
    }

    private static final DateTimeFormatter BUILT_AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);

    public CacheStatus {
        Objects.requireNonNull(kind, "kind");
        if (kind == Kind.HIT && builtAt == null) {
            throw new IllegalArgumentException("缓存命中时要带上构建时间");
        }
        if (kind == Kind.INCREMENTAL && incrementalCount < 1) {
            throw new IllegalArgumentException("增量更新的提交数必须 ≥ 1: " + incrementalCount);
        }
        if (kind != Kind.INCREMENTAL && incrementalCount != 0) {
            throw new IllegalArgumentException("非增量状态不应携带 incrementalCount: " + incrementalCount);
        }
    }

    /** 空仓库：没有缓存，状态栏不显示缓存信息。 */
    public static CacheStatus none() {
        return new CacheStatus(Kind.NONE, null, 0);
    }

    public static CacheStatus disabled() {
        return new CacheStatus(Kind.DISABLED, null, 0);
    }

    public static CacheStatus built() {
        return new CacheStatus(Kind.FULL_BUILD, null, 0);
    }

    public static CacheStatus incremental(int addedCommits) {
        return new CacheStatus(Kind.INCREMENTAL, null, addedCommits);
    }

    public static CacheStatus rebuilt() {
        return new CacheStatus(Kind.REBUILT_CORRUPT, null, 0);
    }

    public static CacheStatus writeFailed() {
        return new CacheStatus(Kind.WRITE_FAILED, null, 0);
    }

    public static CacheStatus skipped() {
        return new CacheStatus(Kind.SKIPPED, null, 0);
    }

    public static CacheStatus hit(OffsetDateTime builtAt) {
        return new CacheStatus(Kind.HIT, builtAt, 0);
    }

    /** 状态栏文字；{@link Kind#NONE} 时为空串，界面据此不显示这一段。 */
    public String describe() {
        return switch (kind) {
            case NONE -> "";
            case DISABLED -> "未启用缓存";
            case HIT -> "已从本地缓存加载（构建于 " + builtAt.format(BUILT_AT) + "）";
            case INCREMENTAL -> "已增量更新 " + incrementalCount + " 条";
            case FULL_BUILD -> "已读取全部提交并写入缓存";
            case REBUILT_CORRUPT -> "缓存损坏，已重新构建";
            case WRITE_FAILED -> "未能写入缓存";
            case SKIPPED -> "未写入缓存";
        };
    }

    /**
     * P2「检查缓存」一行括号里的结论（§2.2.6(a)）：用户要能看出这次为什么快或慢。
     *
     * <p>文案放在服务层而不是缓存里头：持久化层只回答"为什么不能用"，怎么对用户说属于这一层
     * （{@code AnalysisCache.Lookup} 只给原因）。
     */
    public static String conclusionOf(AnalysisCache.Lookup.Kind kind) {
        return switch (kind) {
            case DISABLED -> "未启用缓存";
            case MISSING -> "需全量构建（还没有缓存）";
            case UNREADABLE -> "需全量构建（元信息无法读取）";
            case VERSION_MISMATCH -> "需全量构建（缓存格式版本不同）";
            case REPO_ID_MISMATCH -> "需全量构建（缓存不属于该仓库）";
            case HEAD_CHANGED -> throw new IllegalArgumentException(
                    "HEAD_CHANGED 需通过 conclusionForHeadChanged(isAncestor) 给出结论");
            case HIT -> "缓存命中";
        };
    }

    /**
     * HEAD 与 meta.headHash 不同时，经 {@code git merge-base --is-ancestor} 判定后的结论（§2.2.6(a)、#14）。
     */
    public static String conclusionForHeadChanged(boolean isAncestor) {
        return isAncestor ? "HEAD 已前进，增量更新" : "历史已改写，需全量构建";
    }
}
