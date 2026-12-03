package edu.pbl.gitviz.persistence;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 程序的数据目录 {@code ~/.gitviz}（§3.2）。
 *
 * <p>所有需要长期保存的内容都写在这里：不写被分析的仓库（否则 {@code git status} 会多出未跟踪文件），
 * 也不写程序安装目录（可能没有写权限，升级时还会丢数据）。
 */
public final class DataDirectory {

    /** 目录名，位于用户主目录下。 */
    public static final String DIRECTORY_NAME = ".gitviz";

    /** 原子写入过程中的临时文件后缀（§3.6）。 */
    public static final String TEMP_SUFFIX = ".tmp";
    /** 上一个版本的备份后缀（§3.6）。 */
    public static final String BACKUP_SUFFIX = ".bak";

    /**
     * 清理残留 .tmp 时向下查找的层数。深度从数据目录本身（0）算起：
     * {@code cache} 为 1，{@code cache/{repoId}} 为 2，缓存文件在 3，因此要走到 3。
     */
    private static final int TEMP_CLEANUP_DEPTH = 3;

    private final Path root;

    public DataDirectory(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    /** {@code System.getProperty("user.home")/.gitviz}。 */
    public static DataDirectory defaultLocation() {
        String home = System.getProperty("user.home");
        if (home == null || home.isBlank()) {
            throw new IllegalStateException("无法确定用户主目录（user.home 为空）");
        }
        return new DataDirectory(Path.of(home, DIRECTORY_NAME));
    }

    public Path path() {
        return root;
    }

    public Path repositoriesFile() {
        return root.resolve("repositories.json");
    }

    /** 应用设置 {@code settings.json}（§3.4.2）。 */
    public Path settingsFile() {
        return root.resolve("settings.json");
    }

    /** 书签与笔记文件 {@code bookmarks.json}（§3.4.5）。 */
    public Path bookmarksFile() {
        return root.resolve("bookmarks.json");
    }

    /** 筛选方案文件 {@code filter_presets.json}（§3.4.4）。 */
    public Path filterPresetsFile() {
        return root.resolve("filter_presets.json");
    }

    /** 单实例锁文件 {@code app.lock}（§3.2 表 7）。 */
    public Path lockFile() {
        return root.resolve("app.lock");
    }

    /** 运行日志目录 {@code logs/}（§3.2 表 7）。 */
    public Path logsDirectory() {
        return root.resolve("logs");
    }

    /** 分析缓存的根目录 {@code cache/}，每个仓库一个以 repoId 命名的子目录（§3.2 表 7）。 */
    public Path cacheDirectory() {
        return root.resolve("cache");
    }

    /**
     * 某个仓库的缓存目录 {@code cache/{repoId}/}。
     *
     * <p>用 repoId 而不是路径命名：仓库文件夹可以移动，UUID 不变，缓存能继续使用；
     * 路径里的冒号、反斜杠不能出现在文件夹名中，长路径还会撞上 Windows 的 260 字符限制（§3.2）。
     */
    public Path cacheDirectory(String repoId) {
        return cacheDirectory().resolve(repoId);
    }

    /** 首次启动时创建目录。 */
    public void createIfMissing() throws IOException {
        Files.createDirectories(root);
    }

    /**
     * 写入探测（§3.7 表 18）：确认当前进程可以在数据目录内创建并写入文件。
     * 探测结束后立即删除临时文件；如果删除意外失败，因后缀为 {@code .tmp} 下次启动仍会清理。
     */
    public void probeWritable() throws IOException {
        if (!Files.isDirectory(root)) {
            throw new IOException("数据目录不存在或不是文件夹：" + root);
        }
        Path probe = Files.createTempFile(root, ".write-probe-", TEMP_SUFFIX);
        try {
            Files.write(probe, new byte[] { 0 });
        } finally {
            try {
                Files.deleteIfExists(probe);
            } catch (IOException ignored) {
                // 后缀为 .tmp，下次可写启动会清理
            }
        }
    }

    /**
     * 删除上次运行留下的临时文件（§3.6 ①：启动时清理）。正常退出时不会有残留；
     * 只有写到一半崩溃才会留下，删掉即可，目标文件本身仍是完整的旧版本。
     *
     * @return 删除的文件数
     */
    public int deleteStaleTempFiles() throws IOException {
        if (!Files.isDirectory(root)) {
            return 0;
        }
        AtomicInteger deleted = new AtomicInteger();
        Files.walkFileTree(root, java.util.Set.of(), TEMP_CLEANUP_DEPTH, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile() && file.getFileName().toString().endsWith(TEMP_SUFFIX)) {
                    try {
                        Files.deleteIfExists(file);
                        deleted.incrementAndGet();
                    } catch (IOException e) {
                        // 删不掉就留着：它不影响正确性，下次启动会再试一次
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                // 某个子目录没有权限时跳过它即可，清理不是关键路径
                return FileVisitResult.CONTINUE;
            }
        });
        return deleted.get();
    }
}
