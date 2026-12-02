package edu.pbl.gitviz.model;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;

/**
 * 用户打开过的一个本地仓库，对应 §3.4.3 表 11 与 repositories.json 中的一条记录。
 *
 * <p>这是用户数据的中心实体：筛选方案、书签和缓存目录都通过 {@code repoId} 挂靠在它之下。
 * 不可变；需要修改时用 {@code with…} / {@link #reopened} 生成新的一条。
 *
 * @param repoId          仓库标识（主键），36 位小写 UUID，创建后不变
 * @param path            仓库根目录，规范化后的绝对路径（打开时已按 §3.4.3 解析为真实路径）
 * @param displayName     显示名称，1～50 字，默认取文件夹名
 * @param rootCommitHash  根提交哈希；空仓库为 null。用于重新定位时判断是否为同一仓库
 * @param firstOpenedAt   首次打开成功的时间，以后不变
 * @param lastOpenedAt    最近一次打开成功的时间
 * @param openCount       打开次数，≥ 1
 * @param lastCommitCount 上次打开时的提交数，只用于 P1 显示
 * @param pinned          是否置顶
 * @param archived        是否归档；归档的记录不显示在最近列表中，但书签与方案保留
 * @param lastActiveTab   上次停留的子页
 * @param defaultPresetId 默认筛选方案；没有时为 null
 */
