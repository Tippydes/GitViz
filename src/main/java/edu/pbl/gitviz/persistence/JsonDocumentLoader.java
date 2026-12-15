package edu.pbl.gitviz.persistence;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import edu.pbl.gitviz.model.PersistenceNotice;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 所有用户 JSON 文件共用的“加载 → schemaVersion 检查与迁移 → 损坏隔离与 .bak 恢复 → 字段校验”引擎（§3.5、§3.7）。
 *
 * <p>同时服务于设置类（单对象字段级回退默认）与列表类（逐条跳过坏记录前先复制 {@code .corrupt-<时间戳>}）
 * 两类 JSON 文件，供 {@link RepositoryStore} 以及后续设置、筛选方案、书签存储复用。
 */
public final class JsonDocumentLoader {

    private static final DateTimeFormatter CORRUPT_TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    /** 校验模式：决定部分失效时按设置字段恢复默认，还是按列表记录复制 .corrupt 并跳过坏记录。 */
    public enum ValidationMode {
        SETTINGS {
            @Override
            boolean shouldBackupBeforeSkip() {
                return false;
            }

            @Override
            void emitNotice(String displayName, DecodeContext ctx, String skippedBackupName,
                            boolean skippedWithoutBackup, Consumer<PersistenceNotice> noticeSink) {
                if (ctx.repairedCount() > 0) {
                    noticeSink.accept(PersistenceNotice.settingsRepaired(displayName, ctx.repairedCount()));
                }
            }
        },
        LIST {
            @Override
            boolean shouldBackupBeforeSkip() {
                return true;
            }

            @Override
            void emitNotice(String displayName, DecodeContext ctx, String skippedBackupName,
                            boolean skippedWithoutBackup, Consumer<PersistenceNotice> noticeSink) {
                if (ctx.skippedCount() > 0) {
                    noticeSink.accept(PersistenceNotice.partialRecordsSkipped(
                            displayName, ctx.skippedCount(), skippedBackupName, skippedWithoutBackup));
                }
            }
        };

        abstract boolean shouldBackupBeforeSkip();

        abstract void emitNotice(String displayName, DecodeContext ctx, String skippedBackupName,
                                 boolean skippedWithoutBackup, Consumer<PersistenceNotice> noticeSink);
    }

    @FunctionalInterface
    interface CorruptTransfer {
        void transfer(Path source, Path target, boolean move) throws IOException;
    }

    @FunctionalInterface
    public interface JsonDocumentDecoder<T> {
        /** 解析并校验已通过 schemaVersion 检查的顶层 JSON 对象；若顶层结构不合法应抛出 {@link IllegalStateException}。 */
        T decode(JsonObject root, DecodeContext context);
    }

    /** 一种 JSON 文件的加载规格：避免在各个调用点散落大量参数。 */
    public record JsonDocumentSpec<T>(
            Path file,
            String displayName,
            String fallbackDescription,
            int currentVersion,
            Map<Integer, SchemaMigration> migrations,
            JsonDocumentDecoder<T> decoder,
            Supplier<T> defaultSupplier,
            Function<T, String> serializer,
            ValidationMode validationMode) {

        public JsonDocumentSpec {
            Objects.requireNonNull(file, "file");
            Objects.requireNonNull(displayName, "displayName");
            Objects.requireNonNull(fallbackDescription, "fallbackDescription");
            if (currentVersion < 1) {
                throw new IllegalArgumentException("currentVersion 必须 >= 1");
            }
            migrations = migrations == null ? Map.of() : Map.copyOf(migrations);
            Objects.requireNonNull(decoder, "decoder");
            Objects.requireNonNull(defaultSupplier, "defaultSupplier");
            Objects.requireNonNull(serializer, "serializer");
            Objects.requireNonNull(validationMode, "validationMode");
        }
    }

    /** 加载结果：值、本次运行是否允许写回该文件，以及实际对应的格式版本号。 */
    public record LoadOutcome<T>(T value, boolean persistent, int loadedSchemaVersion) {
    }

    /** 解码过程中的诊断上下文，由具体 Store 报告跳过的记录或修复的字段。 */
    public static final class DecodeContext {

        private final int targetSchemaVersion;
        private final List<String> skippedReasons = new ArrayList<>();
        private final List<String> repairedReasons = new ArrayList<>();

