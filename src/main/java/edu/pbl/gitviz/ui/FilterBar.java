package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.FilterPreset;
import edu.pbl.gitviz.service.Authors;
import edu.pbl.gitviz.service.DateRange;
import edu.pbl.gitviz.service.FilterCriteria;
import edu.pbl.gitviz.service.FilterState;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.InvalidationListener;
import javafx.beans.Observable;
import javafx.beans.binding.Bindings;
import javafx.beans.property.ObjectProperty;
import javafx.event.Event;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import javafx.util.StringConverter;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * P3 的筛选栏（§2.2.2 ③）：作者（多选）、时间范围、起止日期、"包含合并提交"、关键词、"重置"、
 * 筛选方案下拉框与"保存方案…"按钮。
 *
 * <p>本类只负责把控件与 {@link FilterState} 双向对齐，筛选规则全部在服务层
 * （{@link edu.pbl.gitviz.service.CommitFilter}），界面不做判断，P4 复用同一个状态也不会出现两套规则。
 *
 * <p>关键词输入后延迟 300 毫秒生效，避免每敲一个字就重排一次列表；其余条件修改后立即生效。
 */
public final class FilterBar extends VBox {

    /** 关键词的防抖时间（§2.2.2 ③）。 */
    static final Duration KEYWORD_DELAY = Duration.millis(300);

    private final FilterState state;
    private final Supplier<LocalDate> today;
    private final Runnable onSavePreset;
    private final Consumer<FilterPreset> onApplyPreset;
    private final Consumer<FilterPreset> onDeletePreset;

    private final MenuButton authorsButton = new MenuButton();
    private final Label dateSeparator = new Label("~");
    private final ComboBox<DateRange> rangeBox = new ComboBox<>();
    private final DatePicker startPicker = new DatePicker();
    private final DatePicker endPicker = new DatePicker();
    private final CheckBox mergesBox = new CheckBox("包含合并提交");
    private final TextField keywordField = new TextField();
    private final PauseTransition keywordDelay = new PauseTransition(KEYWORD_DELAY);

    private final PresetDropdownState presetState = new PresetDropdownState();
    private final ComboBox<FilterPreset> presetBox = new ComboBox<>();
    private final ListCell<FilterPreset> presetButtonCell = createButtonCell();
    private final Button savePresetButton = new Button("保存方案…");

    private List<Authors.Summary> authors = List.of();
    /** 程序化修改控件时置位，避免把"同步"误当成"用户操作"再写回状态。 */
    private boolean syncing;
    /** 程序化切换方案下拉框时置位，避免重复触发应用逻辑。 */
    private boolean syncingPresets;
    /** 正在应用方案或整体重置：期间对 {@link FilterState} 的修改不记为"（已修改）"。 */
    private boolean applyingPreset;

