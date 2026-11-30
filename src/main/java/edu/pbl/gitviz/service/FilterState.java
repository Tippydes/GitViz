package edu.pbl.gitviz.service;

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
import java.util.LinkedHashSet;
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
 * <p>属性可以在任意线程读写，但界面只应在 JavaFX 应用线程操作它。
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
     * 把作者条件替换成这一位（右键"只看该作者的提交"）：其他条件保持不变（§2.2.2 ⑤）。
     */
    public void onlyAuthor(String email) {
        Objects.requireNonNull(email, "email");
        authorEmails.clear();
        authorEmails.add(email.toLowerCase(Locale.ROOT));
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
            LocalDate start = startDate.get();
            LocalDate end = endDate.get();
            // 用户可能先改结束日再改起始日，中途出现 start > end：按用户意图把两端对调，
            // 而不是返回"一条都没有"，否则输入过程中列表会莫名其妙地空掉
            if (start != null && end != null && start.isAfter(end)) {
                LocalDate swap = start;
                start = end;
                end = swap;
            }
            return new FilterCriteria(emails, start, end, includeMerges.get(), keyword.get());
        }
        return new FilterCriteria(emails, range.start(today), range.end(today), includeMerges.get(), keyword.get());
    }

    /**
     * 条件变化时自动重算的绑定。{@code today} 每次求值都会调用一次，
     * 所以相对范围在条件变化的那一刻才换算，符合"应用时以当天为基准"的要求。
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
