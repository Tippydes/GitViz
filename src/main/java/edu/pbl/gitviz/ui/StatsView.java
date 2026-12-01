package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.service.DateRange;
import edu.pbl.gitviz.service.FilterCriteria;
import edu.pbl.gitviz.service.StatsService;
import edu.pbl.gitviz.service.TimeGranularity;
import javafx.collections.FXCollections;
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
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Toggle;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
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
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * P4 贡献统计页（§2.2.3 ①②③④⑦）：统计范围、4 张概览卡片、作者提交次数柱状图、
 * 提交时间分布折线图与口径说明。
 *
 * <p>与 P3 共用同一份 {@link edu.pbl.gitviz.service.FilterState} 和筛选结果；
 * 窗口宽度不足时，概览卡片与图表网格自动转为竖向排列，不出现水平滚动条（§2.1、#11）。
 */
public final class StatsView extends ScrollPane {

    private static final double CARDS_WIDE_MIN_WIDTH = 760;
    private static final double CHARTS_WIDE_MIN_WIDTH = 860;

    private static final String MAILMAP_HELP_TEXT =
            "作者按转为小写的邮箱识别，显示名取该邮箱最近一次提交使用的名字。\n\n"
                    + "如果同一位成员先后用过不同的邮箱提交，且仓库根目录下没有配置 .mailmap 映射文件，"
                    + "程序会按邮箱将它们统计为多位作者。可在仓库根目录添加 .mailmap 文件来合并同一人的多个邮箱。";

    private static final String DISCLAIMER_TEXT =
            "注：统计结果仅描述仓库的提交历史，不代表个人工作量或代码质量；"
                    + "合并提交默认不计入增删行与变更文件数，避免重复统计。";

    private final Runnable onResetFilters;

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
    private final Tooltip lineCardTooltip = new Tooltip(
            "合并提交相对第一父提交的差异包含被合并分支已有改动，因此不计入代码增删行与变更文件数");

    // ③ 作者柱状图
    private final Label barSubtitle = new Label("柱状图 · 前 10 名");
    private final CategoryAxis barXAxis = new CategoryAxis();
    private final NumberAxis barYAxis = new NumberAxis();
    private final BarChart<String, Number> barChart = new BarChart<>(barXAxis, barYAxis);

    // ④ 时间分布折线图
    private final ToggleGroup granularityGroup = new ToggleGroup();
    private final Map<TimeGranularity, ToggleButton> granularityButtons = new EnumMap<>(TimeGranularity.class);
    private final NumberAxis lineXAxis = new NumberAxis();
    private final NumberAxis lineYAxis = new NumberAxis();
    private final LineChart<Number, Number> lineChart = new LineChart<>(lineXAxis, lineYAxis);

    // 布局与空状态
    private final GridPane chartsGrid = new GridPane();
    private final VBox barCard;
    private final VBox lineCard;
    private final VBox emptyStateBox = new VBox(8);
    private final Label emptyTitle = new Label();
    private final Label emptyHint = new Label();
    private final Hyperlink resetLink = new Hyperlink("重置筛选");

    private StatsService.Report currentReport;
    private TimeGranularity manualGranularity;
    private DateScopeKey lastDateScope;
    private boolean syncingGranularity;
    private Boolean compactCards;
    private Boolean compactCharts;

    public StatsView(Runnable onResetFilters) {
        this.onResetFilters = Objects.requireNonNull(onResetFilters, "onResetFilters");
        getStyleClass().add("stats-scroll");
        setFitToWidth(true);
        setHbarPolicy(ScrollBarPolicy.NEVER);
        setVbarPolicy(ScrollBarPolicy.AS_NEEDED);

        VBox scopeBar = createScopeBar();
        configureOverviewCards();
        barCard = createBarChartCard();
        lineCard = createLineChartCard();
        configureEmptyState();

        chartsGrid.setHgap(12);
        chartsGrid.setVgap(12);
        StackPane chartsHost = new StackPane(chartsGrid, emptyStateBox);

        HBox footer = createFooter();

        VBox root = new VBox(14, scopeBar, cardsGrid, chartsHost, footer);
        root.getStyleClass().add("stats-view");
        root.setPadding(new Insets(16));
        setContent(root);

        viewportBoundsProperty().addListener((observable, previous, current) -> updateResponsiveLayout(current.getWidth()));
        updateResponsiveLayout(900);
    }

