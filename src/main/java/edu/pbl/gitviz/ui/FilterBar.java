package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.service.Authors;
import edu.pbl.gitviz.service.DateRange;
import edu.pbl.gitviz.service.FilterState;
import javafx.animation.PauseTransition;
import javafx.beans.binding.Bindings;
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
            return text == null || text.isBlank() ? null : LocalDate.parse(text.strip());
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
            // 只能从日历里选：手输 "2026/1/1" 之类的格式各系统不同，解析失败会抛异常
            picker.setEditable(false);
            picker.setPrefWidth(130);
        }
        startPicker.setPromptText("起始日期");
        endPicker.setPromptText("结束日期");
        startPicker.valueProperty().addListener((observable, previous, current) -> {
            if (!syncing && state.dateRangeProperty().get() == DateRange.CUSTOM) {
                state.startDateProperty().set(current);
            }
        });
        endPicker.valueProperty().addListener((observable, previous, current) -> {
            if (!syncing && state.dateRangeProperty().get() == DateRange.CUSTOM) {
                state.endDateProperty().set(current);
            }
        });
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
        resetButton.setOnAction(event -> state.reset());
        resetButton.disableProperty().bind(Bindings.createBooleanBinding(
                () -> state.criteria(today.get()).isAll(), state.dependencies()));
        return resetButton;
    }

    private void listenToState() {
        state.dateRangeProperty().addListener((observable, previous, current) -> syncControls(() -> {
            rangeBox.setValue(current);
            updateDatePickers();
        }));
        state.startDateProperty().addListener((observable, previous, current) -> syncControls(() -> {
            if (state.dateRangeProperty().get() == DateRange.CUSTOM) {
                startPicker.setValue(current);
            }
        }));
        state.endDateProperty().addListener((observable, previous, current) -> syncControls(() -> {
            if (state.dateRangeProperty().get() == DateRange.CUSTOM) {
                endPicker.setValue(current);
            }
        }));
        state.includeMergesProperty().addListener((observable, previous, current) ->
                syncControls(() -> mergesBox.setSelected(current)));
        state.keywordProperty().addListener((observable, previous, current) -> syncControls(() -> {
            if (!keywordField.getText().strip().equals(current)) {
                keywordField.setText(current);
            }
        }));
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
