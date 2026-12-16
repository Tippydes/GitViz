package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.service.DateRange;
import edu.pbl.gitviz.service.StatsService;
import edu.pbl.gitviz.service.TimeDisplay;
import edu.pbl.gitviz.service.TimeGranularity;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.ObjectBinding;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.chart.BarChart;
import javafx.scene.chart.CategoryAxis;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.Toggle;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import javafx.util.StringConverter;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongFunction;

/**
 * P4 贡献统计页（§2.2.3 ①～⑦）：统计范围、4 张概览卡片、作者提交次数柱状图、
 * 提交时间分布折线图、作者增删行堆叠条形图、作者明细表与口径说明。
 *
 * <p>与 P3 共用同一份 {@link edu.pbl.gitviz.service.FilterState} 和筛选结果；
 * 窗口宽度不足时，概览卡片与图表网格自动转为竖向排列，不出现水平滚动条（§2.1、#11、#12）。
 */
public final class StatsView extends ScrollPane {

    private static final double STACKED_LABEL_RESERVE = 72;
    private static final StringConverter<Number> BLANK_TICK_FORMATTER = integerTickFormatter(index -> "");

    private static final String MAILMAP_HELP_TEXT =
            "作者按转为小写的邮箱识别，显示名取该邮箱最近一次提交使用的名字。\n\n"
                    + "如果同一位成员先后用过不同的邮箱提交，且仓库根目录下没有配置 .mailmap 映射文件，"
                    + "程序会按邮箱将它们统计为多位作者。可在仓库根目录添加 .mailmap 文件来合并同一人的多个邮箱。";

    private static final String DISCLAIMER_TEXT =
            "注：统计结果仅描述仓库的提交历史，不代表个人工作量或代码质量；"
                    + "合并提交不计入增删行与变更文件数，避免重复统计。";

    private final Runnable onResetFilters;
    private final Runnable onEditFilters;
    private final Consumer<String> onSelectAuthor;

    // ① 统计范围
    private final Label scopeLabel = new Label();

    // ② 概览卡片
    private final GridPane cardsGrid = new GridPane();
    private final List<VBox> overviewCards = new ArrayList<>(4);
    private final Label totalCommitsValue = new Label("0");
    private final Label totalCommitsSub = new Label();
    private final Label authorsValue = new Label("0 人");
    private final Label spanValue = new Label("0 天 / 0 天");
    private final Label spanSub = new Label();
    private final Label additionsValue = new Label("+0");
    private final Label deletionsValue = new Label("−0");
    private final Label filesChangedSub = new Label();
    private final Tooltip changesCardTooltip = new Tooltip(
            "合并提交相对第一父提交的差异包含被合并分支已有改动，因此不计入代码增删行与变更文件数");

    // ③ 作者柱状图
    private final Label barSubtitle = new Label("柱状图 · 前 10 名");
    private final CategoryAxis barXAxis = new CategoryAxis();
    private final NumberAxis barYAxis = new NumberAxis();
    private final BarChart<String, Number> barChart = new BarChart<>(barXAxis, barYAxis);

    // ④ 时间分布折线图
    private final Label lineSubtitle = new Label("折线图");
    private final ToggleGroup granularityGroup = new ToggleGroup();
    private final Map<TimeGranularity, ToggleButton> granularityButtons = new EnumMap<>(TimeGranularity.class);
    private final Tooltip dailyLimitTooltip = new Tooltip(
            "当前时间跨度超过 10 年，按日绘制点数过多，请先缩小筛选日期范围或使用按周 / 按月视图");
    private final NumberAxis lineXAxis = new NumberAxis();
    private final NumberAxis lineYAxis = new NumberAxis();
    private final LineChart<Number, Number> lineChart = new LineChart<>(lineXAxis, lineYAxis);

    // ⑤ 作者增删行堆叠条形图
    private final Label stackedSubtitle = new Label("堆叠条形图 · 前 10 名");
    private final VBox stackedBarsBox = new VBox(8);

    // ⑥ 作者明细表
    private final TableView<StatsService.AuthorDetail> authorTable = new TableView<>();
    private final TableColumn<StatsService.AuthorDetail, StatsService.AuthorDetail> latestCommitColumn =
            new TableColumn<>("最近提交");
    private final Map<TableColumn<StatsService.AuthorDetail, ?>, Comparator<StatsService.AuthorDetail>>
            authorTableComparators = new HashMap<>();

    // 布局与空状态
    private final GridPane chartsGrid = new GridPane();
    private final VBox barCard;
    private final VBox lineCard;
    private final VBox stackedCard;
    private final VBox authorTableCard;
    private final VBox emptyStateBox = new VBox(8);
    private final Label emptyTitle = new Label();
    private final Label emptyHint = new Label();
    private final Hyperlink resetLink = new Hyperlink("重置筛选");

    private StatsService.Report currentReport;
    private AuthorColors authorColors = AuthorColors.EMPTY;
    private TimeDisplay currentTimeDisplay = TimeDisplay.defaults();
    private TimeGranularity manualGranularity;
    private DateScope lastDateScope;
    private boolean statsReady = true;
    private boolean syncingGranularity;
    private Boolean compactCards;
    private Boolean compactCharts;