        private DecodeContext(int targetSchemaVersion) {
            this.targetSchemaVersion = targetSchemaVersion;
        }

        public int targetSchemaVersion() {
            return targetSchemaVersion;
        }

        public void markRecordSkipped(String reason) {
            skippedReasons.add(reason);
        }

        public void markFieldRepaired(String reason) {
            repairedReasons.add(reason);
        }

        public int skippedCount() {
            return skippedReasons.size();
        }

        public int repairedCount() {
            return repairedReasons.size();
        }

        List<String> skippedReasons() {
            return skippedReasons;
        }

        List<String> repairedReasons() {
            return repairedReasons;
        }
    }

    private record LoadEnvironment(
            Clock clock,
            AppLog log,
            boolean readOnly,
            BiConsumer<Path, String> writeSink,
            Consumer<PersistenceNotice> noticeSink,
            CorruptTransfer corruptTransfer) {
    }

    private JsonDocumentLoader() {
    }

    public static <T> LoadOutcome<T> load(PersistenceRuntime runtime, JsonDocumentSpec<T> spec) {
        Objects.requireNonNull(runtime, "runtime");
        Objects.requireNonNull(spec, "spec");
        return load(runtime.clock(), runtime.log(), runtime.isReadOnly(),
                runtime::submitWrite, runtime::reportNotice, spec);
    }

    static <T> LoadOutcome<T> load(Clock clock, AppLog log, boolean readOnly,
                                   BiConsumer<Path, String> writeSink, Consumer<PersistenceNotice> noticeSink,
                                   JsonDocumentSpec<T> spec) {
        return load(clock, log, readOnly, writeSink, noticeSink, JsonDocumentLoader::transferCorruptFile, spec);
    }

    static <T> LoadOutcome<T> load(Clock clock, AppLog log, boolean readOnly,
                                   BiConsumer<Path, String> writeSink, Consumer<PersistenceNotice> noticeSink,
                                   CorruptTransfer corruptTransfer, JsonDocumentSpec<T> spec) {
        LoadEnvironment env = new LoadEnvironment(clock, log, readOnly, writeSink, noticeSink, corruptTransfer);
        Path file = spec.file();
        if (!Files.exists(file)) {
            return new LoadOutcome<>(spec.defaultSupplier().get(), !readOnly, spec.currentVersion());
        }

        try {
            DecodedFile<T> primary = readAndProcessFile(file, false, env, spec);
            if (primary.higherVersion()) {
                env.noticeSink().accept(PersistenceNotice.higherSchemaVersion(
                        spec.displayName(), file.getFileName().toString(),
                        primary.fileSchemaVersion(), spec.currentVersion()));
            } else {
                spec.validationMode().emitNotice(
                        spec.displayName(), primary.ctx(), primary.skippedBackupName(),
                        primary.skippedWithoutBackup(), env.noticeSink());
            }
            return new LoadOutcome<>(primary.value(), primary.persistent(), primary.effectiveSchemaVersion());
        } catch (VersionBackupFailedException backupFailure) {
            // 备份失败必须中止迁移并保持只读：原文件完好，绝不能走损坏隔离把它改名
            env.log().error("迁移前无法备份旧版本文件，已中止迁移并保持只读：" + file, backupFailure);
            env.noticeSink().accept(PersistenceNotice.versionBackupFailed(
                    spec.displayName(), file.getFileName().toString(), backupFailure.getCause()));
            return new LoadOutcome<>(spec.defaultSupplier().get(), false, spec.currentVersion());
        } catch (Exception primaryFailure) {
            env.log().warn("加载 " + file + " 失败，尝试隔离并从备份恢复", primaryFailure);
            String corruptName = isolateCorruptFile(file, env);
            Path backup = AtomicFileWriter.backupFileFor(file);
            if (!Files.exists(backup)) {
                return fallbackToDefault(spec, env, corruptName, false);
            }
            try {
                DecodedFile<T> recovered = readAndProcessFile(backup, true, env, spec);
                boolean canPersist = recovered.persistent() && (env.readOnly() || corruptName != null);
                if (!env.readOnly() && !recovered.higherVersion() && corruptName != null) {
                    // 仅当损坏原文件已安全移走时写回恢复结果，避免覆写原本完好的 .bak
                    env.writeSink().accept(file, spec.serializer().apply(recovered.value()));
                }
                if (recovered.higherVersion()) {
                    env.noticeSink().accept(PersistenceNotice.higherSchemaVersion(
                            spec.displayName(), backup.getFileName().toString(),
                            recovered.fileSchemaVersion(), spec.currentVersion()));
                } else {
                    env.noticeSink().accept(PersistenceNotice.recoveredFromBackup(
                            spec.displayName(), corruptName, env.readOnly()));
                    spec.validationMode().emitNotice(
                            spec.displayName(), recovered.ctx(), recovered.skippedBackupName(),
                            recovered.skippedWithoutBackup(), env.noticeSink());
                }
                return new LoadOutcome<>(recovered.value(), canPersist, recovered.effectiveSchemaVersion());
            } catch (Exception backupFailure) {
                env.log().error("备份文件也不可用，保留 .bak 原样并回退默认值：" + backup, backupFailure);
                return fallbackToDefault(spec, env, corruptName, true);
            }
        }
    }

