package edu.pbl.gitviz.service;

/**
 * 打开仓库的进度回调（§2.2.6(a)）。在后台线程上、每完成一条提交就回调一次，
 * 界面层负责把它转到 JavaFX 应用线程上显示。
 *
 * <p>回调必须很快返回：它在读取 git 输出的线程上执行，任何阻塞都会拖慢读取。
 */
@FunctionalInterface
public interface LoadListener {

    /** 不关心进度（例如单元测试和"重新读取一次"的内部调用）。 */
    LoadListener NONE = progress -> {
    };

    void onProgress(LoadProgress progress);
}
