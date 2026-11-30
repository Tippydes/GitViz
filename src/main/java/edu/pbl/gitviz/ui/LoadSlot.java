package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitException;
import javafx.concurrent.Task;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * 统一管理单个异步读取槽位：新请求或离开页面时取消前序读取，并丢弃过期回调。
 */
final class LoadSlot<T> {

    @FunctionalInterface
    interface BackgroundWork<T> {
        T run(CancellationToken token) throws Exception;
    }

    private final Executor executor;
    private CancellationToken activeToken;
    private Task<T> activeTask;

    LoadSlot(Executor executor) {
        this.executor = Objects.requireNonNull(executor, "executor");
    }

    void start(BackgroundWork<T> work, Consumer<T> onSuccess, Consumer<Throwable> onError) {
        cancel();
        CancellationToken token = new CancellationToken();
        Task<T> task = new Task<>() {
            @Override
            protected T call() throws Exception {
                return work.run(token);
            }
        };
        task.setOnSucceeded(e -> {
            if (activeTask != task) {
                return;
            }
            clearActive();
            onSuccess.accept(task.getValue());
        });
        task.setOnFailed(e -> {
            if (activeTask != task) {
                return;
            }
            clearActive();
            Throwable error = task.getException();
            if (error instanceof GitException gitError && gitError.kind() == GitException.Kind.CANCELLED) {
                return;
            }
            onError.accept(error);
        });
        activeToken = token;
        activeTask = task;
        executor.execute(task);
    }

    void cancel() {
        if (activeToken != null) {
            activeToken.cancel();
        }
        if (activeTask != null) {
            activeTask.cancel();
        }
        clearActive();
    }

    private void clearActive() {
        activeToken = null;
        activeTask = null;
    }
}