    private static <T> LoadOutcome<T> fallbackToDefault(JsonDocumentSpec<T> spec, LoadEnvironment env,
                                                        String corruptName, boolean backupAlsoCorrupt) {
        env.noticeSink().accept(PersistenceNotice.corruptWithoutBackup(
                spec.displayName(), corruptName, spec.fallbackDescription(), backupAlsoCorrupt, env.readOnly()));
        boolean allowFutureWrites = !env.readOnly() && corruptName != null;
        return new LoadOutcome<>(spec.defaultSupplier().get(), allowFutureWrites, spec.currentVersion());
    }

    private static <T> DecodedFile<T> readAndProcessFile(Path sourceFile, boolean sourceIsBackup,
                                                           LoadEnvironment env,
                                                           JsonDocumentSpec<T> spec) throws IOException {
        String raw = GitVizJson.readString(sourceFile);
        JsonObject root;
        try {
            root = JsonFieldReader.parseStrictObject(raw);
        } catch (JsonParseException | IllegalStateException e) {
            throw new IllegalStateException("JSON 解析失败：" + sourceFile, e);
        }

        OptionalInt versionOpt = JsonFieldReader.readStrictInt(root, "schemaVersion");
        if (versionOpt.isEmpty() || versionOpt.getAsInt() < 1) {
            throw new IllegalStateException("缺少或无效的 schemaVersion：" + sourceFile);
        }
        int fileVersion = versionOpt.getAsInt();

        if (fileVersion > spec.currentVersion()) {
            env.log().warn(sourceFile.getFileName() + " 的版本 v" + fileVersion
                    + " 高于当前程序支持版本 v" + spec.currentVersion() + "，将以只读方式尽力加载");
            DecodeContext ctx = new DecodeContext(spec.currentVersion());
            T value;
            try {
                value = spec.decoder().decode(root, ctx);
            } catch (RuntimeException e) {
                // 高版本若调整了顶层结构，绝不隔离或覆写新版文件，回退内存默认值并保持只读
                env.log().warn("高版本文件结构与当前版本不兼容，已回退空数据并保持只读：" + sourceFile, e);
                value = spec.defaultSupplier().get();
            }
            return new DecodedFile<>(value, false, true, fileVersion, spec.currentVersion(), ctx, null, false);
        }

        boolean migrated = false;
        if (fileVersion < spec.currentVersion()) {
            if (!env.readOnly() && !sourceIsBackup) {
                try {
                    copyVersionBackup(sourceFile, fileVersion, env.log());
                } catch (IOException e) {
                    throw new VersionBackupFailedException(sourceFile, fileVersion, e);
                }
            }
            root = applyMigrations(root, fileVersion, spec.currentVersion(), spec.migrations());
            migrated = true;
            env.log().info("已将 " + sourceFile.getFileName() + " 从 v" + fileVersion + " 迁移至 v" + spec.currentVersion());
        }

        DecodeContext ctx = new DecodeContext(spec.currentVersion());
        T value = spec.decoder().decode(root, ctx);

        for (String reason : ctx.repairedReasons()) {
            env.log().warn(spec.displayName() + " 字段已恢复默认：" + reason);
        }

        String skippedBackupName = null;
        boolean skippedWithoutBackup = false;
        if (spec.validationMode().shouldBackupBeforeSkip() && ctx.skippedCount() > 0) {
            for (String reason : ctx.skippedReasons()) {
                env.log().warn(spec.displayName() + " 跳过无效记录：" + reason);
            }
            if (!env.readOnly() && !sourceIsBackup) {
                skippedBackupName = copyCorruptSnapshot(sourceFile, env);
                skippedWithoutBackup = skippedBackupName == null;
            }
        }

        if (migrated && !env.readOnly() && !sourceIsBackup && !skippedWithoutBackup) {
            env.writeSink().accept(spec.file(), spec.serializer().apply(value));
        }

        boolean persistent = !env.readOnly() && !skippedWithoutBackup;
        return new DecodedFile<>(
                value, persistent, false, fileVersion, spec.currentVersion(), ctx,
                skippedBackupName, skippedWithoutBackup);
    }