    /**
     * 用最新统计结果刷新 P4；空结果时保留范围条、概览卡片（全 0）与口径说明，图表区显示空状态提示。
     *
     * @param resetGranularity 打开新仓库时置为 true，恢复自动粒度选择；F5 刷新时为 false
     */
    public void update(StatsService.Report report, String scopeSummary, boolean emptyRepository,
                       DateRange dateRange, FilterCriteria criteria, boolean resetGranularity) {
        Objects.requireNonNull(report, "report");
        Objects.requireNonNull(scopeSummary, "scopeSummary");
        Objects.requireNonNull(dateRange, "dateRange");
        Objects.requireNonNull(criteria, "criteria");

        this.currentReport = report;
        DateScopeKey nextScope = new DateScopeKey(dateRange, criteria.from(), criteria.to());
        if (resetGranularity || !Objects.equals(nextScope, lastDateScope)) {
            manualGranularity = null;
        }
        lastDateScope = nextScope;

        scopeLabel.setText(scopeSummary);
        updateOverviewCards(report);

        if (report.isEmpty()) {
            showEmptyState(emptyRepository);
            barChart.getData().clear();
            lineChart.getData().clear();
            syncGranularityButtons(manualGranularity != null ? manualGranularity : report.recommendedGranularity());
            return;
        }

        showCharts();
        renderAuthorBarChart(report);
        TimeGranularity activeGranularity = manualGranularity != null
                ? manualGranularity : report.recommendedGranularity();
        syncGranularityButtons(activeGranularity);
        renderTimelineChart(report, activeGranularity);
    }

    /** 离开工作区时清空引用并复位手动粒度。 */
    public void clear() {
        currentReport = null;
        manualGranularity = null;
        lastDateScope = null;
        barChart.getData().clear();
        lineChart.getData().clear();
    }

    private VBox createScopeBar() {
        Label badge = new Label("统计范围");
        badge.getStyleClass().add("stats-scope-badge");

        scopeLabel.getStyleClass().add("stats-scope-text");
        scopeLabel.setWrapText(true);
        HBox.setHgrow(scopeLabel, Priority.ALWAYS);

        Label sharedHint = new Label("与提交历史页共享筛选条件");
        sharedHint.getStyleClass().addAll("muted", "stats-scope-hint");

        HBox row = new HBox(10, badge, scopeLabel, sharedHint);
        row.setAlignment(Pos.CENTER_LEFT);

        VBox box = new VBox(row);
        box.getStyleClass().addAll("stats-card", "stats-scope-card");
        return box;
    }

    private void configureOverviewCards() {
        cardsGrid.setHgap(12);
        cardsGrid.setVgap(12);

        totalCommitsSub.getStyleClass().addAll("muted", "stats-card-sub");
        VBox commitsCard = overviewCard("提交总数", totalCommitsValue, totalCommitsSub);

        VBox authorsCard = overviewCard("参与作者", authorsValue, null);

        spanSub.getStyleClass().addAll("muted", "stats-card-sub");
        VBox spanCard = overviewCard("时间跨度 / 活跃天数", spanValue, spanSub);

        additionsValue.getStyleClass().addAll("additions", "stats-card-value");
        deletionsValue.getStyleClass().addAll("deletions", "stats-card-value");
        HBox diffValues = new HBox(10, additionsValue, deletionsValue);
        diffValues.setAlignment(Pos.BASELINE_LEFT);
        filesChangedSub.getStyleClass().addAll("muted", "stats-card-sub");
        filesChangedSub.setWrapText(true);
        VBox changesCard = overviewCard("代码变更（行）", diffValues, filesChangedSub);
        Tooltip.install(changesCard, lineCardTooltip);

        overviewCards.addAll(List.of(commitsCard, authorsCard, spanCard, changesCard));
    }

    private static VBox overviewCard(String titleText, Node primaryNode, Label subLabel) {
        Label title = new Label(titleText);
        title.getStyleClass().addAll("muted", "stats-card-title");
        if (primaryNode instanceof Label label) {
            label.getStyleClass().add("stats-card-value");
        }
        VBox card = new VBox(6, title, primaryNode);
        if (subLabel != null) {
            card.getChildren().add(subLabel);
        }
        card.getStyleClass().addAll("stats-card", "stats-overview-card");
        card.setMaxWidth(Double.MAX_VALUE);
        card.setMaxHeight(Double.MAX_VALUE);
        return card;
    }

