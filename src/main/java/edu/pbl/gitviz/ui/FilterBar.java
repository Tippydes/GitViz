package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.service.Authors;
import edu.pbl.gitviz.service.DateRange;
import edu.pbl.gitviz.service.FilterCriteria;
import edu.pbl.gitviz.service.FilterState;
import javafx.animation.PauseTransition;
import javafx.beans.Observable;
import javafx.beans.binding.Bindings;
import javafx.beans.property.ObjectProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.util.Duration;
import javafx.util.StringConverter;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * P3 的筛选栏（§2.2.2 ③）：作者（多选）、时间范围、起止日期、"包含合并提交"、关键词与"重置"。
 *
 * <p>本类只负责把控件与 {@link FilterState} 双向对齐，筛选规则全部在服务层
 * （{@link edu.pbl.gitviz.service.CommitFilter}），界面不做判断，P4 之后复用同一个状态也不会出现两套规则。
 *
 * <p>关键词输入后延迟 300 毫秒生效，避免每敲一个字就重排一次列表；其余条件修改后立即生效。
 */
public final class FilterBar extends HBox {

    /** 关键词的防抖时间（§2.2.2 ③）。 */
    static final Duration KEYWORD_DELAY = Duration.millis(300);

    private final FilterState state;
    private final Supplier<LocalDate> today;
    private final MenuButton authorsButton = new MenuButton();
    private final Label dateSeparator = new Label("~");
    private final ComboBox<DateRange> rangeBox = new ComboBox<>();
    private final DatePicker startPicker = new DatePicker();
    private final DatePicker endPicker = new DatePicker();
    private final CheckBox mergesBox = new CheckBox("包含合并提交");
    private final TextField keywordField = new TextField();
    private final PauseTransition keywordDelay = new PauseTransition(KEYWORD_DELAY);

    private List<Authors.Summary> authors = List.of();
    /** 程序化修改控件时置位，避免把"同步"误当成"用户操作"再写回状态。 */
    private boolean syncing;

    public FilterBar(FilterState state, Supplier<LocalDate> today) {
        this.state = Objects.requireNonNull(state, "state");
        this.today = Objects.requireNonNull(today, "today");
        getStyleClass().add("filter-bar");
        setSpacing(10);
        setAlignment(Pos.CENTER_LEFT);
        setPadding(new Insets(10, 12, 10, 12));

        configureAuthors();
        configureDateRange();
        configureKeyword();
        Button resetButton = createResetButton();

        HBox.setHgrow(keywordField, Priority.ALWAYS);
        getChildren().addAll(authorsButton, rangeBox, startPicker, dateSeparator, endPicker, mergesBox,
                keywordField, resetButton);

        listenToState();
        // 状态可能在界面创建之前就有值（例如复用筛选栏或从"重置"恢复），先整体对齐一次
        syncFromState();
        updateAuthorsButtonText();
    }

    /** 打开仓库后传入作者列表：每位作者后面显示其提交数（§2.2.2 ③）。 */
    public void setAuthors(List<Authors.Summary> authors) {
        this.authors = List.copyOf(authors);
        authorsButton.getItems().clear();
        for (Authors.Summary author : this.authors) {
            CheckMenuItem item = new CheckMenuItem(author.displayName() + "（" + author.commitCount() + "）");
            // 作者名或回退邮箱里的下划线会被当成助记符吞掉（zhang_san 显示成 zhangsan）
            item.setMnemonicParsing(false);
            item.setSelected(state.authorEmails().contains(author.email()));
            item.setOnAction(event -> {
                if (item.isSelected()) {
                    state.authorEmails().add(author.email());
                } else {
                    state.authorEmails().remove(author.email());
                }
            });
            authorsButton.getItems().add(item);
        }
        if (this.authors.isEmpty()) {
            MenuItem none = new MenuItem("（没有作者）");
            none.setDisable(true);
            authorsButton.getItems().add(none);
        }
        updateAuthorsButtonText();
    }

    /** Ctrl+F：把光标移到关键词框（§2.2.2 ③）。 */
    public void focusKeyword() {
        keywordField.requestFocus();
        keywordField.selectAll();
    }

    private void configureAuthors() {
        authorsButton.setTooltip(new Tooltip("按作者筛选，可多选；不选表示全部作者"));
        authorsButton.setPrefWidth(180);
        authorsButton.getStyleClass().add("author-filter");
        // 按钮文字里可能带下划线（作者名或回退邮箱），不能当助记符解析
        authorsButton.setMnemonicParsing(false);
    }