    public StatsView(Runnable onResetFilters, Runnable onEditFilters, Consumer<String> onSelectAuthor) {
        this.onResetFilters = Objects.requireNonNull(onResetFilters, "onResetFilters");
        this.onEditFilters = Objects.requireNonNull(onEditFilters, "onEditFilters");
        this.onSelectAuthor = Objects.requireNonNull(onSelectAuthor, "onSelectAuthor");
        getStyleClass().add("gv-stats-scroll");
        setFitToWidth(true);
        setHbarPolicy(ScrollBarPolicy.NEVER);
        setVbarPolicy(ScrollBarPolicy.AS_NEEDED);

        VBox scopeBar = createScopeBar();
        configureOverviewCards();
        barCard = createBarChartCard();
        lineCard = createLineChartCard();
        stackedCard = createStackedBarCard();
        authorTableCard = createAuthorTableCard();
        configureEmptyState();

        chartsGrid.setHgap(12);
        chartsGrid.setVgap(12);
        StackPane chartsHost = new StackPane(chartsGrid, emptyStateBox);

        HBox footer = createFooter();

        // 作者明细表独占整宽的一行（ui-design-spec.md §6.5 的页面顺序：范围条 → KPI 卡 → 图表网格 → 明细表），
        // 不再和堆叠条并排挤在半宽里，6 列数字才有地方排
        VBox root = new VBox(12, scopeBar, cardsGrid, chartsHost, authorTableCard, footer);
        root.getStyleClass().add("gv-stats-view");
        root.setPadding(new Insets(StatsLayout.PAGE_PADDING));
        setContent(root);

        viewportBoundsProperty().addListener((observable, previous, current) -> updateResponsiveLayout(current.getWidth()));
        updateResponsiveLayout(900);
    }

    /**
     * 用最新统计结果刷新 P4；空结果时保留范围条、概览卡片与口径说明，图表区显示空状态提示。
     */
    public void update(StatsService.Report report, String scopeSummary, boolean emptyRepository,
                       DateScope dateScope, TimeDisplay timeDisplay) {
        update(report, scopeSummary, emptyRepository, true, dateScope, timeDisplay);
    }

    /**
     * 用最新统计结果刷新 P4（{@code statsReady} 为 false 时表示阶段二仍在后台统计文件变更）。
     */
    public void update(StatsService.Report report, String scopeSummary, boolean emptyRepository,
                       boolean statsReady, DateScope dateScope, TimeDisplay timeDisplay) {
        Objects.requireNonNull(report, "report");
        Objects.requireNonNull(scopeSummary, "scopeSummary");
        Objects.requireNonNull(dateScope, "dateScope");
        Objects.requireNonNull(timeDisplay, "timeDisplay");

        this.currentReport = report;
        this.currentTimeDisplay = timeDisplay;
        this.statsReady = statsReady;
        if (!Objects.equals(dateScope, lastDateScope)) {
            manualGranularity = null;
        }
        lastDateScope = dateScope;

        boolean dayAllowed = report.spanDays() <= StatsChartFormat.MAX_DAILY_SPAN_DAYS;
        updateDailyGranularityAvailability(dayAllowed);
        if (!dayAllowed && manualGranularity == TimeGranularity.DAY) {
            manualGranularity = null;
        }

        scopeLabel.setText(scopeSummary);
        updateOverviewCards(report);

        if (report.isEmpty()) {
            showEmptyState(emptyRepository);
            clearCharts();
            syncGranularityButtons(manualGranularity != null ? manualGranularity : report.recommendedGranularity());
            return;
        }

        showCharts();
        renderAuthorBarChart(report);
        TimeGranularity activeGranularity = manualGranularity != null
                ? manualGranularity : report.recommendedGranularity();
        syncGranularityButtons(activeGranularity);
        renderTimelineChart(report, activeGranularity);
        renderStackedBarChart(report);
        renderAuthorTable(report);
    }

    /** 日期筛选条件变动时清除手动粒度，确保下次进入 P4 按新跨度恢复自动粒度（即使中途切回原范围）。 */
    public void clearManualGranularity() {
        manualGranularity = null;
    }

    /** 同步仓库提交人配色映射，使柱状图、堆叠条与作者明细表与 P3 同色。 */
    void setAuthorColors(AuthorColors colors) {
        this.authorColors = Objects.requireNonNull(colors, "colors");
    }

    /** 离开工作区或打开新仓库时清空引用并复位手动粒度与表格排序。 */
    public void clear() {
        currentReport = null;
        authorColors = AuthorColors.EMPTY;
        manualGranularity = null;
        lastDateScope = null;
        authorTable.getSortOrder().clear();
        clearCharts();
        updateDailyGranularityAvailability(true);
    }

    private void clearCharts() {
        barChart.getData().clear();
        barXAxis.getCategories().clear();
        lineChart.getData().clear();
        lineXAxis.setTickLabelFormatter(BLANK_TICK_FORMATTER);
        lineSubtitle.setText("折线图");
        stackedBarsBox.getChildren().clear();
        stackedSubtitle.setText("堆叠条形图 · 前 10 名");
        authorTable.getItems().clear();
    }

    private void updateDailyGranularityAvailability(boolean allowed) {
        ToggleButton dayButton = granularityButtons.get(TimeGranularity.DAY);
        if (dayButton != null) {
            dayButton.setDisable(!allowed);
            dayButton.setTooltip(allowed ? null : dailyLimitTooltip);
        }
    }

    private VBox createScopeBar() {
        Label badge = new Label("统计范围");
        badge.getStyleClass().add("gv-scope-badge");
        badge.setMinWidth(Region.USE_PREF_SIZE);

        scopeLabel.getStyleClass().add("gv-scope-text");
        scopeLabel.setWrapText(true);
        scopeLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(scopeLabel, Priority.ALWAYS);

        Label sharedHint = new Label("与提交历史页共享筛选条件");
        sharedHint.getStyleClass().addAll("muted", "gv-scope-hint");
        sharedHint.setMinWidth(Region.USE_PREF_SIZE);

        // 两个入口都只改 P3 的 FilterState，P4 不另立一套范围（ui-design-spec.md §8.1）
        Button editFiltersButton = new Button("修改筛选");
        editFiltersButton.getStyleClass().add("gv-scope-action");
        editFiltersButton.setMinWidth(Region.USE_PREF_SIZE);
        editFiltersButton.setTooltip(UiSupport.tooltip("回到提交历史页并聚焦筛选栏"));
        editFiltersButton.setOnAction(event -> onEditFilters.run());

        Button resetFiltersButton = new Button("重置筛选");
        resetFiltersButton.getStyleClass().add("gv-scope-action");
        resetFiltersButton.setMinWidth(Region.USE_PREF_SIZE);
        resetFiltersButton.setTooltip(UiSupport.tooltip("清除全部筛选条件，统计范围回到全部提交"));
        resetFiltersButton.setOnAction(event -> onResetFilters.run());

        HBox row = new HBox(12, badge, scopeLabel, sharedHint, editFiltersButton, resetFiltersButton);
        row.setAlignment(Pos.CENTER_LEFT);

        VBox box = new VBox(row);
        box.getStyleClass().addAll("gv-card", "gv-scope-bar");
        return box;
    }