    private void updateOverviewCards(StatsService.Report report) {
        totalCommitsValue.setText(StatsChartFormat.formatInteger(report.totalCommits()));
        boolean hasMerges = report.mergeCommits() > 0;
        totalCommitsSub.setText(hasMerges ? "含合并提交 " + StatsChartFormat.formatInteger(report.mergeCommits()) + " 次" : "");
        totalCommitsSub.setVisible(hasMerges);
        totalCommitsSub.setManaged(hasMerges);

        authorsValue.setText(StatsChartFormat.formatInteger(report.authorCount()) + " 人");
        spanValue.setText(StatsChartFormat.formatInteger(report.spanDays()) + " 天 / "
                + StatsChartFormat.formatInteger(report.activeDays()) + " 天");
        if (report.spanStart() != null && report.spanEnd() != null) {
            spanSub.setText(report.spanStart() + " ~ " + report.spanEnd());
            spanSub.setVisible(true);
            spanSub.setManaged(true);
        } else {
            spanSub.setText("");
            spanSub.setVisible(false);
            spanSub.setManaged(false);
        }

        additionsValue.setText("+" + StatsChartFormat.formatInteger(report.totalAdditions()));
        deletionsValue.setText("−" + StatsChartFormat.formatInteger(report.totalDeletions()));
        filesChangedSub.setText(StatsChartFormat.formatFileChanges(
                report.totalFilesChanged(), report.binaryFilesChanged()));
    }

    private VBox createBarChartCard() {
        Label title = new Label("作者提交次数");
        title.getStyleClass().add("section-subtitle");
        barSubtitle.getStyleClass().addAll("muted", "stats-chart-subtitle");
        HBox header = new HBox(8, title, barSubtitle);
        header.setAlignment(Pos.BASELINE_LEFT);

        configureIntegerAxis(barYAxis);
        barXAxis.setAnimated(false);
        barXAxis.setTickLabelGap(4);

        barChart.setAnimated(false);
        barChart.setLegendVisible(false);
        barChart.setMinWidth(0);
        barChart.setPrefHeight(300);
        barChart.setMinHeight(240);
        barChart.getStyleClass().add("stats-bar-chart");
        VBox.setVgrow(barChart, Priority.ALWAYS);

        VBox card = new VBox(8, header, barChart);
        card.getStyleClass().add("stats-card");
        card.setMinWidth(0);
        card.setMaxWidth(Double.MAX_VALUE);
        return card;
    }

    private VBox createLineChartCard() {
        Label title = new Label("提交时间分布");
        title.getStyleClass().add("section-subtitle");
        Label subtitle = new Label("折线图");
        subtitle.getStyleClass().addAll("muted", "stats-chart-subtitle");
        Pane spacer = new Pane();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox granularityBar = new HBox();
        granularityBar.getStyleClass().add("stats-granularity-bar");
        granularityBar.setAlignment(Pos.CENTER_RIGHT);
        for (TimeGranularity granularity : TimeGranularity.values()) {
            ToggleButton btn = new ToggleButton(granularity.label());
            btn.setToggleGroup(granularityGroup);
            btn.getStyleClass().add("stats-granularity-button");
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

        HBox header = new HBox(8, title, subtitle, spacer, granularityBar);
        header.setAlignment(Pos.CENTER_LEFT);

        configureIntegerAxis(lineYAxis);
        lineXAxis.setAnimated(false);
        lineXAxis.setAutoRanging(false);
        lineXAxis.setMinorTickVisible(false);
        lineXAxis.setTickLabelGap(4);

        lineChart.setAnimated(false);
        lineChart.setLegendVisible(false);
        lineChart.setMinWidth(0);
        lineChart.setPrefHeight(300);
        lineChart.setMinHeight(240);
        lineChart.getStyleClass().add("stats-line-chart");
        VBox.setVgrow(lineChart, Priority.ALWAYS);

        VBox card = new VBox(8, header, lineChart);
        card.getStyleClass().add("stats-card");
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
        axis.setTickLabelFormatter(new StringConverter<>() {
            @Override
            public String toString(Number value) {
                if (value == null) {
                    return "";
                }
                double d = value.doubleValue();
                if (Math.abs(d - Math.rint(d)) > 1e-6) {
                    return "";
                }
                return StatsChartFormat.formatInteger(Math.round(d));
            }

            @Override
            public Number fromString(String text) {
                return 0;
            }
        });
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
            point.nodeProperty().addListener((obs, prev, node) -> {
                if (node != null) {
                    decorateBarNode(node, bar);
                }
            });
            series.getData().add(point);
        }

        applyYAxisScale(barYAxis, maxCount);
        barXAxis.setCategories(FXCollections.observableArrayList(categories));
        barChart.getData().setAll(List.of(series));
        for (int i = 0; i < series.getData().size(); i++) {
            Node node = series.getData().get(i).getNode();
            if (node != null) {
                decorateBarNode(node, bars.get(i));
            }
        }
    }