    public FilterBar(FilterState state, Supplier<LocalDate> today,
                     Runnable onSavePreset, Consumer<FilterPreset> onApplyPreset,
                     Consumer<FilterPreset> onDeletePreset) {
        this.state = Objects.requireNonNull(state, "state");
        this.today = Objects.requireNonNull(today, "today");
        this.onSavePreset = Objects.requireNonNull(onSavePreset, "onSavePreset");
        this.onApplyPreset = Objects.requireNonNull(onApplyPreset, "onApplyPreset");
        this.onDeletePreset = Objects.requireNonNull(onDeletePreset, "onDeletePreset");

        // 间距与内边距交给 gitviz.css 的 .gv-filter-bar（§4.2 的 4px 档位只在样式表里维护）
        getStyleClass().add("gv-filter-bar");

        configureAuthors();
        configureDateRange();
        configureKeyword();
        Button resetButton = createResetButton();
        configurePresets();

        Label authorLabel = filterLabel("作者");
        Label timeLabel = filterLabel("时间");
        HBox row1 = new HBox(8, authorLabel, authorsButton, timeLabel, rangeBox,
                startPicker, dateSeparator, endPicker, mergesBox);
        row1.setAlignment(Pos.CENTER_LEFT);

        Label keywordLabel = filterLabel("关键词");
        Label presetLabel = filterLabel("筛选方案");
        Region row2Spacer = new Region();
        row2Spacer.setMinWidth(12);
        HBox.setHgrow(keywordField, Priority.ALWAYS);
        HBox.setHgrow(row2Spacer, Priority.SOMETIMES);
        HBox row2 = new HBox(8, keywordLabel, keywordField, resetButton,
                row2Spacer, presetLabel, presetBox, savePresetButton);
        row2.setAlignment(Pos.CENTER_LEFT);

        getChildren().addAll(row1, row2);

        listenToState();
        // 状态可能在界面创建之前就有值（例如复用筛选栏或从"重置"恢复），先整体对齐一次
        syncFromState();
        updateAuthorsButtonText();
        refreshPresetButtonCellText();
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

    /** 刷新筛选方案下拉列表与默认方案 ★ 标记；若当前激活方案仍在列表中则保持选中状态。 */
    public void setPresets(List<FilterPreset> presets, String defaultPresetId) {
        Objects.requireNonNull(presets, "presets");
        updatePresetDropdown(presets, defaultPresetId, null);
    }

    /** 程序化应用一个方案（如打开仓库时自动应用默认方案 T03）：写入状态但不标记"（已修改）"。 */
    public void applyPreset(FilterPreset preset) {
        applySelectedPreset(preset);
    }

    /** P10 保存或覆盖成功后，直接选中新方案并清除"（已修改）"标记（T17）。 */
    public void selectSavedPreset(FilterPreset preset, List<FilterPreset> allPresets, String defaultPresetId) {
        Objects.requireNonNull(preset, "preset");
        Objects.requireNonNull(allPresets, "allPresets");
        updatePresetDropdown(allPresets, defaultPresetId, preset);
    }

    private void updatePresetDropdown(List<FilterPreset> presets, String defaultPresetId,
                                      FilterPreset explicitSelection) {
        syncingPresets = true;
        try {
            if (explicitSelection != null) {
                presetState.selectPreset(explicitSelection);
                presetState.setDefaultPresetId(defaultPresetId);
            } else {
                presetState.syncPresets(presets, defaultPresetId);
            }
            presetBox.getItems().setAll(presets);
            presetBox.setValue(presetState.activePreset());
            presetBox.setDisable(presets.isEmpty());
        } finally {
            syncingPresets = false;
        }
        refreshPresetButtonCellText();
    }

    /** 清空方案选中态，回到"(未选择)"。 */
    public void clearPresetSelection() {
        syncingPresets = true;
        try {
            presetState.clearSelection();
            presetBox.getSelectionModel().clearSelection();
            presetBox.setValue(null);
        } finally {
            syncingPresets = false;
        }
        refreshPresetButtonCellText();
    }

    /** 当前激活的方案（可能处于已修改态），无方案选中时为 null。 */
    public FilterPreset activePreset() {
        return presetState.activePreset();
    }

    /** Ctrl+F：把光标移到关键词框（§2.2.2 ③）。 */
    public void focusKeyword() {
        keywordField.requestFocus();
        keywordField.selectAll();
    }

    private static Label filterLabel(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("gv-filter-label");
        return label;
    }

    private void configureAuthors() {
        authorsButton.setTooltip(new Tooltip("按作者筛选，可多选；不选表示全部作者"));
        authorsButton.setPrefWidth(180);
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
        keywordField.setPrefWidth(240);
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
        resetButton.getStyleClass().add("gv-subtle-button");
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

    private void configurePresets() {
        presetBox.setPrefWidth(190);
        presetBox.setTooltip(UiSupport.tooltip("选择并应用已保存的筛选方案；默认方案标有 ★，每项右侧 × 可删除"));
        presetBox.setButtonCell(presetButtonCell);
        presetBox.setCellFactory(listView -> new PresetListCell());
        presetBox.setDisable(true);
        presetBox.valueProperty().addListener((observable, previous, current) -> {
            if (syncingPresets || current == null) {
                return;
            }
            applySelectedPreset(current);
        });
        // 在"方案A（已修改）"状态下展开下拉框并用键盘 Enter 再次确认同一项时，value 不变也要重新应用
        presetBox.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ENTER && presetBox.isShowing()) {
                FilterPreset selected = presetBox.getValue();
                if (selected != null && selected.equals(presetState.activePreset()) && presetState.isModified()) {
                    applySelectedPreset(selected);
                    presetBox.hide();
                    event.consume();
                }
            }
        });