public record RepositoryRecord(String repoId, String path, String displayName, String rootCommitHash,
                               OffsetDateTime firstOpenedAt, OffsetDateTime lastOpenedAt, int openCount,
                               int lastCommitCount, boolean pinned, boolean archived, ActiveTab lastActiveTab,
                               String defaultPresetId) {

    /** §3.4.3 中 path 与 lastBrowseDir 的长度上限。 */
    public static final int MAX_PATH_LENGTH = 1024;
    /** §3.4.3 中 displayName 的长度上限。 */
    public static final int MAX_DISPLAY_NAME_LENGTH = 50;

    public RepositoryRecord {
        repoId = requireUuid(repoId);
        Objects.requireNonNull(path, "path");
        if (path.isEmpty() || path.length() > MAX_PATH_LENGTH) {
            throw new IllegalArgumentException("path 长度必须在 1～" + MAX_PATH_LENGTH + " 之间");
        }
        String pathProblem = pathProblem(path);
        if (pathProblem != null) {
            throw new IllegalArgumentException(pathProblem);
        }
        Objects.requireNonNull(displayName, "displayName");
        if (displayName.isEmpty() || displayName.length() > MAX_DISPLAY_NAME_LENGTH) {
            throw new IllegalArgumentException("displayName 长度必须在 1～" + MAX_DISPLAY_NAME_LENGTH + " 之间");
        }
        if (rootCommitHash != null && !rootCommitHash.matches("[0-9a-f]{40}|[0-9a-f]{64}")) {
            throw new IllegalArgumentException("rootCommitHash 不是有效的提交哈希: " + rootCommitHash);
        }
        Objects.requireNonNull(firstOpenedAt, "firstOpenedAt");
        Objects.requireNonNull(lastOpenedAt, "lastOpenedAt");
        if (lastOpenedAt.isBefore(firstOpenedAt)) {
            throw new IllegalArgumentException("lastOpenedAt 不能早于 firstOpenedAt");
        }
        if (openCount < 1) {
            throw new IllegalArgumentException("openCount 必须 ≥ 1: " + openCount);
        }
        if (lastCommitCount < 0) {
            throw new IllegalArgumentException("lastCommitCount 不能为负: " + lastCommitCount);
        }
        // 与加载端 RepositoryStore.decodeRecord 共用同一条规则（§3.4.1 双端一致）：少了它，
        // 界面写入的记录会被下次启动的加载校验整条跳过
        String rootProblem = rootCommitProblem(lastCommitCount, rootCommitHash);
        if (rootProblem != null) {
            throw new IllegalArgumentException(rootProblem);
        }
        // 文件可能被手工修改或来自旧版本：缺失时按默认值处理（§3.4.3、§3.5 的版本兼容规则）
        lastActiveTab = lastActiveTab == null ? ActiveTab.HISTORY : lastActiveTab;
    }

    /**
     * 第一次打开成功时创建的记录。
     *
     * @param rootCommitHash 空仓库为 null
     */
    public static RepositoryRecord firstOpened(UUID repoId, Path repoRoot, String rootCommitHash,
                                               int commitCount, OffsetDateTime openedAt) {
        Objects.requireNonNull(repoId, "repoId");
        Path name = repoRoot.getFileName();
        String displayName = name == null ? repoRoot.toString() : name.toString();
        return new RepositoryRecord(repoId.toString(), repoRoot.toString(), truncate(displayName),
                rootCommitHash, openedAt, openedAt, 1, commitCount, false, false, ActiveTab.HISTORY, null);
    }

    /** 再次打开成功：更新路径、时间、次数与提交数，并取消归档（§3.4.3 的设计说明）。 */
    public RepositoryRecord reopened(Path repoRoot, String newRootCommitHash, int commitCount,
                                     OffsetDateTime openedAt) {
        return new RepositoryRecord(repoId, repoRoot.toString(), displayName, newRootCommitHash,
                firstOpenedAt, openedAt, openCount + 1, commitCount, pinned, false, lastActiveTab, defaultPresetId);
    }

    /**
     * 刷新（F5、T22）后更新提交数与根提交，但不改变打开次数和最近打开时间：
     * 刷新不是一次新的打开，不应该让记录在最近列表里往上跳。
     */
    public RepositoryRecord refreshed(Path repoRoot, String newRootCommitHash, int commitCount) {
        return new RepositoryRecord(repoId, repoRoot.toString(), displayName, newRootCommitHash,
                firstOpenedAt, lastOpenedAt, openCount, commitCount, pinned, archived, lastActiveTab,
                defaultPresetId);
    }

    public RepositoryRecord withArchived(boolean archived) {
        return new RepositoryRecord(repoId, path, displayName, rootCommitHash, firstOpenedAt, lastOpenedAt,
                openCount, lastCommitCount, pinned, archived, lastActiveTab, defaultPresetId);
    }

    /** 置顶 / 取消置顶（§2.2.1 ④）。置顶的记录排在列表最前，且不计入最近仓库数上限。 */
    public RepositoryRecord withPinned(boolean pinned) {
        return new RepositoryRecord(repoId, path, displayName, rootCommitHash, firstOpenedAt, lastOpenedAt,
                openCount, lastCommitCount, pinned, archived, lastActiveTab, defaultPresetId);
    }

    /** 记录上次停留的子页（§3.4.3、#12）。 */
    public RepositoryRecord withLastActiveTab(ActiveTab tab) {
        Objects.requireNonNull(tab, "tab");
        return new RepositoryRecord(repoId, path, displayName, rootCommitHash, firstOpenedAt, lastOpenedAt,
                openCount, lastCommitCount, pinned, archived, tab, defaultPresetId);
    }

    /**
     * 重命名：只改显示名称，磁盘上的文件夹不受影响（§2.2.1 ④）。
     *
     * @param newDisplayName 首尾空格会被去掉；去掉后必须是 1～50 字
     * @throws IllegalArgumentException 去掉首尾空格后为空或超过 50 字
     */
    public RepositoryRecord withDisplayName(String newDisplayName) {
        String problem = displayNameProblem(newDisplayName);
        if (problem != null) {
            throw new IllegalArgumentException(problem);
        }
        return new RepositoryRecord(repoId, path, newDisplayName.strip(), rootCommitHash, firstOpenedAt,
                lastOpenedAt, openCount, lastCommitCount, pinned, archived, lastActiveTab, defaultPresetId);
    }

    /**
     * 校验显示名称（§2.2.1 ④）：去掉首尾空格后必须是 1～50 字。
     *
     * <p>规则只在这里实现一份：{@link #withDisplayName} 用它兜底，重命名对话框用它做实时提示，
     * 两处不会因为改动阈值而漂移。
     *
     * @return 不合格时的中文说明；合格时返回 null
     */
    public static String displayNameProblem(String candidate) {
        String stripped = candidate == null ? "" : candidate.strip();
        if (stripped.isEmpty()) {
            return "显示名称不能为空";
        }
        if (stripped.length() > MAX_DISPLAY_NAME_LENGTH) {
            return "显示名称最多 " + MAX_DISPLAY_NAME_LENGTH + " 字，当前 " + stripped.length() + " 字";
        }
        return null;
    }

    /**
     * 重新定位：仓库文件夹被移动后把记录指到新位置（§2.2.1 ④）。
     *
     * <p>repoId 不变，所以挂在它下面的书签、筛选方案和缓存目录全部保留；打开次数与时间也不变，
     * 重新定位不是一次新的打开。
     *
     * <p>提交数要一起换：记录里 {@code lastCommitCount == 0} 与 {@code rootCommitHash != null}
     * 互相矛盾（#5 的启动校验会因此跳过这条记录）。把空仓库记录指到有提交的仓库（或反过来）时，
     * 只换根提交不换提交数就会留下这种矛盾。
     *
     * @param newRoot           新的仓库根目录（已规范化）
     * @param newRootCommitHash 新位置的根提交哈希；空仓库为 null
     * @param commitCount       新位置的提交数；空仓库为 0
     */
    public RepositoryRecord relocatedTo(Path newRoot, String newRootCommitHash, int commitCount) {
        Objects.requireNonNull(newRoot, "newRoot");
        if (commitCount < 0) {
            throw new IllegalArgumentException("commitCount 不能为负: " + commitCount);
        }
        return new RepositoryRecord(repoId, newRoot.toString(), displayName, newRootCommitHash, firstOpenedAt,
                lastOpenedAt, openCount, commitCount, pinned, archived, lastActiveTab, defaultPresetId);
    }

    /**
     * 记录中的路径。
     *
     * <p>构造器已经保证它可以被 {@link Path#of} 解析（{@link #pathProblem(String)} 是界面与加载端
     * 共用的同一条规则，§3.4.1），因此这里不会再抛 {@link InvalidPathException}，
     * 调用方不必为了坏数据包一层 try。
     */
    public Path repoPath() {
        return Path.of(path);
    }

    /**
     * 校验 {@code path}：必须是能解析的、绝对且已规范化的路径。
     *
     * <p>规则只在这里实现一份，加载端 {@code RepositoryStore.decodeRecord} 直接调用它（§3.4.1 双端一致）：
     * 两边各写一套，曾出现“界面放行、下次启动整条跳过”的口径打架（#31 复审）。
     *
     * <p>“规范化”指不含 {@code .}、{@code ..} 与末尾分隔符（文件系统根除外）；重复的分隔符
     * （{@code a\\b}）在 {@link Path#of} 构造时已经折叠，末尾分隔符却会被悄悄吃掉，所以这里
     * 直接看原始字符串。规则只实现一份，两侧口径不会漂移。
     *
     * @return 不合格时的中文说明；合格时返回 null
     */
    public static String pathProblem(String path) {
        // null / 空白在这里是纯防御：加载端已由 JsonFieldReader.requireString 拦过，
        // 构造器也不会拿 null 进来。留着是因为这是公开的共用规则，调用方不保证先做这一步。
        if (path == null || path.isBlank()) {
            return "path 不能为空白";
        }
        Path parsed;
        try {
            parsed = Path.of(path);
        } catch (InvalidPathException e) {
            return "path 含无法解析的字符：" + e.getReason();
        }
        if (!parsed.isAbsolute()) {
            return "path 必须是绝对路径：" + path;
        }
        // Path.of("C:\\a\\") 会折叠成 "C:\a"，equals(normalize()) 看不出末尾分隔符；
        // 根路径（C:\、/、\\server\share）本身就以分隔符结尾，必须放行
        String separator = parsed.getFileSystem().getSeparator();
        boolean endsWithSeparator = path.endsWith(separator)
                || ("\\".equals(separator) && path.endsWith("/"));
        if (parsed.getParent() != null && endsWithSeparator) {
            return "path 不能以分隔符结尾：" + path;
        }
        if (!parsed.equals(parsed.normalize())) {
            return "path 必须是规范化的路径（不含 . 或 ..）：" + path;
        }
        return null;
    }

    /**
     * 校验提交数与根提交的搭配：空仓库没有根提交，有提交就必须有根提交。
     *
     * <p>加载端与写入端共用（§3.4.1 双端一致）。
     *
     * @return 不合格时的中文说明；合格时返回 null
     */
    public static String rootCommitProblem(int lastCommitCount, String rootCommitHash) {
        if (lastCommitCount > 0 && rootCommitHash == null) {
            return "仓库有提交时 rootCommitHash 不能为空";
        }
        if (lastCommitCount == 0 && rootCommitHash != null) {
            return "空仓库的 rootCommitHash 必须为 null";
        }
        return null;
    }

    private static String truncate(String text) {
        return text.length() <= MAX_DISPLAY_NAME_LENGTH ? text : text.substring(0, MAX_DISPLAY_NAME_LENGTH);
    }

    private static String requireUuid(String value) {
        Objects.requireNonNull(value, "repoId");
        UUID parsed;
        try {
            parsed = UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("repoId 不是有效的 UUID: " + value, e);
        }
        if (!parsed.toString().equals(value)) {
            throw new IllegalArgumentException("repoId 必须是小写、带连字符的 36 位形式: " + value);
        }
        return value;
    }
}