    private void configureOverviewCards() {
        cardsGrid.setHgap(12);
        cardsGrid.setVgap(12);

        totalCommitsValue.getStyleClass().addAll("mono", "gv-kpi-accent");
        totalCommitsSub.getStyleClass().addAll("muted", "gv-kpi-sub");
        VBox commitsCard = overviewCard("提交总数", totalCommitsValue, totalCommitsSub);

        authorsValue.getStyleClass().addAll("mono", "gv-kpi-tertiary");
        VBox authorsCard = overviewCard("参与作者", authorsValue, null);

        spanValue.getStyleClass().add("mono");
        spanSub.getStyleClass().addAll("muted", "gv-kpi-sub");
        VBox spanCard = overviewCard("时间跨度 / 活跃天数", spanValue, spanSub);

        additionsValue.getStyleClass().addAll("mono", "additions", "gv-kpi-value");
        deletionsValue.getStyleClass().addAll("mono", "deletions", "gv-kpi-value");
        HBox diffValues = new HBox(8, additionsValue, deletionsValue);
        diffValues.setAlignment(Pos.BASELINE_LEFT);
        filesChangedSub.getStyleClass().addAll("muted", "gv-kpi-sub");
        filesChangedSub.setWrapText(true);
        VBox changesCard = overviewCard("代码变更（行）", diffValues, filesChangedSub);
        Tooltip.install(changesCard, changesCardTooltip);

        overviewCards.addAll(List.of(commitsCard, authorsCard, spanCard, changesCard));
    }

    private static VBox overviewCard(String titleText, Node primaryNode, Label subLabel) {
        Label title = new Label(titleText);
        title.getStyleClass().addAll("muted", "gv-kpi-title");
        if (primaryNode instanceof Label label) {
            label.getStyleClass().add("gv-kpi-value");
        }
        VBox card = new VBox(4, title, primaryNode);
        if (subLabel != null) {
            card.getChildren().add(subLabel);
        }
        card.getStyleClass().addAll("gv-card", "gv-kpi-card");
        card.setMaxWidth(Double.MAX_VALUE);
        card.setMaxHeight(Double.MAX_VALUE);
        return card;
    }

    private void updateOverviewCards(StatsService.Report report) {
        totalCommitsValue.setText(StatsChartFormat.formatInteger(report.totalCommits()));
        boolean hasMerges = report.mergeCommits() > 0;
        totalCommitsSub.setText(hasMerges ? "含合并提交 " + StatsChartFormat.formatInteger(report.mergeCommits()) + " 次" : "");
        setNodeVisible(totalCommitsSub, hasMerges);

        authorsValue.setText(StatsChartFormat.formatInteger(report.authorCount()) + " 人");
        spanValue.setText(StatsChartFormat.formatInteger(report.spanDays()) + " 天 / "
                + StatsChartFormat.formatInteger(report.activeDays()) + " 天");
        boolean hasSpan = report.spanStart() != null && report.spanEnd() != null;
        spanSub.setText(hasSpan ? report.spanStart() + " ~ " + report.spanEnd() : "");
        setNodeVisible(spanSub, hasSpan);

        if (!statsReady) {
            additionsValue.setText("统计中");
            deletionsValue.setText("");
            filesChangedSub.setText("正在后台统计文件变更…");
        } else {
            additionsValue.setText("+" + StatsChartFormat.formatInteger(report.totalAdditions()));
            deletionsValue.setText("−" + StatsChartFormat.formatInteger(report.totalDeletions()));
            filesChangedSub.setText(StatsChartFormat.formatFileChanges(
                    report.totalFilesChanged(), report.binaryFilesChanged()));
        }
    }

    private VBox createBarChartCard() {
        Label title = new Label("作者提交次数");
        title.getStyleClass().add("section-subtitle");
        barSubtitle.getStyleClass().addAll("muted", "gv-chart-subtitle");
        HBox header = new HBox(8, title, barSubtitle);
        header.setAlignment(Pos.BASELINE_LEFT);

        configureIntegerAxis(barYAxis);
        barXAxis.setAnimated(false);
        barXAxis.setTickLabelGap(4);

        return chartCard(header, barChart, "gv-bar-chart");
    }

    private VBox createLineChartCard() {
        Label title = new Label("提交时间分布");
        title.getStyleClass().add("section-subtitle");
        lineSubtitle.getStyleClass().addAll("muted", "gv-chart-subtitle");
        Pane spacer = new Pane();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox granularityBar = new HBox();
        granularityBar.getStyleClass().add("gv-btn-group");
        granularityBar.setAlignment(Pos.CENTER_RIGHT);
        granularityBar.setMinWidth(Region.USE_PREF_SIZE);
        for (TimeGranularity granularity : TimeGranularity.values()) {
            ToggleButton btn = new ToggleButton(granularity.label());
            btn.setToggleGroup(granularityGroup);
            btn.setOnAction(event -> {
                if (syncingGranularity) {
                    return;
                }
                manualGranularity = granularity;
                if (currentReport != null && !currentReport.isEmpty()) {
                    renderTimelineChart(currentReport, granularity);
                }
            });
            granularityButtons.put(granularity, btn);
            granularityBar.getChildren().add(btn);
        }
        // 保持始终有一个粒度处于选中状态，再点当前按钮不取消选中
        granularityGroup.selectedToggleProperty().addListener((observable, previous, current) -> {
            if (current == null && previous != null) {
                previous.setSelected(true);
            }
        });

        HBox header = new HBox(8, title, lineSubtitle, spacer, granularityBar);
        header.setAlignment(Pos.CENTER_LEFT);

        configureIntegerAxis(lineYAxis);
        lineXAxis.setAnimated(false);
        lineXAxis.setAutoRanging(false);
        lineXAxis.setMinorTickVisible(false);
        lineXAxis.setTickLabelGap(4);

        return chartCard(header, lineChart, "gv-line-chart");
    }

