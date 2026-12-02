package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.service.LoadProgress;
import edu.pbl.gitviz.service.LoadStep;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 每一步最近一次带结论的步骤文字（§2.2.6(a)）。
 *
 * <p>P2 要等 300 毫秒才创建（小型仓库不该让对话框一闪而过），而"检查缓存"通常在这个时间窗内就结束了：
 * 等对话框建好，它拿到的是"读取提交"的快照，自己那份"已完成步骤"的数组还是空的，于是
 * "缓存命中 / 需全量构建 / 缓存损坏"这些结论就丢了——而那正是用户判断"这次为什么快或慢"的依据。
 *
 * <p>结论因此留在这里，按步骤保存，与"当前进行到哪一步"无关。写入发生在后台线程的进度回调里，
 * 读取发生在 JavaFX 应用线程，所以用并发容器。
 */
final class StepDetails {

    private final Map<LoadStep, String> byStep = new ConcurrentHashMap<>();

    /** 记下一次进度：只有带结论的才留下，普通进度不会抹掉已经记下的结论。 */
    void record(LoadProgress progress) {
        if (!progress.detail().isEmpty()) {
            byStep.put(progress.step(), LoadTask.describe(progress));
        }
    }

    /** 某一步最近一次带结论的文字；这一步没有过结论时返回 null。 */
    String of(LoadStep step) {
        return byStep.get(step);
    }
}
