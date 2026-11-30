package edu.pbl.gitviz.testutil;

import edu.pbl.gitviz.persistence.AtomicFileWriter;
import edu.pbl.gitviz.persistence.DataDirectory;
import edu.pbl.gitviz.persistence.PersistenceExecutor;
import edu.pbl.gitviz.persistence.RepositoryStore;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;

/**
 * 测试用的数据目录：指向 {@code @TempDir} 下的子目录，从不触碰真实的 {@code ~/.gitviz}。
 *
 * <p>用完调用 {@link #awaitWrites()} 等待写盘完成，或 {@link #close()} 结束写线程。
 */
public final class TestDataDirectory implements AutoCloseable {

    private static final Duration WRITE_TIMEOUT = Duration.ofSeconds(10);

    private final DataDirectory directory;
    private final PersistenceExecutor executor;
    private final RepositoryStore store;

    private TestDataDirectory(DataDirectory directory, PersistenceExecutor executor, RepositoryStore store) {
        this.directory = directory;
        this.executor = executor;
        this.store = store;
    }

    /** 数据目录位于 {@code tempDir/data}，使用系统时钟。 */
    public static TestDataDirectory create(Path tempDir) {
        return create(tempDir, Clock.systemDefaultZone());
    }

    public static TestDataDirectory create(Path tempDir, Clock clock) {
        return open(tempDir, clock, true);
    }

    /** 模拟数据文件损坏时的只读运行：不读取已有文件，也不写盘。 */
    public static TestDataDirectory readOnly(Path tempDir, Clock clock) {
        return open(tempDir, clock, false);
    }

    private static TestDataDirectory open(Path tempDir, Clock clock, boolean writable) {
        DataDirectory directory = new DataDirectory(tempDir.resolve("data"));
        PersistenceExecutor executor = new PersistenceExecutor(new AtomicFileWriter(), failure -> { });
        try {
            directory.createIfMissing();
            RepositoryStore store = writable
                    ? RepositoryStore.load(directory, executor, clock)
                    : RepositoryStore.readOnly(directory, executor, clock);
            return new TestDataDirectory(directory, executor, store);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public DataDirectory directory() {
        return directory;
    }

    public RepositoryStore store() {
        return store;
    }

    public PersistenceExecutor executor() {
        return executor;
    }

    /** 等待排队的写入全部完成，便于随后读取文件做断言。 */
    public void awaitWrites() {
        try {
            if (!executor.awaitIdle(WRITE_TIMEOUT)) {
                throw new AssertionError("等待写盘超时");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("等待写盘时被中断", e);
        }
    }

    @Override
    public void close() {
        executor.close(Duration.ofSeconds(5));
    }
}
