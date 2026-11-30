package edu.pbl.gitviz.persistence;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 启动获取 {@code app.lock} 独占锁失败（T01、§3.7 表 18）：说明同一数据目录下已有 GitViz 实例在运行。
 */
public final class InstanceAlreadyRunningException extends Exception {

    private static final long serialVersionUID = 1L;

    private final transient Path lockFile;

    public InstanceAlreadyRunningException(Path lockFile) {
        super("程序已在运行（锁文件已被占用：" + Objects.requireNonNull(lockFile, "lockFile") + "）");
        this.lockFile = lockFile;
    }

    public Path lockFile() {
        return lockFile;
    }
}
