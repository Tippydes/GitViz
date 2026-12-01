package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.PersistenceNotice;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 维护当前界面正在展示的持久化提醒（P1 提示条与工作区状态栏共用，§2.2.6 表 3、§3.7 表 18）。
 *
 * <p>持续性警告（如只读模式、高版本只读）排在前面且不可关闭；普通恢复提示与运行期写盘失败提示允许用户手动关闭。
 * 纯 Java 实现，不依赖 JavaFX，可直接单测。
 */
public final class PersistenceNoticeBoard {

    /** 供工作区底部状态栏渲染的紧凑摘要。 */
    public record StatusBarSummary(
            String text,
            String tooltip,
            boolean hasDismissible,
            boolean hasOpenDataDirectory,
            boolean severe) {
    }

    private final List<PersistenceNotice> notices = new ArrayList<>();

    public PersistenceNoticeBoard(List<PersistenceNotice> initial) {
        if (initial != null) {
            for (PersistenceNotice notice : initial) {
                add(notice);
            }
        }
    }

    /** 添加一条提醒；内容完全相同的活动提醒不重复叠加，持续性警告优先排在前面。 */
    public void add(PersistenceNotice notice) {
        Objects.requireNonNull(notice, "notice");
        if (notices.contains(notice)) {
            return;
        }
        if (notice.persistent()) {
            int insertAt = 0;
            while (insertAt < notices.size() && notices.get(insertAt).persistent()) {
                insertAt++;
            }
            notices.add(insertAt, notice);
        } else {
            notices.add(notice);
        }
    }

    public List<PersistenceNotice> active() {
        return List.copyOf(notices);
    }

    /** 关闭单条可关闭提示；持续警告不可关闭，返回 false。 */
    public boolean dismiss(PersistenceNotice notice) {
        if (notice == null || notice.persistent()) {
            return false;
        }
        return notices.remove(notice);
    }

    /** 一次关闭所有可忽略提示（保留只读模式与高版本只读等持续警告）。 */
    public boolean dismissAllDismissible() {
        return notices.removeIf(notice -> !notice.persistent());
    }

    public Optional<StatusBarSummary> statusSummary() {
        if (notices.isEmpty()) {
            return Optional.empty();
        }
        PersistenceNotice head = notices.get(0);
        String text = notices.size() == 1
                ? head.summary()
                : head.summary() + "（另有 " + (notices.size() - 1) + " 条提醒）";
        String tooltip = notices.stream()
                .map(n -> n.detail().isBlank() ? n.summary() : n.summary() + "：" + n.detail())
                .collect(Collectors.joining("\n\n"));
        boolean hasDismissible = notices.stream().anyMatch(n -> !n.persistent());
        boolean hasOpenDataDir = notices.stream().anyMatch(PersistenceNotice::offerOpenDataDirectory);
        boolean severe = notices.stream().anyMatch(PersistenceNotice::isWarning);
        return Optional.of(new StatusBarSummary(text, tooltip, hasDismissible, hasOpenDataDir, severe));
    }
}
