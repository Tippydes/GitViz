package edu.pbl.gitviz.testutil;

import edu.pbl.gitviz.service.RepositoryRegistry;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;

/**
 * 测试用的数据目录：指向 {@code @TempDir} 下的子目录，从不触碰真实的 {@code ~/.gitviz}。
 *
 * <p>用完调用 {@link #awaitWrites()} 等待写盘完成再读文件断言，或 {@link #close()} 结束写线程。
 */
public final class TestDataDirectory implements AutoCloseable {

    private static final Duration WRITE_TIMEOUT = Duration.ofSeconds(10);

    private final Path dataRoot;
    private final RepositoryRegistry registry;

    private TestDataDirectory(Path dataRoot, RepositoryRegistry registry) {
        this.dataRoot = dataRoot;
        this.registry = registry;
    }

    /** 数据目录位于 {@code tempDir/data}，使用系统时钟。 */
    public static TestDataDirectory create(Path tempDir) {
        return create(tempDir, Clock.systemDefaultZone());
    }

    public static TestDataDirectory create(Path tempDir, Clock clock) {
        Path dataRoot = tempDir.resolve("data");
        try {
            return new TestDataDirectory(dataRoot, RepositoryRegistry.open(dataRoot, clock));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 服务层门面：界面层看到的就是这个对象。 */
    public RepositoryRegistry registry() {
        return registry;
    }

    public Path dataRoot() {
        return dataRoot;
    }

    public Path repositoriesFile() {
        return dataRoot.resolve("repositories.json");
    }

    /** 等待排队的写入全部完成，便于随后读取文件做断言。 */
    public void awaitWrites() {
        if (!registry.awaitWrites(WRITE_TIMEOUT)) {
            throw new AssertionError("等待写盘超时");
        }
    }

    @Override
    public void close() {
        registry.close();
    }
}
