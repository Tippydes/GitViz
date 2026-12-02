package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.FilterPreset;
import edu.pbl.gitviz.model.RangeType;
import javafx.beans.Observable;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.ObjectBinding;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableSet;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 可观察的筛选状态（§2.3.3）：P3 的筛选栏修改它，P3 的列表与之后的 P4 统计都监听它，
 * 两页看到的是同一份条件，数字始终一致。
 *
 * <p>条件只在内存里，不写入任何文件（§3.1 表 6）：每次打开仓库都从"全部"开始，
 * 否则用户会误以为提交"丢了"。需要复用时由 #17 保存成筛选方案。
 *
 * <p><b>线程</b>：属性只在 JavaFX 应用线程读写（AGENTS.md「线程」、§2.3.3）。它们是 JavaFX 可观察属性，
 * 修改后会直接触发界面监听器，从其他线程改动等于跨线程操作界面。
 */
public final class FilterState {

    /** 作者邮箱（小写），多选之间是"或"；空集表示全部作者。 */
    private final ObservableSet<String> authorEmails =
            FXCollections.observableSet(new LinkedHashSet<>());
    private final ObjectProperty<DateRange> dateRange = new SimpleObjectProperty<>(DateRange.ALL);
    /** 只有 {@link DateRange#CUSTOM} 时才使用；为 null 表示该端不限。 */
    private final ObjectProperty<LocalDate> startDate = new SimpleObjectProperty<>();
    private final ObjectProperty<LocalDate> endDate = new SimpleObjectProperty<>();
    private final BooleanProperty includeMerges = new SimpleBooleanProperty(false);
    /** 用户输入的关键词；界面负责 300 毫秒的延迟，这里只保存"已生效"的值。 */
    private final StringProperty keyword = new SimpleStringProperty("");

    public FilterState() {
        // 维持 §3.4.4 表 12 的"结束日不早于起始日"：用户把某一端拖过另一端时，另一端跟着走。
        // 不在 criteria() 里悄悄对调，否则界面显示的日期与实际筛选的范围会不一致。
        startDate.addListener((observable, previous, current) -> {
            LocalDate end = endDate.get();
            if (current != null && end != null && current.isAfter(end)) {
                endDate.set(current);
            }
        });
        endDate.addListener((observable, previous, current) -> {
            LocalDate start = startDate.get();
            if (current != null && start != null && current.isBefore(start)) {
                startDate.set(current);
            }
        });
    }

    public ObservableSet<String> authorEmails() {
        return authorEmails;
    }

    public ObjectProperty<DateRange> dateRangeProperty() {
        return dateRange;
    }

    public ObjectProperty<LocalDate> startDateProperty() {
        return startDate;
    }

    public ObjectProperty<LocalDate> endDateProperty() {
        return endDate;
    }

    public BooleanProperty includeMergesProperty() {
        return includeMerges;
    }

    public StringProperty keywordProperty() {
        return keyword;
    }

    /** 恢复为"全部"条件（"重置"按钮与每次打开仓库时调用）。 */
    public void reset() {
        authorEmails.clear();
        dateRange.set(DateRange.ALL);
        startDate.set(null);
        endDate.set(null);
        includeMerges.set(false);
        keyword.set("");
    }

    /**
     * 抓取当前筛选条件的不可变副本，用于传入 P10 保存筛选方案对话框（T16、§2.3.3）。
     */
    public FilterSnapshot snapshot() {
        DateRange currentRange = dateRange.get() == null ? DateRange.ALL : dateRange.get();
        LocalDate from = currentRange == DateRange.CUSTOM ? startDate.get() : null;
        LocalDate to = currentRange == DateRange.CUSTOM ? endDate.get() : null;
        return new FilterSnapshot(
                List.copyOf(authorEmails),
                currentRange.toRangeType(),
                from,
                to,
                keyword.get(),
                includeMerges.get());
    }

