package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.service.Authors;
import edu.pbl.gitviz.service.DateRange;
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

    private static final StringConverter<LocalDate> ISO_DATE = new StringConverter<>() {
        @Override
        public String toString(LocalDate date) {
            return date == null ? "" : date.toString();
        }

        @Override
        public LocalDate fromString(String text) {
            if (text == null || text.isBlank()) {
                return null;
            }
            try {
                return LocalDate.parse(text.strip());
            } catch (DateTimeParseException malformed) {
                // 手输的格式不认识时按"没有填"处理：DatePicker 会把输入框恢复成原来的日期
                return null;
            }
        }
    };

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
            picker.setConverter(ISO_DATE);
            picker.setPrefWidth(130);
        }
        startPicker.setPromptText("起始日期");
        endPicker.setPromptText("结束日期");
        bindDatePicker(startPicker, state.startDateProperty());
        bindDatePicker(endPicker, state.endDateProperty());
    }

    /**
     * 起止日期框与状态里的日期双向对齐（§2.2.2 ③：只有"自定义"时用户才能改）。
     * 两个日期框的规则完全一样，抽出来免得改一处忘另一处。
     */
    private void bindDatePicker(DatePicker picker, ObjectProperty<LocalDate> property) {
        picker.valueProperty().addListener((observable, previous, current) -> {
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
        resetButton.setOnAction(event -> {
            // 先丢掉还没生效的输入：否则 300 毫秒后它会把旧文字回写到刚重置的状态里
            discardPendingKeyword();
            state.reset();
        });
        // 输入框里已打字但还没生效时也要可点，否则前 300 毫秒内"重置"是灰的
        resetButton.disableProperty().bind(Bindings.createBooleanBinding(
                () -> state.criteria(today.get()).isAll() && keywordField.getText().strip().isEmpty(),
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
     */
    private void updateDatePickers() {
        DateRange range = state.dateRangeProperty().get();
        boolean custom = range == DateRange.CUSTOM;
        syncControls(() -> {
            // 只有"自定义"时用户才能改；其他范围只读地显示换算后的日期
            startPicker.setEditable(custom);
            endPicker.setEditable(custom);
            startPicker.setDisable(!custom);
            endPicker.setDisable(!custom);
            if (custom) {
                startPicker.setValue(state.startDateProperty().get());
                endPicker.setValue(state.endDateProperty().get());
            } else {
                startPicker.setValue(range.start(today.get()));
                endPicker.setValue(range.end(today.get()));
            }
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
}