    private VBox createStackedBarCard() {
        Label title = new Label("作者增删行");
        title.getStyleClass().add("section-subtitle");
        stackedSubtitle.getStyleClass().addAll("muted", "gv-chart-subtitle");
        Pane spacer = new Pane();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox legend = new HBox(12,
                legendItem("增加", "is-add"),
                legendItem("删除", "is-del"));
        legend.setAlignment(Pos.CENTER_RIGHT);
        legend.setMinWidth(Region.USE_PREF_SIZE);

        HBox header = new HBox(8, title, stackedSubtitle, spacer, legend);
        header.setAlignment(Pos.CENTER_LEFT);

        stackedBarsBox.getStyleClass().add("gv-stacked-list");
        ScrollPane scroll = new ScrollPane(stackedBarsBox);
        scroll.getStyleClass().add("gv-stacked-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollBarPolicy.AS_NEEDED);
        scroll.setPrefHeight(300);
        scroll.setMinHeight(240);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        VBox card = new VBox(8, header, scroll);
        card.getStyleClass().add("gv-card");
        card.setMinWidth(0);
        card.setMaxWidth(Double.MAX_VALUE);
        return card;
    }

    private static HBox legendItem(String text, String swatchStateClass) {
        Region swatch = new Region();
        swatch.getStyleClass().addAll("gv-legend-swatch", swatchStateClass);
        Label label = new Label(text);
        label.getStyleClass().addAll("muted", "gv-legend-label");
        HBox box = new HBox(4, swatch, label);
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }

    private VBox createAuthorTableCard() {
        Label title = new Label("作者明细");
        title.getStyleClass().add("section-subtitle");
        Label hint = new Label("点击表头排序 · 单击行查看提交");
        hint.getStyleClass().addAll("muted", "gv-chart-subtitle");
        HBox header = new HBox(8, title, hint);
        header.setAlignment(Pos.BASELINE_LEFT);

        configureAuthorTable();
        VBox.setVgrow(authorTable, Priority.ALWAYS);

        VBox card = new VBox(8, header, authorTable);
        card.getStyleClass().add("gv-card");
        card.setMinWidth(0);
        card.setMaxWidth(Double.MAX_VALUE);
        return card;
    }

    private void configureAuthorTable() {
        TableColumn<StatsService.AuthorDetail, StatsService.AuthorDetail> authorCol = new TableColumn<>("作者");
        authorCol.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue()));
        authorCol.setCellFactory(col -> new AuthorNameCell());
        UiSupport.sizedColumn(authorCol, 80, 115, 220);
        authorTableComparators.put(authorCol, Comparator.comparing(StatsService.AuthorDetail::label));

