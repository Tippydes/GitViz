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

    /** 清理残留 .tmp 时向下查找的层数：数据目录本身，加上 cache/{repoId}/。 */
    private static final int TEMP_CLEANUP_DEPTH = 2;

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

    public Path cacheDirectory() {
        return root.resolve("cache");
    }

    /** 首次启动时创建目录。 */
    public void createIfMissing() throws IOException {
        Files.createDirectories(root);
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