    private static void decorateBarNode(Node node, StatsService.AuthorBar bar) {
        node.getStyleClass().remove("stats-bar-other");
        if (bar.other()) {
            node.getStyleClass().add("stats-bar-other");
        }
        Tooltip tooltip = new Tooltip(barTooltipText(bar));
        tooltip.setShowDelay(Duration.millis(150));
        Tooltip.install(node, tooltip);

        if (node instanceof StackPane stack) {
            Label countLabel = new Label(StatsChartFormat.formatInteger(bar.commitCount()));
            countLabel.getStyleClass().add("stats-bar-value");
            countLabel.setMouseTransparent(true);
            countLabel.setMinWidth(Region.USE_PREF_SIZE);
            StackPane.setAlignment(countLabel, Pos.TOP_CENTER);
            countLabel.setTranslateY(-18);
            stack.getChildren().setAll(countLabel);
        }
    }

    private static String barTooltipText(StatsService.AuthorBar bar) {
        String count = StatsChartFormat.formatInteger(bar.commitCount());
        String pct = StatsChartFormat.formatPercent(bar.sharePercent());
        if (bar.other()) {
            return "其他（合并 " + bar.mergedAuthorCount() + " 位作者）：" + count + " 次（" + pct + "）";
        }
        if (!bar.label().equals(bar.displayName()) && bar.email() != null && !bar.email().isEmpty()) {
            return bar.displayName() + " <" + bar.email() + ">：" + count + " 次（" + pct + "）";
        }
        return bar.displayName() + "：" + count + " 次（" + pct + "）";
    }

    private void renderTimelineChart(StatsService.Report report, TimeGranularity granularity) {
        List<StatsService.TimeBucket> buckets = report.timeline(granularity);
        if (buckets.isEmpty()) {
            lineChart.getData().clear();
            lineXAxis.setLowerBound(0);
            lineXAxis.setUpperBound(1);
            lineXAxis.setTickUnit(1);
            applyYAxisScale(lineYAxis, 0);
            return;
        }

        boolean multiYear = buckets.get(0).startDate().getYear()
                != buckets.get(buckets.size() - 1).startDate().getYear();
        int stride = StatsChartFormat.tickLabelStride(buckets.size());
        Map<Integer, String> axisDisplayLabels = new HashMap<>(buckets.size() * 2);
        int maxCount = 0;

        XYChart.Series<Number, Number> series = new XYChart.Series<>();
        for (int i = 0; i < buckets.size(); i++) {
            StatsService.TimeBucket bucket = buckets.get(i);
            maxCount = Math.max(maxCount, bucket.commitCount());
            axisDisplayLabels.put(i, StatsChartFormat.formatAxisLabel(granularity, bucket.startDate(), multiYear));

            XYChart.Data<Number, Number> point = new XYChart.Data<>(i, bucket.commitCount());
            String tooltipText = StatsChartFormat.formatBucketTooltip(granularity, bucket);
            point.nodeProperty().addListener((obs, prev, node) -> {
                if (node != null) {
                    installLinePointTooltip(node, tooltipText);
                }
            });
            series.getData().add(point);
        }

        lineXAxis.setTickLabelFormatter(new StringConverter<>() {
            @Override
            public String toString(Number value) {
                if (value == null) {
                    return "";
                }
                double d = value.doubleValue();
                if (Math.abs(d - Math.rint(d)) > 1e-6) {
                    return "";
                }
                int index = (int) Math.round(d);
                return axisDisplayLabels.getOrDefault(index, "");
            }

            @Override
            public Number fromString(String text) {
                return 0;
            }
        });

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
        lineChart.setCreateSymbols(buckets.size() <= 120);
        lineChart.getData().setAll(List.of(series));
        for (int i = 0; i < series.getData().size(); i++) {
            Node node = series.getData().get(i).getNode();
            if (node != null) {
                installLinePointTooltip(node, StatsChartFormat.formatBucketTooltip(granularity, buckets.get(i)));
            }
        }
    }

