package edu.pbl.gitviz.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;

/**
 * 测试用的数据目录：指向 {@code @TempDir} 下的子目录，从不触碰真实的 {@code ~/.gitviz}。
 *
 * <p>放在 service 测试包内，才能调用门面的包级方法（等待写盘、读取全部记录），
 * 不必为了测试把这些方法暴露成公开 API。
 *
 * <p>用完调用 {@link #awaitWrites()} 等待写盘完成再读文件断言，或 {@link #close()} 结束写线程。
 */
final class TestDataDirectory implements AutoCloseable {

    private static final Duration WRITE_TIMEOUT = Duration.ofSeconds(10);

    private final Path dataRoot;
    private final RepositoryRegistry registry;

    private TestDataDirectory(Path dataRoot, RepositoryRegistry registry) {
        this.dataRoot = dataRoot;
        this.registry = registry;
    }

    /** 数据目录位于 {@code tempDir/data}，使用系统时钟。 */
    static TestDataDirectory create(Path tempDir) {
        return create(tempDir, Clock.systemDefaultZone());
    }

    static TestDataDirectory create(Path tempDir, Clock clock) {
        Path dataRoot = tempDir.resolve("data");
        try {
            return new TestDataDirectory(dataRoot, RepositoryRegistry.open(dataRoot, clock));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 服务层门面：界面层看到的就是这个对象。 */
    RepositoryRegistry registry() {
        return registry;
    }

    Path dataRoot() {
        return dataRoot;
    }

    Path repositoriesFile() {
        return dataRoot.resolve("repositories.json");
    }

    /** 等待排队的写入全部完成，便于随后读取文件做断言。 */
    void awaitWrites() {
        if (!registry.awaitWrites(WRITE_TIMEOUT)) {
            throw new AssertionError("等待写盘超时");
        }
    }

    @Override
    public void close() {
        registry.close();
    }
}
