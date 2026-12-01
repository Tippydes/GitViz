package edu.pbl.gitviz.service;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 已有 GitViz 实例正在使用同一数据目录（T01、§3.7 表 18）。
 *
 * <p>位于服务层，使界面层不必依赖 {@code persistence} 包中的异常类型（§1.3 单向依赖）。
 */
public final class AppAlreadyRunningException extends Exception {

    private static final long serialVersionUID = 1L;

    private final transient Path dataDirectory;

    public AppAlreadyRunningException(Path dataDirectory, Throwable cause) {
        super("程序已在运行（数据目录被占用：" + Objects.requireNonNull(dataDirectory, "dataDirectory") + "）", cause);
        this.dataDirectory = dataDirectory;
    }

    public Path dataDirectory() {
        return dataDirectory;
    }
}
