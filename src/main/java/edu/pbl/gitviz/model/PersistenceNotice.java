package edu.pbl.gitviz.model;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 持久化异常与恢复的非阻塞状态提示（§2.2.6 表 3、§3.7 表 18）。
 *
 * <p>在后台或启动阶段生成后交给界面层展示（不弹窗），本身不可变。
 *
 * @param kind                   提示类别
 * @param summary                状态栏 / 提示条短摘要
 * @param detail                 给初学者看的完整中文说明
 * @param persistent             为 true 时持续显示（如只读模式、高版本只读）；为 false 时允许关闭
 * @param offerOpenDataDirectory 是否提供“打开数据目录”入口
 * @param technicalDetails       可折叠或悬停展示的技术信息，没有时为 null
 */
public record PersistenceNotice(
        Kind kind,
        String summary,
        String detail,
        boolean persistent,
        boolean offerOpenDataDirectory,
        String technicalDetails) {

    public enum Kind {
        /** 数据目录不可写，程序处于只读模式（持续警告）。 */
        READ_ONLY_MODE,
        /** 文件格式版本高于当前程序，只读不写回（持续警告）。 */
        HIGHER_SCHEMA_VERSION,
        /** 数据文件损坏后已从备份恢复、跳过异常记录或回退默认。 */
        RECOVERED_OR_REPAIRED,
        /** 运行期写盘失败，修改暂存内存中。 */
        WRITE_FAILED
    }

    public PersistenceNotice {
        Objects.requireNonNull(kind, "kind");
        if (summary == null || summary.isBlank()) {
            throw new IllegalArgumentException("summary 不能为空");
        }
        detail = detail == null ? "" : detail;
    }

    public boolean isWarning() {
        return kind != Kind.RECOVERED_OR_REPAIRED || persistent;
    }

    /** 数据目录无法创建或写入探测失败时进入只读模式的持续警告。 */
    public static PersistenceNotice readOnlyMode(Path dataDirectory, Throwable cause) {
        Objects.requireNonNull(dataDirectory, "dataDirectory");
        String tech = "数据目录：" + dataDirectory
                + (cause == null ? "" : "\n原因：" + cause);
        return new PersistenceNotice(
                Kind.READ_ONLY_MODE,
                "数据目录不可写，当前处于只读模式",
                "无法向数据目录写入文件，已有数据仍可查看；本次运行中的修改不会保存到磁盘。请检查目录权限或磁盘空间。",
                true,
                true,
                tech);
    }

    /** JSON 解析或顶层结构损坏，已隔离原文件并从 .bak 恢复成功。 */
    public static PersistenceNotice recoveredFromBackup(String displayName, String corruptFileName) {
        return recoveredFromBackup(displayName, corruptFileName, false);
    }

    /**
     * JSON 解析或顶层结构损坏，尝试隔离原文件并从 .bak 恢复成功。
     *
     * <p>若在可写状态下未能把损坏的原文件改名隔离，则本次运行禁止写回并持续警示（§3.6 ①）。
     */
    public static PersistenceNotice recoveredFromBackup(String displayName, String corruptFileName, boolean readOnly) {
        String label = nonBlank(displayName, "数据");
        if (!isBlank(corruptFileName)) {
            return new PersistenceNotice(
                    Kind.RECOVERED_OR_REPAIRED,
                    label + "文件已损坏，已从备份恢复",
                    "原文件已改名保留为 " + corruptFileName + "，程序已从 .bak 备份自动恢复数据。",
                    false,
                    true,
                    null);
        }
        if (readOnly) {
            return new PersistenceNotice(
                    Kind.RECOVERED_OR_REPAIRED,
                    label + "文件已损坏，已从备份恢复",
                    "原文件仍保留在原处（只读状态下未改名），程序已从 .bak 备份临时恢复本次数据。",
                    false,
                    true,
                    null);
        }
        return new PersistenceNotice(
                Kind.RECOVERED_OR_REPAIRED,
                label + "文件已损坏，已从备份恢复（本次只读）",
                "无法将损坏的原文件改名隔离；为避免覆盖原文件与 .bak 备份，程序已从 .bak 恢复本次数据，且本次运行不会写回该文件。",
                true,
                true,
                null);
    }

    /**
     * 主文件损坏且无可用备份（或备份也损坏），已回退为默认值或空列表。
     *
     * <p>若在可写状态下未能把损坏的原文件改名隔离，则本次运行禁止写回并持续警示（§3.6 ①）。
     */
    public static PersistenceNotice corruptWithoutBackup(String displayName, String corruptFileName,
                                                         String fallbackDescription, boolean backupAlsoCorrupt,
                                                         boolean readOnly) {
        String label = nonBlank(displayName, "数据");
        String fallback = nonBlank(fallbackDescription, "默认值");
        boolean quarantineFailed = !readOnly && isBlank(corruptFileName);
        String baseSummary = backupAlsoCorrupt
                ? label + "文件及备份均已损坏，已使用" + fallback
                : label + "文件已损坏且无可用备份，已使用" + fallback;
        String summary = quarantineFailed ? baseSummary + "（本次只读）" : baseSummary;
        String detail;
        if (quarantineFailed) {
            detail = "无法将损坏的原文件改名隔离；为保护原文件，程序已回退为" + fallback + "，且本次运行不会写回该文件。";
        } else if (!isBlank(corruptFileName)) {
            detail = "损坏的原文件已保留为 " + corruptFileName + "，程序已使用" + fallback + "启动。";
        } else {
            detail = "原文件仍保留在原处（只读状态下未改名），程序已回退为" + fallback + "以继续启动。";
        }
        return new PersistenceNotice(Kind.RECOVERED_OR_REPAIRED, summary, detail, quarantineFailed, true, null);
    }

    /**
     * 列表类文件中部分记录缺少主键、类型错误或约束无效：已复制原文件为 .corrupt 并跳过坏记录；
     * 若复制失败则禁止本次写回并持续警示（§3.6 ①）。
     */
    public static PersistenceNotice partialRecordsSkipped(String displayName, int skippedCount,
                                                          String backupCopyName, boolean writeDisabled) {
        String label = nonBlank(displayName, "数据");
        if (writeDisabled) {
            return new PersistenceNotice(
                    Kind.RECOVERED_OR_REPAIRED,
                    label + "中跳过 " + skippedCount + " 条无效记录（备份失败，本次只读）",
                    "跳过异常记录前无法备份原文件为 .corrupt；为避免覆盖原文件中的异常记录，本次运行不会写回该文件，其余有效记录仍可正常使用。",
                    true,
                    true,
                    null);
        }
        String copyHint = isBlank(backupCopyName)
                ? "异常记录已被跳过"
                : "原文件已备份为 " + backupCopyName;
        return new PersistenceNotice(
                Kind.RECOVERED_OR_REPAIRED,
                label + "中跳过 " + skippedCount + " 条无效记录",
                copyHint + "，其余有效记录仍可正常使用。",
                false,
                true,
                null);
    }

    /** 设置类文件中部分字段校验失败：仅失效字段恢复默认，其余字段保留。 */
    public static PersistenceNotice settingsRepaired(String displayName, int repairedCount) {
        String label = nonBlank(displayName, "设置");
        return new PersistenceNotice(
                Kind.RECOVERED_OR_REPAIRED,
                label + "文件中 " + repairedCount + " 项无效配置已恢复默认值",
                "其余有效配置已保留；如需永久生效请检查数据目录中的配置文件。",
                false,
                true,
                null);
    }

    /**
     * 旧版本文件迁移前无法写出 {@code .vN.bak} 备份：中止迁移、保留原文件不动并禁止本次写回。
     * 绝不能把这种情况当成文件损坏去改名隔离（§3.5、§3.7）。
     */
    public static PersistenceNotice versionBackupFailed(String displayName, String fileName, Throwable cause) {
        String label = nonBlank(displayName, "数据");
        String tech = "文件：" + fileName + (cause == null ? "" : "\n原因：" + cause);
        return new PersistenceNotice(
                Kind.RECOVERED_OR_REPAIRED,
                label + "文件迁移前备份失败（本次只读）",
                "无法把旧版本 " + fileName + " 复制为迁移前备份，程序已中止迁移并保留原文件不动。"
                        + "为避免丢失原配置，本次运行不会写回该文件；请检查磁盘空间或目录权限后重新启动。",
                true,
                true,
                tech);
    }

    /** 文件 schemaVersion 高于当前程序支持的格式版本：尽力读取并禁止本次写回。 */
    public static PersistenceNotice higherSchemaVersion(String displayName, String fileName,
                                                        int fileVersion, int supportedVersion) {
        String label = nonBlank(displayName, "数据");
        return new PersistenceNotice(
                Kind.HIGHER_SCHEMA_VERSION,
                label + "文件来自更新版本的程序，已只读加载",
                fileName + " 的格式版本（v" + fileVersion + "）高于当前程序支持的版本（v" + supportedVersion
                        + "），为避免覆盖新版字段，本次运行不会写回该文件。",
                true,
                true,
                "文件：" + fileName + "\n文件版本：v" + fileVersion + "，支持版本：v" + supportedVersion);
    }

    /** 运行期写盘失败的非崩溃提示。 */
    public static PersistenceNotice writeFailed(Throwable cause) {
        return new PersistenceNotice(
                Kind.WRITE_FAILED,
                "保存数据文件失败（本次修改暂未写入磁盘）",
                "写入本地数据文件时发生错误，当前内容仍保留在内存中。请检查磁盘空间、目录权限或杀毒软件占用。",
                false,
                true,
                cause == null ? null : cause.toString());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String nonBlank(String value, String fallback) {
        return isBlank(value) ? fallback : value;
    }
}