    private static JsonObject applyMigrations(JsonObject root, int fromVersion, int targetVersion,
                                              Map<Integer, SchemaMigration> migrations) {
        JsonObject current = root;
        for (int v = fromVersion; v < targetVersion; v++) {
            SchemaMigration step = migrations.get(v);
            if (step == null) {
                throw new IllegalStateException("缺少从 v" + v + " 到 v" + (v + 1) + " 的迁移步骤");
            }
            current = Objects.requireNonNull(step.migrate(current), "迁移步骤返回了 null");
        }
        current = current.deepCopy();
        current.addProperty("schemaVersion", targetVersion);
        return current;
    }

    /** 迁移前写不出 .vN.bak：中止加载，由 {@link #load} 转为只读默认值并提示，不触发损坏隔离。 */
    private static final class VersionBackupFailedException extends RuntimeException {
        VersionBackupFailedException(Path file, int oldVersion, IOException cause) {
            super("无法备份 " + file.getFileName() + " 的 v" + oldVersion + " 版本：" + file, cause);
        }
    }

    private static void copyVersionBackup(Path file, int oldVersion, AppLog log) throws IOException {
        Path versionBackup = file.resolveSibling(file.getFileName() + ".v" + oldVersion + ".bak");
        Files.copy(file, versionBackup, StandardCopyOption.REPLACE_EXISTING);
        log.info("迁移前已保存旧版本备份：" + versionBackup.getFileName());
    }

    private static String isolateCorruptFile(Path file, LoadEnvironment env) {
        if (env.readOnly()) {
            return null;
        }
        return transferCorrupt(file, env, true);
    }

    private static String copyCorruptSnapshot(Path file, LoadEnvironment env) {
        if (env.readOnly()) {
            return null;
        }
        return transferCorrupt(file, env, false);
    }

    private static String transferCorrupt(Path file, LoadEnvironment env, boolean move) {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        Path target = uniqueCorruptPath(file, env.clock());
        try {
            env.corruptTransfer().transfer(file, target, move);
            env.log().warn((move ? "已隔离损坏文件：" : "跳过无效记录前已备份原文件：") + target.getFileName());
            return target.getFileName().toString();
        } catch (IOException e) {
            env.log().error((move ? "隔离损坏文件失败：" : "备份含无效记录的文件失败：") + file, e);
            return null;
        }
    }

    private static void transferCorruptFile(Path source, Path target, boolean move) throws IOException {
        if (move) {
            Files.move(source, target);
        } else {
            Files.copy(source, target);
        }
    }

    private static Path uniqueCorruptPath(Path file, Clock clock) {
        String stamp = CORRUPT_TIMESTAMP.format(OffsetDateTime.now(clock));
        String baseName = file.getFileName() + ".corrupt-" + stamp;
        Path candidate = file.resolveSibling(baseName);
        int seq = 1;
        while (Files.exists(candidate)) {
            candidate = file.resolveSibling(baseName + "-" + seq++);
        }
        return candidate;
    }

    private record DecodedFile<T>(
            T value,
            boolean persistent,
            boolean higherVersion,
            int fileSchemaVersion,
            int effectiveSchemaVersion,
            DecodeContext ctx,
            String skippedBackupName,
            boolean skippedWithoutBackup) {
    }
}