    private void configureDateRange() {
        rangeBox.getItems().setAll(DateRange.values());
        rangeBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(DateRange range) {
                return range == null ? "" : range.label();
            }

            @Override
            public DateRange fromString(String text) {
                return null;
            }
        });
        rangeBox.setPrefWidth(110);
        rangeBox.valueProperty().addListener((observable, previous, current) -> {
            if (syncing || current == null) {
                return;
            }
            state.dateRangeProperty().set(current);
            updateDatePickers();
        });

        for (DatePicker picker : List.of(startPicker, endPicker)) {
            picker.setPrefWidth(140);
        }
        startPicker.setPromptText("起始 yyyy-MM-dd");
        endPicker.setPromptText("结束 yyyy-MM-dd");
        bindDatePicker(startPicker, state.startDateProperty());
        bindDatePicker(endPicker, state.endDateProperty());
    }

    /**
     * 起止日期框与状态里的日期双向对齐（§2.2.2 ③：只有"自定义"时用户才能改）。
     * 两个日期框的规则完全一样，抽出来免得改一处忘另一处。
     */
    private void bindDatePicker(DatePicker picker, ObjectProperty<LocalDate> property) {
        DateConverter converter = new DateConverter(picker);
        picker.setConverter(converter);
        // DatePicker 自己不管格式错误：失焦时把非法文本退回当前值，别让脏文本留在框里
        picker.getEditor().focusedProperty().addListener((observable, wasFocused, focused) -> {
            if (!focused) {
                converter.revertIfInvalid();
            }
        });
        picker.valueProperty().addListener((observable, previous, current) -> {
            // 从日历弹窗点选日期走的是 setValue(...)，不经过 fromString(...)：
            // 这里顺手清掉红框与提示，否则要等到失焦 revertIfInvalid() 才消失（#35）
            converter.clearInvalid();
            if (!syncing && state.dateRangeProperty().get() == DateRange.CUSTOM) {
                property.set(current);
            }
        });
        property.addListener((observable, previous, current) -> syncControls(() -> {
            if (state.dateRangeProperty().get() == DateRange.CUSTOM) {
                picker.setValue(current);
            }
        }));
    }

    private void configureKeyword() {
        keywordField.setPromptText("搜索提交说明或 4 位以上哈希前缀（Ctrl+F）");
        keywordField.setPrefWidth(260);
        keywordField.textProperty().addListener((observable, previous, current) -> {
            if (!syncing) {
                keywordDelay.playFromStart();
            }
        });
        // 延迟结束才把关键词写进状态：中间每敲一个字都不会触发重新筛选
        keywordDelay.setOnFinished(event -> state.keywordProperty().set(keywordField.getText().strip()));
        // 回车表示"就是现在"，不必再等 300 毫秒
        keywordField.setOnAction(event -> {
            keywordDelay.stop();
            state.keywordProperty().set(keywordField.getText().strip());
        });
    }

    private Button createResetButton() {
        Button resetButton = new Button("重置");
        resetButton.setTooltip(new Tooltip("恢复为全部条件"));
        resetButton.setOnAction(event -> resetFilters());
        // 两个"看起来没筛"但用户确实动过的情况也要可点：
        // 1. 关键词已打字但还在 300 毫秒防抖里（前 300 毫秒内按钮不能是灰的）；
        // 2. 时间范围切到了"自定义"但两端都空——条件与"全部"相同，仍要能一键退回"全部"（#35）
        resetButton.disableProperty().bind(Bindings.createBooleanBinding(
                () -> state.isDefault(today.get()) && keywordField.getText().strip().isEmpty(),
                stateDependenciesWithKeywordField()));
        return resetButton;
    }

    /** 状态的全部可观察属性，再加上关键词输入框里的文字（未生效的输入也算"有改动"）。 */
    private Observable[] stateDependenciesWithKeywordField() {
        Observable[] stateDependencies = state.dependencies();
        Observable[] dependencies = Arrays.copyOf(stateDependencies, stateDependencies.length + 1);
        dependencies[stateDependencies.length] = keywordField.textProperty();
        return dependencies;
    }

    /**
     * 丢弃还没生效的关键词输入：停掉防抖计时器，把输入框恢复成状态里的值。
     * 重置、打开新仓库、离开工作区时调用，避免计时器到期后把旧文字写进新状态。
     */
    void discardPendingKeyword() {
        keywordDelay.stop();
        syncControls(() -> keywordField.setText(state.keywordProperty().get()));
    }

    /**
     * 恢复成"全部条件"。必须先丢掉还没生效的关键词输入：当状态里的关键词本来就是空串时，
     * {@code state.reset()} 里的 {@code keyword.set("")} 不会触发属性变化，计时器也就不会停，
     * 300 毫秒后待生效的文字会把刚重置的列表再筛一次（空结果里的"重置筛选"链接尤其明显）。
     */
    void resetFilters() {
        discardPendingKeyword();
        state.reset();
    }

    /** 重新换算只读日期（跨天后按 F5 刷新时调用，§2.2.2 ③）。 */
    void refreshDates() {
        updateDatePickers();
    }

    private void listenToState() {
        state.dateRangeProperty().addListener((observable, previous, current) -> syncControls(() -> {
            rangeBox.setValue(current);
            updateDatePickers();
        }));
        state.includeMergesProperty().addListener((observable, previous, current) ->
                syncControls(() -> mergesBox.setSelected(current)));
        state.keywordProperty().addListener((observable, previous, current) -> {
            // 状态被重置或被别处改动：挂起的输入不再有意义，别让它稍后覆盖回去
            keywordDelay.stop();
            syncControls(() -> {
                if (!keywordField.getText().strip().equals(current)) {
                    keywordField.setText(current);
                }
            });
        });
        state.authorEmails().addListener((javafx.collections.SetChangeListener<String>) change -> {
            updateAuthorsButtonText();
            if (!authors.isEmpty()) {
                updateAuthorSelection();
            }
        });
        mergesBox.selectedProperty().addListener((observable, previous, current) -> {
            if (!syncing) {
                state.includeMergesProperty().set(current);
            }
        });
    }

    /**
     * 时间范围不是"自定义"时，起止日期只读地显示换算后的日期（如"近 30 天"显示 2026-10-03 ~ 2026-11-02）。
     *
     * <p>换算只做一次：{@link FilterState#criteria} 里已经有"自定义取用户填的值、相对范围按今天换算"
     * 的分支，这里直接用它算出的起止，免得两处各写一套、日后改规则漏掉一边（#35）。
     */
    private void updateDatePickers() {
        boolean custom = state.dateRangeProperty().get() == DateRange.CUSTOM;
        FilterCriteria current = state.criteria(today.get());
        syncControls(() -> {
            // 只有"自定义"时用户才能改；其他范围只读地显示换算后的日期
            startPicker.setEditable(custom);
            endPicker.setEditable(custom);
            startPicker.setDisable(!custom);
            endPicker.setDisable(!custom);
            startPicker.setValue(current.from());
            endPicker.setValue(current.to());
        });
    }

    /** 把 {@link FilterState} 的当前值整体写回控件。 */
    private void syncFromState() {
        syncControls(() -> {
            rangeBox.setValue(state.dateRangeProperty().get());
            mergesBox.setSelected(state.includeMergesProperty().get());
            keywordField.setText(state.keywordProperty().get());
        });
        updateDatePickers();
    }

    private void updateAuthorSelection() {
        List<MenuItem> items = authorsButton.getItems();
        for (int i = 0; i < authors.size() && i < items.size(); i++) {
            if (items.get(i) instanceof CheckMenuItem item) {
                item.setSelected(state.authorEmails().contains(authors.get(i).email()));
            }
        }
    }

    private void updateAuthorsButtonText() {
        int selected = state.authorEmails().size();
        if (selected == 0) {
            authorsButton.setText("作者：全部");
        } else if (selected == 1) {
            String email = state.authorEmails().iterator().next();
            String name = authors.stream()
                    .filter(author -> author.email().equals(email))
                    .map(Authors.Summary::displayName)
                    .findFirst()
                    .orElse(email);
            authorsButton.setText("作者：" + name);
        } else {
            authorsButton.setText("作者：" + selected + " 位");
        }
    }

    private void syncControls(Runnable change) {
        syncing = true;
        try {
            change.run();
        } finally {
            syncing = false;
        }
    }

    /**
     * 日期框的转换器：空白表示"不限"，无法解析的输入保留原值并标红。
     *
     * <p>这里有两个陷阱，都由 {@code DatePicker.commitValue()} 的实现决定：它把
     * {@code converter.fromString(text)} 的结果直接 {@code setValue(...)}，既没有 try/catch，
     * 也不会在失败时 {@code cancelEdit()}。所以格式错误不能返回 null（筛选范围会被悄悄扩大），
     * 也不能抛 {@link DateTimeParseException}（会变成 FX 线程上的未捕获异常）。保留原值，
     * 再用 {@code date-invalid} 样式和提示文字告诉用户格式不对，是唯一既不扩大范围又不崩的做法。
     */
    private static final class DateConverter extends StringConverter<LocalDate> {

        private final DatePicker picker;
        private boolean invalid;

        DateConverter(DatePicker picker) {
            this.picker = picker;
        }

        @Override
        public String toString(LocalDate date) {
            return date == null ? "" : date.toString();
        }

        @Override
        public LocalDate fromString(String text) {
            if (text == null || text.isBlank()) {
                mark(false);
                return null;
            }
            try {
                LocalDate parsed = LocalDate.parse(text.strip());
                mark(false);
                return parsed;
            } catch (DateTimeParseException malformed) {
                // 手输的不是合法日期：保留原值，绝不能当成"清空"
                mark(true);
                return picker.getValue();
            }
        }

        /** 失焦时如果还是非法文本，把输入框退回当前值，别让脏文本挂在框里。 */
        void revertIfInvalid() {
            if (!invalid) {
                return;
            }
            mark(false);
            picker.getEditor().setText(toString(picker.getValue()));
        }

        /** 值被换掉（例如从日历弹窗里选了日期）时立即清掉非法标记与提示。 */
        void clearInvalid() {
            if (invalid) {
                mark(false);
            }
        }

        private void mark(boolean bad) {
            invalid = bad;
            if (bad) {
                if (!picker.getStyleClass().contains("date-invalid")) {
                    picker.getStyleClass().add("date-invalid");
                }
                picker.setTooltip(new Tooltip("日期格式应为 yyyy-MM-dd，例如 2026-11-01"));
            } else {
                picker.getStyleClass().remove("date-invalid");
                picker.setTooltip(null);
            }
        }
    }
}
