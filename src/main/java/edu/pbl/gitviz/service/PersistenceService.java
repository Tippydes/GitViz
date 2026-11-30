package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.PersistenceNotice;
import edu.pbl.gitviz.persistence.AtomicFileWriter;
import edu.pbl.gitviz.persistence.DataDirectory;
import edu.pbl.gitviz.persistence.InstanceAlreadyRunningException;
import edu.pbl.gitviz.persistence.PersistenceRuntime;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 持久化生命周期门面（服务层）：为仓库记录以及后续设置、筛选方案、书签服务提供共享的
 * 数据目录、单实例锁、只读状态、运行日志与退出排空（§1.3、§3.6、§3.7）。
 *
 * <p>界面层只持有本类与 {@link PersistenceNotice}，不接触持久化层实现类。
 */
public final class PersistenceService implements AutoCloseable {

    private final PersistenceRuntime runtime;

    private PersistenceService(PersistenceRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    /** 使用默认数据目录 {@code ~/.gitviz} 启动持久化运行时。 */
    public static PersistenceService openDefault() throws AppAlreadyRunningException {
        return open(DataDirectory.defaultLocation().path(), Clock.systemDefaultZone());
    }

    public static PersistenceService open(Path dataRoot, Clock clock) throws AppAlreadyRunningException {
        return openRuntime(dataRoot, () -> PersistenceRuntime.open(dataRoot, clock));
    }

    /** 仅同包测试使用：注入写入探测与原子写入器，模拟只读目录或运行期写盘失败。 */
    static PersistenceService open(Path dataRoot, Clock clock, PersistenceRuntime.WriteProbe probe,
                                   AtomicFileWriter writer) throws AppAlreadyRunningException {
        return openRuntime(dataRoot, () -> PersistenceRuntime.open(dataRoot, clock, probe, writer));
    }

    private static PersistenceService openRuntime(Path dataRoot, RuntimeOpener opener)
            throws AppAlreadyRunningException {
        try {
            return new PersistenceService(opener.open());
        } catch (InstanceAlreadyRunningException e) {
            throw new AppAlreadyRunningException(dataRoot.toAbsolutePath().normalize(), e);
        }
    }

    @FunctionalInterface
    private interface RuntimeOpener {
        PersistenceRuntime open() throws InstanceAlreadyRunningException;
    }

    /** 供服务层其他业务门面（仓库、设置、方案、书签）共享同一个持久化运行时。 */
    PersistenceRuntime runtime() {
        return runtime;
    }

    public Path dataDirectory() {
        return runtime.dataDirectory().path();
    }

    public boolean isReadOnly() {
        return runtime.isReadOnly();
    }

    public List<PersistenceNotice> notices() {
        return runtime.notices();
    }

    public void addNoticeListener(Consumer<PersistenceNotice> listener) {
        runtime.addNoticeListener(listener);
    }

    public void removeNoticeListener(Consumer<PersistenceNotice> listener) {
        runtime.removeNoticeListener(listener);
    }

    boolean awaitWrites(Duration timeout) {
        try {
            return runtime.awaitWrites(timeout);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override
    public void close() {
        runtime.close();
    }
}
