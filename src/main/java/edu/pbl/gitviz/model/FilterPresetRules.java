package edu.pbl.gitviz.model;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 筛选方案的纯校验与规范化规则（§2.2.7(b)、§3.4.4 表 12）。
 *
 * <p>集中在这里，供持久化加载、服务层保存与 P10 对话框实时校验共用同一份阈值与规则，避免漂移。
 */
public final class FilterPresetRules {

    /** 每个仓库最多保存的筛选方案数量（§2.2.7(b)、§3.3.2 表 8、§3.4.4 表 12）。 */
    public static final int MAX_PRESETS_PER_REPO = 20;
    /** 方案名称最大字符数（去掉首尾空白后）。 */
    public static final int MAX_NAME_LENGTH = 30;
    /** 单个方案最多保存的作者邮箱数量。 */
    public static final int MAX_AUTHOR_EMAILS = 50;
    /** 关键词最大字符数。 */
    public static final int MAX_KEYWORD_LENGTH = 100;

    private FilterPresetRules() {
    }

    /**
     * 校验方案名称（§3.4.4 表 12）：去掉首尾空格后必须是 1～30 字。
     *
     * @return 不合格时的中文说明；合格时返回 null
     */
    public static String nameProblem(String candidate) {
        String stripped = candidate == null ? "" : candidate.strip();
        if (stripped.isEmpty()) {
            return "方案名称不能为空";
        }
        if (stripped.length() > MAX_NAME_LENGTH) {
            return "方案名称最多 " + MAX_NAME_LENGTH + " 字，当前 " + stripped.length() + " 字";
        }
        return null;
    }

    /** 规范化并校验方案名称，返回去掉首尾空白后的名称。 */
    public static String normalizeName(String candidate) {
        String problem = nameProblem(candidate);
        if (problem != null) {
            throw new IllegalArgumentException(problem);
        }
        return candidate.strip();
    }

    /**
     * 校验作者邮箱列表数量与元素合法性。
     *
     * @return 不合格时的中文说明；合格时返回 null
     */
    public static String authorEmailsProblem(List<String> authorEmails) {
        if (authorEmails == null) {
            return "作者列表不能为空";
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String email : authorEmails) {
            if (email == null) {
                return "作者邮箱不能为 null";
            }
            normalized.add(email.toLowerCase(Locale.ROOT));
        }
        if (normalized.size() > MAX_AUTHOR_EMAILS) {
            return "最多保存 " + MAX_AUTHOR_EMAILS + " 位作者，当前已选 " + normalized.size() + " 位";
        }
        return null;
    }

    /**
     * 规范化作者邮箱列表：全部转为小写并去重，保持原有顺序；最多 50 项，空列表表示全部作者。
     */
    public static List<String> normalizeAuthorEmails(List<String> rawEmails) {
        Objects.requireNonNull(rawEmails, "authorEmails");
        Set<String> deduped = new LinkedHashSet<>();
        for (String email : rawEmails) {
            if (email == null) {
                throw new IllegalArgumentException("authorEmails 中的每一项都不能为 null");
            }
            deduped.add(email.toLowerCase(Locale.ROOT));
        }
        if (deduped.size() > MAX_AUTHOR_EMAILS) {
            throw new IllegalArgumentException(
                    "最多保存 " + MAX_AUTHOR_EMAILS + " 位作者，当前 " + deduped.size() + " 位");
        }
        return List.copyOf(new ArrayList<>(deduped));
    }

    /**
     * 校验日期范围与起止日期的条件必填约束（§3.4.4 表 12）。
     *
     * @return 不合格时的中文说明；合格时返回 null
     */
    public static String dateRangeProblem(RangeType rangeType, LocalDate dateFrom, LocalDate dateTo) {
        if (rangeType == null) {
            return "时间范围类型不能为空";
        }
        if (rangeType == RangeType.CUSTOM) {
            if (dateFrom == null || dateTo == null) {
                return "自定义时间范围需要同时填写起始和结束日期才能保存为方案";
            }
            if (dateTo.isBefore(dateFrom)) {
                return "结束日期不能早于起始日期";
            }
        } else {
            if (dateFrom != null || dateTo != null) {
                return "非自定义时间范围不应保存具体日期";
            }
        }
        return null;
    }

    /**
     * 校验关键词长度（§3.4.4 表 12）：可为 null 或空，非空时长度 ≤ 100。
     *
     * @return 不合格时的中文说明；合格时返回 null
     */
    public static String keywordProblem(String keyword) {
        if (keyword == null) {
            return null;
        }
        String stripped = keyword.strip();
        if (stripped.length() > MAX_KEYWORD_LENGTH) {
            return "关键词最多 " + MAX_KEYWORD_LENGTH + " 字，当前 " + stripped.length() + " 字";
        }
        return null;
    }

    /** 规范化关键词：空白视为不限（null），其余去掉首尾空白并校验 ≤ 100 字。 */
    public static String normalizeKeyword(String keyword) {
        if (keyword == null) {
            return null;
        }
        String stripped = keyword.strip();
        if (stripped.isEmpty()) {
            return null;
        }
        if (stripped.length() > MAX_KEYWORD_LENGTH) {
            throw new IllegalArgumentException(
                    "关键词最多 " + MAX_KEYWORD_LENGTH + " 字，当前 " + stripped.length() + " 字");
        }
        return stripped;
    }

    /** 校验 36 位小写带连字符 UUID。 */
    static String requireUuid(String value, String field) {
        Objects.requireNonNull(value, field);
        UUID parsed;
        try {
            parsed = UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(field + " 不是有效的 UUID：" + value, e);
        }
        if (!parsed.toString().equals(value)) {
            throw new IllegalArgumentException(field + " 必须是小写、带连字符的 36 位形式：" + value);
        }
        return value;
    }
}