        savePresetButton.setTooltip(UiSupport.tooltip("将当前筛选条件保存为筛选方案（条件为\"全部\"时不可用）"));
        savePresetButton.setOnAction(event -> onSavePreset.run());
        // 维持关键词 300 ms 防抖：从"全部"状态输入关键词未满 300 ms 时，FilterState 仍为全部，按钮保持禁用
        savePresetButton.disableProperty().bind(Bindings.createBooleanBinding(
                () -> state.isDefault(today.get()),
                state.dependencies()));
    }

    private ListCell<FilterPreset> createButtonCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(FilterPreset item, boolean empty) {
                super.updateItem(item, empty);
                refreshPresetButtonCellText();
            }
        };
    }

    private void applySelectedPreset(FilterPreset preset) {
        if (preset == null) {
            return;
        }
        // 必须先丢弃挂起的 300ms 关键词防抖：若原状态关键词本就是 ""，state.keyword 不会触发变化监听，
        // 不停掉的话 300ms 后旧输入会写进状态并把新应用的方案标成"（已修改）"
        discardPendingKeyword();
        applyingPreset = true;
        try {
            presetState.selectPreset(preset);
            syncingPresets = true;
            try {
                presetBox.setValue(preset);
            } finally {
                syncingPresets = false;
            }
            onApplyPreset.accept(preset);
        } finally {
            applyingPreset = false;
        }
        refreshPresetButtonCellText();
    }

    private void refreshPresetButtonCellText() {
        presetButtonCell.setText(presetState.buttonText());
        presetButtonCell.getStyleClass().remove("muted");
        boolean active = presetState.activePreset() != null;
        presetBox.getStyleClass().remove("is-active");
        if (active) {
            presetBox.getStyleClass().add("is-active");
        } else {
            presetButtonCell.getStyleClass().add("muted");
        }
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
        applyingPreset = true;
        try {
            clearPresetSelection();
            state.reset();
        } finally {
            applyingPreset = false;
        }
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

        InvalidationListener markModifiedListener = observable -> {
            if (!applyingPreset) {
                presetState.markModifiedIfActive();
                refreshPresetButtonCellText();
            }
        };
        for (Observable dependency : state.dependencies()) {
            dependency.addListener(markModifiedListener);
        }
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

    /** 下拉列表中的每一项：方案名称（默认加 ★）与右侧删除按钮，点击已选中的"（已修改）"项也能重新应用。 */
    private final class PresetListCell extends ListCell<FilterPreset> {

        private final Label nameLabel = new Label();
        private final Button deleteButton = new Button("×");
        private final HBox row = new HBox(8, nameLabel, deleteButton);

        PresetListCell() {
            nameLabel.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(nameLabel, Priority.ALWAYS);
            deleteButton.getStyleClass().add("gv-preset-delete");
            deleteButton.setTooltip(UiSupport.tooltip("删除此筛选方案"));
            deleteButton.setFocusTraversable(false);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add("gv-preset-row");

            // 拦截鼠标事件，防止点删除按钮时连带选中或应用该方案
            deleteButton.addEventFilter(MouseEvent.MOUSE_PRESSED, Event::consume);
            deleteButton.addEventFilter(MouseEvent.MOUSE_CLICKED, Event::consume);
            deleteButton.addEventFilter(MouseEvent.MOUSE_RELEASED, event -> {
                event.consume();
                FilterPreset item = getItem();
                if (item != null) {
                    presetBox.hide();
                    Platform.runLater(() -> onDeletePreset.accept(item));
                }
            });

            // 处于"方案A（已修改）"时再次点击"方案A"：valueProperty 不变，需在这里显式重新应用
            addEventHandler(MouseEvent.MOUSE_CLICKED, event -> {
                if (event.getButton() == MouseButton.PRIMARY && !isEmpty() && getItem() != null) {
                    FilterPreset clicked = getItem();
                    if (clicked.equals(presetState.activePreset()) && presetState.isModified()) {
                        applySelectedPreset(clicked);
                    }
                }
            });
        }

        @Override
        protected void updateItem(FilterPreset preset, boolean empty) {
            super.updateItem(preset, empty);
            if (empty || preset == null) {
                setText(null);
                setGraphic(null);
            } else {
                setText(null);
                nameLabel.setText(presetState.itemText(preset));
                setGraphic(row);
            }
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