    private static void installLinePointTooltip(Node node, String text) {
        Tooltip tooltip = new Tooltip(text);
        tooltip.setShowDelay(Duration.millis(120));
        Tooltip.install(node, tooltip);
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
        emptyStateBox.setPadding(new Insets(48, 24, 48, 24));
        emptyStateBox.getStyleClass().addAll("stats-card", "stats-empty-card");
        emptyStateBox.getChildren().addAll(emptyTitle, emptyHint, resetLink);
    }

    private void showEmptyState(boolean emptyRepository) {
        chartsGrid.setVisible(false);
        chartsGrid.setManaged(false);
        emptyStateBox.setVisible(true);
        emptyStateBox.setManaged(true);

        if (emptyRepository) {
            emptyTitle.setText("该仓库还没有任何提交");
            emptyHint.setText("可以先在命令行中完成第一次提交（git add、git commit），再回到这里按 F5 刷新。");
            resetLink.setVisible(false);
            resetLink.setManaged(false);
        } else {
            emptyTitle.setText("没有符合条件的提交");
            emptyHint.setText("当前筛选条件下没有匹配到任何提交记录，可以调整筛选条件或重置筛选。");
            resetLink.setVisible(true);
            resetLink.setManaged(true);
        }
    }

    private void showCharts() {
        emptyStateBox.setVisible(false);
        emptyStateBox.setManaged(false);
        chartsGrid.setVisible(true);
        chartsGrid.setManaged(true);
    }

    private HBox createFooter() {
        Label disclaimer = new Label(DISCLAIMER_TEXT);
        disclaimer.getStyleClass().addAll("muted", "stats-disclaimer");
        disclaimer.setWrapText(true);
        HBox.setHgrow(disclaimer, Priority.ALWAYS);

        Button helpButton = new Button("作者口径说明 (?)");
        helpButton.getStyleClass().add("stats-help-button");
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
        footer.getStyleClass().add("stats-footer");
        return footer;
    }

    private void updateResponsiveLayout(double viewportWidth) {
        if (viewportWidth <= 0) {
            return;
        }
        boolean narrowCards = viewportWidth < CARDS_WIDE_MIN_WIDTH;
        if (!Boolean.valueOf(narrowCards).equals(compactCards)) {
            compactCards = narrowCards;
            relayoutCards(narrowCards);
        }

        boolean narrowCharts = viewportWidth < CHARTS_WIDE_MIN_WIDTH;
        if (!Boolean.valueOf(narrowCharts).equals(compactCharts)) {
            compactCharts = narrowCharts;
            relayoutCharts(narrowCharts);
        }
    }

    private void relayoutCards(boolean twoColumns) {
        cardsGrid.getChildren().clear();
        cardsGrid.getColumnConstraints().clear();
        int cols = twoColumns ? 2 : 4;
        for (int i = 0; i < cols; i++) {
            ColumnConstraints cc = new ColumnConstraints();
            cc.setPercentWidth(100.0 / cols);
            cc.setHgrow(Priority.ALWAYS);
            cardsGrid.getColumnConstraints().add(cc);
        }
        for (int i = 0; i < overviewCards.size(); i++) {
            int col = i % cols;
            int row = i / cols;
            cardsGrid.add(overviewCards.get(i), col, row);
        }
    }

    private void relayoutCharts(boolean stacked) {
        chartsGrid.getChildren().clear();
        chartsGrid.getColumnConstraints().clear();
        if (stacked) {
            ColumnConstraints cc = new ColumnConstraints();
            cc.setPercentWidth(100);
            cc.setHgrow(Priority.ALWAYS);
            chartsGrid.getColumnConstraints().add(cc);
            chartsGrid.add(barCard, 0, 0);
            chartsGrid.add(lineCard, 0, 1);
        } else {
            for (int i = 0; i < 2; i++) {
                ColumnConstraints cc = new ColumnConstraints();
                cc.setPercentWidth(50);
                cc.setHgrow(Priority.ALWAYS);
                chartsGrid.getColumnConstraints().add(cc);
            }
            chartsGrid.add(barCard, 0, 0);
            chartsGrid.add(lineCard, 1, 0);
        }
    }

    private record DateScopeKey(DateRange dateRange, LocalDate from, LocalDate to) {
    }
}
