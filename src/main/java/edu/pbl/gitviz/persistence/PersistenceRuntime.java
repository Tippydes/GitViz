package edu.pbl.gitviz.persistence;

import edu.pbl.gitviz.model.PersistenceNotice;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 所有持久化 Store 共用的运行时生命周期：数据目录初始化、单实例文件锁（{@code app.lock}）、
 * 写入探测与只读模式、残留 {@code .tmp} 清理、按天滚动的运行日志以及单线程 {@link PersistenceExecutor}。
 *
 * <p>关闭顺序严格遵循 T25：先在超时预算内排空并停止写线程，再关闭日志，最后释放单实例锁，
 * 避免另一个实例在写线程尚未落盘前抢先启动。
 */
public final class PersistenceRuntime implements AutoCloseable {

    /** 探测数据目录是否可写；测试可注入模拟故障，避免在 Windows 上依赖 ACL 技巧。 */
    @FunctionalInterface
    public interface WriteProbe {
        void check(DataDirectory data) throws IOException;
    }

    private final DataDirectory dataDirectory;
    private final Clock clock;
    private final SingleInstanceLock instanceLock;
    private final AppLog log;
    private final PersistenceExecutor executor;
    private final boolean readOnly;

    private final List<PersistenceNotice> notices = new ArrayList<>();
    private final CopyOnWriteArrayList<Consumer<PersistenceNotice>> noticeListeners = new CopyOnWriteArrayList<>();

    private PersistenceRuntime(DataDirectory dataDirectory, Clock clock, SingleInstanceLock instanceLock,
                               AppLog log, boolean readOnly, PersistenceNotice initialNotice) {
        this.dataDirectory = Objects.requireNonNull(dataDirectory, "dataDirectory");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.instanceLock = instanceLock;
        this.log = Objects.requireNonNull(log, "log");
        this.readOnly = readOnly;
        if (initialNotice != null) {
            this.notices.add(initialNotice);
        }
        this.executor = readOnly ? null : new PersistenceExecutor(new AtomicFileWriter(), this::onWriteFailure);
    }

    /** 使用默认目录探测启动持久化运行时。 */
    public static PersistenceRuntime open(Path dataRoot, Clock clock) throws InstanceAlreadyRunningException {
        return open(dataRoot, clock, DataDirectory::probeWritable);
    }

    /** 可注入写入探测，便于服务层或测试模拟只读降级路径。 */
    public static PersistenceRuntime open(Path dataRoot, Clock clock, WriteProbe writeProbe)
            throws InstanceAlreadyRunningException {
        Objects.requireNonNull(dataRoot, "dataRoot");
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(writeProbe, "writeProbe");

        DataDirectory data = new DataDirectory(dataRoot);
        try {
            data.createIfMissing();
        } catch (IOException e) {
            return openReadOnly(data, clock, null, e);
        }

        // 先抢单实例锁，再清理 .tmp：否则第二个实例会把正在运行的第一个实例写了一半的 .tmp 删掉
        SingleInstanceLock instanceLock;
        try {
            Optional<SingleInstanceLock> acquired = SingleInstanceLock.tryAcquire(data.lockFile());
            if (acquired.isEmpty()) {
                throw new InstanceAlreadyRunningException(data.lockFile());
            }
            instanceLock = acquired.get();
        } catch (IOException e) {
            return openReadOnly(data, clock, null, e);
        }

        try {
            writeProbe.check(data);
        } catch (IOException e) {
            // 只读模式不向磁盘写入，释放已获取的锁文件以与其余只读入口行为一致
            return openReadOnly(data, clock, instanceLock, e);
        }

        int cleaned = cleanStaleTempQuietly(data);
        AppLog log = AppLog.open(data.logsDirectory(), clock);
        log.info("GitViz 持久化运行时已就绪：" + data.path());
        if (cleaned > 0) {
            log.info("启动时清理残留临时文件 " + cleaned + " 个");
        }
        return new PersistenceRuntime(data, clock, instanceLock, log, false, null);
    }

    private static PersistenceRuntime openReadOnly(DataDirectory data, Clock clock,
                                                   SingleInstanceLock instanceLock, IOException cause) {
        if (instanceLock != null) {
            instanceLock.close();
        }
        PersistenceNotice notice = PersistenceNotice.readOnlyMode(data.path(), cause);
        System.err.println(notice.summary() + "：" + cause.getMessage());
        return new PersistenceRuntime(data, clock, null, AppLog.disabled(), true, notice);
    }

    private static int cleanStaleTempQuietly(DataDirectory data) {
        try {
            return data.deleteStaleTempFiles();
        } catch (IOException e) {
            return 0;
        }
    }

    public DataDirectory dataDirectory() {
        return dataDirectory;
    }

    /**
     * 组装分析缓存（§3.4.6～§3.4.8）。缓存的两个 CSV 由写线程流式写出，不经过内存里的整份字符串；
     * 只读模式下 {@code executor} 为空，缓存只读不写。
     */
    public AnalysisCache newAnalysisCache() {
        return new AnalysisCache(dataDirectory, clock, executor);
    }

    public Clock clock() {
        return clock;
    }

    public AppLog log() {
        return log;
    }

    public boolean isReadOnly() {
        return readOnly;
    }

    /** 提交异步写盘；只读模式下静默忽略，仅在内存中保持本次运行修改（§3.7 表 18）。 */
    public void submitWrite(Path target, String content) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(content, "content");
        if (readOnly || executor == null) {
            return;
        }
        executor.submit(target, content);
    }

    /** 记录并广播一条持久化状态提示（线程安全）。 */
    public void reportNotice(PersistenceNotice notice) {
        Objects.requireNonNull(notice, "notice");
        synchronized (notices) {
            notices.add(notice);
        }
        for (Consumer<PersistenceNotice> listener : noticeListeners) {
            listener.accept(notice);
        }
    }

    public List<PersistenceNotice> notices() {
        synchronized (notices) {
            return List.copyOf(notices);
        }
    }

    public void addNoticeListener(Consumer<PersistenceNotice> listener) {
        noticeListeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeNoticeListener(Consumer<PersistenceNotice> listener) {
        noticeListeners.remove(listener);
    }

    /** 等待排队写入完成；只读模式无写入任务，立即返回 true。 */
    public boolean awaitWrites(Duration timeout) throws InterruptedException {
        if (executor == null) {
            return true;
        }
        return executor.awaitIdle(timeout);
    }

    @Override
    public void close() {
        close(PersistenceExecutor.DEFAULT_CLOSE_TIMEOUT);
    }

    public void close(Duration timeout) {
        try {
            if (executor != null) {
                executor.close(timeout);
            }
            log.info("持久化运行时已关闭");
            log.close();
        } finally {
            if (instanceLock != null) {
                instanceLock.close();
            }
        }
    }

    private void onWriteFailure(IOException failure) {
        log.error("写入数据文件失败", failure);
        reportNotice(PersistenceNotice.writeFailed(failure));
    }
}