    /**
     * 应用一个已保存的筛选方案（§2.2.2 ③、§3.4.4）：
     *
     * <ul>
     *   <li>仅写入当前仓库中存在的作者邮箱，已不存在的作者忽略并作为返回值告知调用方；</li>
     *   <li>相对时间范围只恢复类型，不锁定历史日期，应用与筛选时按当前日期重新计算；</li>
     *   <li>{@link RangeType#CUSTOM} 恢复起止日期。</li>
     * </ul>
     *
     * @param preset                要应用的筛选方案
     * @param availableAuthorEmails 当前仓库汇总出的作者小写邮箱集合
     * @return 方案中已不在当前仓库中的作者邮箱列表（保持方案内顺序）
     */
    public List<String> applyPreset(FilterPreset preset, Set<String> availableAuthorEmails) {
        Objects.requireNonNull(preset, "preset");
        Objects.requireNonNull(availableAuthorEmails, "availableAuthorEmails");

        Set<String> validEmails = new LinkedHashSet<>();
        List<String> missingEmails = new ArrayList<>();
        for (String email : preset.authorEmails()) {
            String normalized = email.toLowerCase(Locale.ROOT);
            if (availableAuthorEmails.contains(normalized)) {
                validEmails.add(normalized);
            } else {
                missingEmails.add(normalized);
            }
        }

        if (!authorEmails.equals(validEmails)) {
            authorEmails.clear();
            authorEmails.addAll(validEmails);
        }
        dateRange.set(DateRange.fromRangeType(preset.rangeType()));
        // 先清空再赋新值，避免上一次的 CUSTOM 日期在切换时触发相互钳制
        startDate.set(null);
        endDate.set(null);
        if (preset.rangeType() == RangeType.CUSTOM) {
            startDate.set(preset.dateFrom());
            endDate.set(preset.dateTo());
        }
        includeMerges.set(preset.includeMerges());
        keyword.set(preset.keyword() == null ? "" : preset.keyword());
        return List.copyOf(missingEmails);
    }

    /**
     * 把作者条件替换成这一位（右键"只看该作者的提交"与 P4 下钻 T11）：其他条件保持不变（§2.2.2 ⑤、§2.3.1 T11）。
     */
    public void onlyAuthor(String email) {
        Objects.requireNonNull(email, "email");
        String normalized = email.toLowerCase(Locale.ROOT);
        if (authorEmails.size() == 1 && authorEmails.contains(normalized)) {
            return;
        }
        authorEmails.clear();
        authorEmails.add(normalized);
    }

    /**
     * 按给定的"今天"把界面上的条件换算成可判断的条件。
     *
     * @param today 相对时间范围的基准日，由调用方注入，测试可以固定
     */
    public FilterCriteria criteria(LocalDate today) {
        Objects.requireNonNull(today, "today");
        Set<String> emails = Set.copyOf(authorEmails);
        DateRange range = dateRange.get();
        if (range == DateRange.CUSTOM) {
            // 结束日不早于起始日由构造时的监听器保证，这里直接取用
            return new FilterCriteria(emails, startDate.get(), endDate.get(), includeMerges.get(), keyword.get());
        }
        return new FilterCriteria(emails, range.start(today), range.end(today), includeMerges.get(), keyword.get());
    }

    /**
     * 是否处于"全部条件"：所有条件都是默认值，**并且**时间范围就是"全部"。
     *
     * <p>不能直接用 {@link FilterCriteria#isAll()}：「自定义」但两端都没填时换算出来的条件与
     * {@link FilterCriteria#all()} 完全相同，可界面上的下拉框明明停在"自定义"。若拿它决定
     * "重置"按钮是否禁用，用户切到"自定义"后按钮仍是灰的，没法一键退回"全部"（#35）。
     *
     * @param today 相对时间范围的基准日，由调用方注入
     */
    public boolean isDefault(LocalDate today) {
        return dateRange.get() == DateRange.ALL && criteria(today).isAll();
    }

    /**
     * 条件变化时自动重算的绑定。{@code today} 每次求值都会调用一次，
     * 所以相对范围在条件变化的那一刻才换算，符合"应用时以当天为基准"的要求。
     *
     * <p>会话换了（打开新仓库、F5 刷新）但条件没变时，绑定不会自己失效；这种情况由调用方
     * 直接 {@code criteria.invalidate()}，比再塞一个从不读取的依赖更直白（#35）。
     */
    public ObjectBinding<FilterCriteria> criteriaBinding(Supplier<LocalDate> today) {
        Objects.requireNonNull(today, "today");
        return Bindings.createObjectBinding(() -> criteria(today.get()), dependencies());
    }

    /** 影响筛选结果的全部可观察属性，供界面与绑定监听。 */
    public Observable[] dependencies() {
        return new Observable[] {authorEmails, dateRange, startDate, endDate, includeMerges, keyword};
    }
}
