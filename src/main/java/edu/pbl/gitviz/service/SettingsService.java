package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.AppSettings;
import edu.pbl.gitviz.persistence.SettingsStore;

import java.nio.file.Path;
import java.time.Clock;
import java.util.Objects;

/**
 * 应用设置门面（服务层）：settings.json 的读写入口（§3.4.2、§3.6 ⑤⑧）。
 *
 * <p>界面层只依赖本类与 {@link AppSettings}，不接触持久化层的类（§1.3 单向依赖）。
 * {@link #settings()} 返回不可变对象；{@link #save} 立即整文件重写。
 */
public final class SettingsService implements AutoCloseable {

    private final PersistenceService persistence;
    private final boolean ownsPersistence;
    private final SettingsStore store;

    private SettingsService(PersistenceService persistence, boolean ownsPersistence, SettingsStore store) {
        this.persistence = Objects.requireNonNull(persistence, "persistence");
        this.ownsPersistence = ownsPersistence;
        this.store = Objects.requireNonNull(store, "store");
    }

    /** 在共享的 {@link PersistenceService} 上打开设置；关闭时不会关闭共享的生命周期。 */
    public static SettingsService open(PersistenceService persistence) {
        Objects.requireNonNull(persistence, "persistence");
        return new SettingsService(persistence, false, SettingsStore.load(persistence.runtime()));
    }

    /** 独立打开（供单测使用）：内部创建并管理自己的 {@link PersistenceService}。 */
    public static SettingsService open(Path dataRoot, Clock clock) throws AppAlreadyRunningException {
        PersistenceService persistence = PersistenceService.open(dataRoot, clock);
        return new SettingsService(persistence, true, SettingsStore.load(persistence.runtime()));
    }

    /** 当前设置。只在 JavaFX 应用线程读取。 */
    public AppSettings settings() {
        return store.settings();
    }

    /**
     * 保存并立即写盘（§3.6 ⑤）。只读模式或高版本文件由持久化层保护，不会覆写磁盘。
     *
     * @return 实际保存的值（若持久化层做了版本归一，可能与入参略有不同）
     */
    public AppSettings save(AppSettings settings) {
        store.save(Objects.requireNonNull(settings, "settings"));
        return store.settings();
    }

    @Override
    public void close() {
        if (ownsPersistence) {
            persistence.close();
        }
    }
}