        TableColumn<StatsService.AuthorDetail, Integer> commitsCol = new TableColumn<>("提交");
        commitsCol.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().commitCount()));
        commitsCol.setCellFactory(col -> numericCell((Integer v) -> StatsChartFormat.formatInteger(v), null));
        UiSupport.sizedColumn(commitsCol, 48, 60, 90);
        authorTableComparators.put(commitsCol, Comparator.comparingInt(StatsService.AuthorDetail::commitCount));

        TableColumn<StatsService.AuthorDetail, Double> shareCol = new TableColumn<>("占比");
        shareCol.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().sharePercent()));
        shareCol.setCellFactory(col -> numericCell(StatsChartFormat::formatPercent, null));
        UiSupport.sizedColumn(shareCol, 54, 66, 95);
        authorTableComparators.put(shareCol, Comparator.comparingDouble(StatsService.AuthorDetail::sharePercent));

        TableColumn<StatsService.AuthorDetail, Long> additionsCol = new TableColumn<>("增加");
        additionsCol.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().additions()));
        additionsCol.setCellFactory(col -> lineStatCell(v -> "+" + StatsChartFormat.formatInteger(v), "additions"));
        UiSupport.sizedColumn(additionsCol, 60, 78, 120);
        authorTableComparators.put(additionsCol, Comparator.comparingLong(StatsService.AuthorDetail::additions));

        TableColumn<StatsService.AuthorDetail, Long> deletionsCol = new TableColumn<>("删除");
        deletionsCol.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().deletions()));
        deletionsCol.setCellFactory(col -> lineStatCell(v -> "−" + StatsChartFormat.formatInteger(v), "deletions"));
        UiSupport.sizedColumn(deletionsCol, 60, 78, 120);
        authorTableComparators.put(deletionsCol, Comparator.comparingLong(StatsService.AuthorDetail::deletions));

        latestCommitColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue()));
        latestCommitColumn.setCellFactory(col -> new LatestCommitCell());
        UiSupport.sizedColumn(latestCommitColumn, 115, 134, 190);

        List<TableColumn<StatsService.AuthorDetail, ?>> columns = List.of(
                authorCol, commitsCol, shareCol, additionsCol, deletionsCol, latestCommitColumn);
        for (TableColumn<StatsService.AuthorDetail, ?> col : columns) {
            col.setReorderable(false);
            col.setSortable(true);
        }
        authorTable.getColumns().setAll(columns);
        authorTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);
        authorTable.setFixedCellSize(28);
        authorTable.setPrefHeight(300);
        authorTable.setMinHeight(240);
        authorTable.setPlaceholder(new Label("没有作者统计数据"));
        authorTable.getStyleClass().add("gv-author-table");
        authorTable.setRowFactory(tv -> {
            TableRow<StatsService.AuthorDetail> row = new TableRow<>();
            // 作者表行的下钻与柱状图、堆叠条共用 `.gv-clickable` 钩子（ui-design-spec.md §6.5）；
            // 空行没有可点击内容，不挂手型光标；行被复用时随 empty 状态切换
            row.emptyProperty().addListener((observable, wasEmpty, isEmpty) -> {
                if (isEmpty) {
                    row.getStyleClass().remove("gv-clickable");
                } else if (!row.getStyleClass().contains("gv-clickable")) {
                    row.getStyleClass().add("gv-clickable");
                }
            });
            row.setOnMouseClicked(event -> {
                if (isPrimarySingleClick(event) && !row.isEmpty()) {
                    StatsService.AuthorDetail detail = row.getItem();
                    if (detail != null) {
                        event.consume();
                        onSelectAuthor.accept(detail.email());
                    }
                }
            });
            return row;
        });
        configureAuthorTableSortPolicy();
    }

    private void configureAuthorTableSortPolicy() {
        authorTable.setSortPolicy(tv -> {
            ObservableList<TableColumn<StatsService.AuthorDetail, ?>> sortOrder = tv.getSortOrder();
            if (sortOrder.isEmpty()) {
                if (currentReport != null) {
                    tv.getItems().setAll(currentReport.authorDetails());
                }
                return true;
            }
            Comparator<StatsService.AuthorDetail> combined = null;
            for (TableColumn<StatsService.AuthorDetail, ?> col : sortOrder) {
                boolean descending = col.getSortType() == TableColumn.SortType.DESCENDING;
                Comparator<StatsService.AuthorDetail> cmp;
                if (col == latestCommitColumn) {
                    cmp = (a, b) -> StatsChartFormat.compareAuthorTimeUnknownLast(
                            a.latestCommitTime(), b.latestCommitTime(), descending);
                } else {
                    Comparator<StatsService.AuthorDetail> base = authorTableComparators.get(col);
                    if (base == null) {
                        continue;
                    }
                    cmp = descending ? base.reversed() : base;
                }
                combined = combined == null ? cmp : combined.thenComparing(cmp);
            }
            if (combined != null) {
                FXCollections.sort(tv.getItems(), combined);
            }
            return true;
        });
    }

    private TableCell<StatsService.AuthorDetail, Long> lineStatCell(
            Function<Long, String> formatter, String extraStyleClass) {
        return new TableCell<>() {
            {
                getStyleClass().add("gv-num");
                if (extraStyleClass != null) {
                    getStyleClass().add(extraStyleClass);
                }
                setAlignment(Pos.CENTER_RIGHT);
            }

            @Override
            protected void updateItem(Long value, boolean empty) {
                super.updateItem(value, empty);
                if (empty || value == null) {
                    setText(null);
                } else {
                    setText(statsReady ? formatter.apply(value) : "统计中");
                }
            }
        };
    }

    private static <T> TableCell<StatsService.AuthorDetail, T> numericCell(
            Function<T, String> formatter, String extraStyleClass) {
        return new TableCell<>() {
            {
                getStyleClass().add("gv-num");
                if (extraStyleClass != null) {
                    getStyleClass().add(extraStyleClass);
                }
                setAlignment(Pos.CENTER_RIGHT);
            }

            @Override
            protected void updateItem(T value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty || value == null ? null : formatter.apply(value));
            }
        };
    }

    private final class AuthorNameCell extends TableCell<StatsService.AuthorDetail, StatsService.AuthorDetail> {

        private final Region dot = UiSupport.authorDot(null);
        private final Label label = new Label();
        private final HBox box = new HBox(6, dot, label);

        AuthorNameCell() {
            label.setTextOverrun(OverrunStyle.ELLIPSIS);
            box.setAlignment(Pos.CENTER_LEFT);
        }

        @Override
        protected void updateItem(StatsService.AuthorDetail detail, boolean empty) {
            super.updateItem(detail, empty);
            if (empty || detail == null) {
                setGraphic(null);
                setTooltip(null);
            } else {
                label.setText(detail.label());
                UiSupport.applyAuthorColor(dot, authorColors.styleClassFor(detail.email(), detail.displayName()));
                setTooltip(UiSupport.tooltip(StatsChartFormat.formatAuthorDetailTooltip(detail)));
                setGraphic(box);
            }
        }
    }

    private final class LatestCommitCell extends TableCell<StatsService.AuthorDetail, StatsService.AuthorDetail> {
        @Override
        protected void updateItem(StatsService.AuthorDetail detail, boolean empty) {
            super.updateItem(detail, empty);
            setText(empty || detail == null ? null : currentTimeDisplay.format(detail.latestCommitTime()));
        }
    }

    private static VBox chartCard(HBox header, XYChart<?, ?> chart, String chartStyleClass) {
        chart.setAnimated(false);
        chart.setLegendVisible(false);
        chart.setMinWidth(0);
        chart.setPrefHeight(300);
        chart.setMinHeight(240);
        chart.getStyleClass().addAll("gv-chart", chartStyleClass);
        VBox.setVgrow(chart, Priority.ALWAYS);

        VBox card = new VBox(8, header, chart);
        card.getStyleClass().add("gv-card");
        card.setMinWidth(0);
        card.setMaxWidth(Double.MAX_VALUE);
        return card;
    }

    private static void configureIntegerAxis(NumberAxis axis) {
        axis.setAnimated(false);
        axis.setAutoRanging(false);
        axis.setLowerBound(0);
        axis.setMinorTickVisible(false);
        axis.setForceZeroInRange(true);
        axis.setTickLabelFormatter(integerTickFormatter(StatsChartFormat::formatInteger));
    }

    private static StringConverter<Number> integerTickFormatter(LongFunction<String> formatter) {
        return new StringConverter<>() {
            @Override
            public String toString(Number value) {
                if (value == null) {
                    return "";
                }
                double d = value.doubleValue();
                if (Math.abs(d - Math.rint(d)) > 1e-6) {
                    return "";
                }
                return formatter.apply(Math.round(d));
            }

            @Override
            public Number fromString(String text) {
                return 0;
            }
        };
    }

    private static void applyYAxisScale(NumberAxis axis, int maxCount) {
        StatsChartFormat.AxisScale scale = StatsChartFormat.niceYAxis(maxCount);
        axis.setLowerBound(0);
        axis.setUpperBound(scale.upperBound());
        axis.setTickUnit(scale.tickUnit());
    }

    private void renderAuthorBarChart(StatsService.Report report) {
        List<StatsService.AuthorBar> bars = report.authorBars();
        boolean hasOther = bars.stream().anyMatch(StatsService.AuthorBar::other);
        barSubtitle.setText(hasOther ? "柱状图 · 前 10 名，其余合并为“其他”" : "柱状图 · 按提交数从多到少");

        int maxCount = 0;
        List<String> categories = new ArrayList<>(bars.size());
        XYChart.Series<String, Number> series = new XYChart.Series<>();
        for (StatsService.AuthorBar bar : bars) {
            maxCount = Math.max(maxCount, bar.commitCount());
            categories.add(bar.label());
            XYChart.Data<String, Number> point = new XYChart.Data<>(bar.label(), bar.commitCount());
            onNodeReady(point, node -> decorateBarNode(node, bar));
            series.getData().add(point);
        }

        applyYAxisScale(barYAxis, maxCount);
        barXAxis.setCategories(FXCollections.observableArrayList(categories));
        barChart.getData().setAll(List.of(series));
    }

    private void decorateBarNode(Node node, StatsService.AuthorBar bar) {
        node.getStyleClass().removeAll("gv-bar-other", "gv-clickable");
        UiSupport.applyAuthorColor(node, null);
        node.setOnMouseClicked(null);
        if (bar.other()) {
            node.getStyleClass().add("gv-bar-other");
        } else {
            UiSupport.applyAuthorColor(node, authorColors.styleClassFor(bar.email(), bar.displayName()));
            StatsChartFormat.drilldownEmail(bar)
                    .ifPresent(email -> attachAuthorDrilldown(node, "gv-clickable", email));
        }
        installChartTooltip(node, StatsChartFormat.formatCommitBarTooltip(bar), 150);

        if (node instanceof StackPane stack) {
            Label countLabel = new Label(StatsChartFormat.formatInteger(bar.commitCount()));
            countLabel.getStyleClass().add("gv-bar-value");
            countLabel.setMouseTransparent(true);
            countLabel.setMinWidth(Region.USE_PREF_SIZE);
            StackPane.setAlignment(countLabel, Pos.TOP_CENTER);
            countLabel.setTranslateY(-18);
            stack.getChildren().setAll(countLabel);
        }
    }

    private void renderTimelineChart(StatsService.Report report, TimeGranularity granularity) {
        List<StatsService.TimeBucket> buckets = report.timeline(granularity);
        if (buckets.isEmpty()) {
            lineChart.getData().clear();
            lineXAxis.setTickLabelFormatter(BLANK_TICK_FORMATTER);
            lineXAxis.setLowerBound(0);
            lineXAxis.setUpperBound(1);
            lineXAxis.setTickUnit(1);
            applyYAxisScale(lineYAxis, 0);
            lineSubtitle.setText("折线图");
            return;
        }

        boolean multiYear = buckets.get(0).startDate().getYear()
                != buckets.get(buckets.size() - 1).startDate().getYear();
        boolean createSymbols = buckets.size() <= StatsChartFormat.MAX_LINE_SYMBOLS;
        int stride = StatsChartFormat.tickLabelStride(buckets.size());
        Map<Integer, String> axisDisplayLabels = new HashMap<>(buckets.size() * 2);
        int maxCount = 0;

        XYChart.Series<Number, Number> series = new XYChart.Series<>();
        for (int i = 0; i < buckets.size(); i++) {
            StatsService.TimeBucket bucket = buckets.get(i);
            maxCount = Math.max(maxCount, bucket.commitCount());
            axisDisplayLabels.put(i, StatsChartFormat.formatAxisLabel(granularity, bucket.startDate(), multiYear));

            XYChart.Data<Number, Number> point = new XYChart.Data<>(i, bucket.commitCount());
            if (createSymbols) {
                String tooltipText = StatsChartFormat.formatBucketTooltip(granularity, bucket);
                onNodeReady(point, node -> installChartTooltip(node, tooltipText, 120));
            }
            series.getData().add(point);
        }

        lineXAxis.setTickLabelFormatter(integerTickFormatter(
                index -> index >= 0 && index <= Integer.MAX_VALUE
                        ? axisDisplayLabels.getOrDefault((int) index, "")
                        : ""));

        if (buckets.size() == 1) {
            lineXAxis.setLowerBound(-1);
            lineXAxis.setUpperBound(1);
            lineXAxis.setTickUnit(1);
        } else {
            lineXAxis.setLowerBound(0);
            lineXAxis.setUpperBound(buckets.size() - 1);
            lineXAxis.setTickUnit(stride);
        }

        applyYAxisScale(lineYAxis, maxCount);
        lineSubtitle.setText(createSymbols ? "折线图" : "折线图（点数较多，已隐藏数据点标记）");
        lineChart.setCreateSymbols(createSymbols);
        lineChart.getData().setAll(List.of(series));
    }

    private void renderStackedBarChart(StatsService.Report report) {
        if (!statsReady) {
            stackedSubtitle.setText("堆叠条形图 · 后台统计中");
            Label pending = new Label("正在后台统计各作者代码增删行数，完成后自动更新…");
            pending.getStyleClass().add("muted");
            stackedBarsBox.getChildren().setAll(pending);
            return;
        }
        List<StatsService.AuthorBar> bars = report.authorBars();
        boolean hasOther = bars.stream().anyMatch(StatsService.AuthorBar::other);
        stackedSubtitle.setText(hasOther ? "堆叠条形图 · 前 10 名，其余合并为“其他”" : "堆叠条形图 · 按提交数从多到少");

        long maxTotal = bars.stream()
                .mapToLong(StatsService.AuthorBar::totalChangedLines)
                .max()
                .orElse(0L);

        List<Node> rows = new ArrayList<>(bars.size());
        for (StatsService.AuthorBar bar : bars) {
            rows.add(createStackedRow(bar, maxTotal));
        }
        stackedBarsBox.getChildren().setAll(rows);
    }

    private HBox createStackedRow(StatsService.AuthorBar bar, long maxTotal) {
        Label nameLabel = new Label(bar.label());
        nameLabel.getStyleClass().add("gv-stacked-author");
        if (bar.other()) {
            nameLabel.getStyleClass().add("muted");
        }
        nameLabel.setTextOverrun(OverrunStyle.ELLIPSIS);
        HBox authorBox = new HBox(6);
        authorBox.setAlignment(Pos.CENTER_LEFT);
        if (!bar.other()) {
            authorBox.getChildren().add(UiSupport.authorDot(
                    authorColors.styleClassFor(bar.email(), bar.displayName())));
        }
        authorBox.getChildren().add(nameLabel);
        authorBox.setMinWidth(92);
        authorBox.setPrefWidth(106);
        authorBox.setMaxWidth(118);

        Region addBar = new Region();
        addBar.getStyleClass().add("gv-stacked-add");
        Region delBar = new Region();
        delBar.getStyleClass().add("gv-stacked-del");
        configureStackedSegmentStyles(bar, addBar, delBar);

        Label totalLabel = new Label(StatsChartFormat.formatInteger(bar.totalChangedLines()));
        totalLabel.getStyleClass().addAll("muted", "gv-stacked-total");
        totalLabel.setMinWidth(Region.USE_PREF_SIZE);
        totalLabel.setMouseTransparent(true);

        HBox barCluster = new HBox(0, addBar, delBar);
        barCluster.setAlignment(Pos.CENTER_LEFT);
        HBox track = new HBox(4, barCluster, totalLabel);
        track.setAlignment(Pos.CENTER_LEFT);
        track.setMinWidth(0);
        HBox.setHgrow(track, Priority.ALWAYS);

        bindStackedWidths(track, addBar, delBar, bar.additions(), bar.deletions(), maxTotal);

        HBox row = new HBox(8, authorBox, track);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("gv-stacked-row");
        StatsChartFormat.drilldownEmail(bar)
                .ifPresent(email -> attachAuthorDrilldown(row, "gv-clickable", email));
        installChartTooltip(row, StatsChartFormat.formatStackedLinesTooltip(bar), 150);
        return row;
    }

    private void attachAuthorDrilldown(Node node, String styleClass, String email) {
        node.getStyleClass().add(styleClass);
        node.setOnMouseClicked(event -> {
            if (isPrimarySingleClick(event)) {
                event.consume();
                onSelectAuthor.accept(email);
            }
        });
    }

    private static boolean isPrimarySingleClick(MouseEvent event) {
        return event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 1;
    }

    private static void installChartTooltip(Node node, String text, double delayMillis) {
        Tooltip tooltip = new Tooltip(text);
        tooltip.setShowDelay(Duration.millis(delayMillis));
        Tooltip.install(node, tooltip);
    }

    private static void configureStackedSegmentStyles(StatsService.AuthorBar bar, Region addBar, Region delBar) {
        boolean hasAdd = bar.additions() > 0;
        boolean hasDel = bar.deletions() > 0;
        setNodeVisible(addBar, hasAdd);
        setNodeVisible(delBar, hasDel);
        if (hasAdd && hasDel) {
            addBar.getStyleClass().add("gv-stacked-left");
            delBar.getStyleClass().add("gv-stacked-right");
        } else if (hasAdd) {
            addBar.getStyleClass().add("gv-stacked-solo");
        } else if (hasDel) {
            delBar.getStyleClass().add("gv-stacked-solo");
        }
    }

    private static void bindStackedWidths(HBox track, Region addBar, Region delBar,
                                          long additions, long deletions, long maxTotal) {
        if (maxTotal <= 0 || (additions <= 0 && deletions <= 0)) {
            addBar.setPrefWidth(0);
            delBar.setPrefWidth(0);
            return;
        }
        ObjectBinding<SegmentWidths> widths = Bindings.createObjectBinding(
                () -> computeSegmentWidths(additions, deletions, maxTotal,
                        Math.max(0.0, track.getWidth() - STACKED_LABEL_RESERVE)),
                track.widthProperty());
        for (Region segment : List.of(addBar, delBar)) {
            segment.setMinHeight(16);
            segment.setPrefHeight(16);
            segment.setMaxHeight(16);
            segment.setMinWidth(Region.USE_PREF_SIZE);
            segment.setMaxWidth(Region.USE_PREF_SIZE);
        }
        addBar.prefWidthProperty().bind(Bindings.createDoubleBinding(() -> widths.get().additions(), widths));
        delBar.prefWidthProperty().bind(Bindings.createDoubleBinding(() -> widths.get().deletions(), widths));
    }

    private static SegmentWidths computeSegmentWidths(long additions, long deletions, long maxTotal,
                                                      double availableWidth) {
        if (maxTotal <= 0 || availableWidth <= 0) {
            return new SegmentWidths(0, 0);
        }
        double addW = additions <= 0 ? 0 : Math.max(2.0, availableWidth * additions / maxTotal);
        double delW = deletions <= 0 ? 0 : Math.max(2.0, availableWidth * deletions / maxTotal);
        double sum = addW + delW;
        if (sum > availableWidth && sum > 0) {
            double scale = availableWidth / sum;
            addW *= scale;
            delW *= scale;
        }
        return new SegmentWidths(addW, delW);
    }

    private record SegmentWidths(double additions, double deletions) {
    }

    private void renderAuthorTable(StatsService.Report report) {
        authorTable.getItems().setAll(report.authorDetails());
        if (!authorTable.getSortOrder().isEmpty()) {
            authorTable.sort();
        }
        // AuthorDetail 不含 TimeDisplay，只切换时区/时间格式时条目本身 equals 仍为 true，需显式刷新单元格
        authorTable.refresh();
    }

    private static void onNodeReady(XYChart.Data<?, ?> point, Consumer<Node> decorator) {
        point.nodeProperty().addListener((obs, prev, node) -> {
            if (node != null) {
                decorator.accept(node);
            }
        });
        Node existing = point.getNode();
        if (existing != null) {
            decorator.accept(existing);
        }
    }

    private void syncGranularityButtons(TimeGranularity active) {
        syncingGranularity = true;
        try {
            Toggle toggle = granularityButtons.get(active);
            if (toggle != null) {
                granularityGroup.selectToggle(toggle);
            }
        } finally {
            syncingGranularity = false;
        }
    }

    private void configureEmptyState() {
        emptyTitle.getStyleClass().add("empty-state-title");
        emptyHint.getStyleClass().add("muted");
        emptyHint.setWrapText(true);
        emptyHint.setMaxWidth(440);
        resetLink.setOnAction(event -> onResetFilters.run());

        emptyStateBox.setAlignment(Pos.CENTER);
        emptyStateBox.getStyleClass().addAll("gv-card", "gv-empty-card");
        emptyStateBox.getChildren().addAll(emptyTitle, emptyHint, resetLink);
    }

    private void showEmptyState(boolean emptyRepository) {
        setNodeVisible(chartsGrid, false);
        setNodeVisible(authorTableCard, false);
        setNodeVisible(emptyStateBox, true);

        if (emptyRepository) {
            emptyTitle.setText("该仓库还没有任何提交");
            emptyHint.setText("可以先在命令行中完成第一次提交（git add、git commit），再回到这里按 F5 刷新。");
            setNodeVisible(resetLink, false);
        } else {
            emptyTitle.setText("没有符合条件的提交");
            emptyHint.setText("当前筛选条件下没有匹配到任何提交记录，可以调整筛选条件或重置筛选。");
            setNodeVisible(resetLink, true);
        }
    }

    private void showCharts() {
        setNodeVisible(emptyStateBox, false);
        setNodeVisible(chartsGrid, true);
        setNodeVisible(authorTableCard, true);
    }

    private static void setNodeVisible(Node node, boolean visible) {
        node.setVisible(visible);
        node.setManaged(visible);
    }

    private HBox createFooter() {
        Label disclaimer = new Label(DISCLAIMER_TEXT);
        disclaimer.getStyleClass().addAll("muted", "gv-disclaimer");
        disclaimer.setWrapText(true);
        HBox.setHgrow(disclaimer, Priority.ALWAYS);

        Button helpButton = new Button("作者口径说明 (?)");
        helpButton.getStyleClass().add("gv-help-button");
        helpButton.setMinWidth(Region.USE_PREF_SIZE);
        Tooltip helpTooltip = new Tooltip(MAILMAP_HELP_TEXT);
        helpTooltip.setShowDelay(Duration.millis(200));
        helpTooltip.setShowDuration(Duration.seconds(20));
        helpTooltip.setWrapText(true);
        helpTooltip.setMaxWidth(380);
        helpButton.setTooltip(helpTooltip);
        helpButton.setOnAction(event -> MessageDialog.inform(
                getScene() == null ? null : getScene().getWindow(),
                "作者统计口径与 .mailmap 说明",
                MAILMAP_HELP_TEXT));

        HBox footer = new HBox(12, disclaimer, helpButton);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.getStyleClass().add("gv-stats-footer");
        return footer;
    }

    /**
     * 按视口宽度切换 P4 的紧凑布局（ui-design-spec.md §7.2）。
     *
     * <p>判据是视口扣掉页面内边距后的**内容宽度**：960×640 窗口的内容区约 790，视口约 776，
     * 减去左右各 16 后只剩 744，所以 KPI 必须转 2×2、图表必须单列——直接拿视口判会停在 776，
     * 4 列 KPI 挤在 744 的网格里。
     */
    private void updateResponsiveLayout(double viewportWidth) {
        double contentWidth = StatsLayout.contentWidth(viewportWidth);
        if (contentWidth <= 0) {
            return;
        }
        boolean narrowCards = StatsLayout.compactCards(contentWidth);
        if (!Boolean.valueOf(narrowCards).equals(compactCards)) {
            compactCards = narrowCards;
            applyGrid(cardsGrid, narrowCards ? 2 : 4, overviewCards);
        }

        boolean narrowCharts = StatsLayout.compactCharts(contentWidth);
        if (!Boolean.valueOf(narrowCharts).equals(compactCharts)) {
            compactCharts = narrowCharts;
            applyChartsGrid(narrowCharts);
        }
    }

    /**
     * 图表网格：宽屏时柱状图与折线图并排一行，堆叠条形图跨两列独占一行——
     * 它是"作者名 + 长条"的列表，越宽越好读；单列时三张卡依次堆叠。
     */
    private void applyChartsGrid(boolean singleColumn) {
        chartsGrid.getChildren().clear();
        setColumnConstraints(chartsGrid, singleColumn ? 1 : 2);
        chartsGrid.add(barCard, 0, 0);
        chartsGrid.add(lineCard, singleColumn ? 0 : 1, singleColumn ? 1 : 0);
        chartsGrid.add(stackedCard, 0, singleColumn ? 2 : 1);
        GridPane.setColumnSpan(stackedCard, singleColumn ? 1 : 2);
    }

    private static void applyGrid(GridPane grid, int columns, List<? extends Node> nodes) {
        grid.getChildren().clear();
        setColumnConstraints(grid, columns);
        for (int i = 0; i < nodes.size(); i++) {
            grid.add(nodes.get(i), i % columns, i / columns);
        }
    }

    /** 两处网格共用同一套列宽规则：等分 + 允许拉伸。 */
    private static void setColumnConstraints(GridPane grid, int columns) {
        grid.getColumnConstraints().clear();
        for (int i = 0; i < columns; i++) {
            ColumnConstraints cc = new ColumnConstraints();
            cc.setPercentWidth(100.0 / columns);
            cc.setHgrow(Priority.ALWAYS);
            grid.getColumnConstraints().add(cc);
        }
    }

    /** P4 刷新手动粒度判断所需的日期范围快照，避免依赖 P3 的完整筛选结果。 */
    public record DateScope(DateRange dateRange, LocalDate from, LocalDate to) {
        public DateScope {
            Objects.requireNonNull(dateRange, "dateRange");
        }
    }
}
