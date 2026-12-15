package edu.pbl.gitviz.delivery;

import edu.pbl.gitviz.model.ActiveTab;
import edu.pbl.gitviz.model.AppSettings;
import edu.pbl.gitviz.model.CommitBookmark;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.FilterPreset;
import edu.pbl.gitviz.model.RangeType;
import edu.pbl.gitviz.model.RepositoryRecord;
import edu.pbl.gitviz.model.WindowState;
import edu.pbl.gitviz.persistence.DataDirectory;
import edu.pbl.gitviz.service.BookmarkEntry;
import edu.pbl.gitviz.service.BookmarkService;
import edu.pbl.gitviz.service.CacheStatus;
import edu.pbl.gitviz.service.CommitFilter;
import edu.pbl.gitviz.service.DiffService;
import edu.pbl.gitviz.service.ErrorType;
import edu.pbl.gitviz.service.FilterCriteria;
import edu.pbl.gitviz.service.FilterPresetService;
import edu.pbl.gitviz.service.FilterSnapshot;
import edu.pbl.gitviz.service.FilterState;
import edu.pbl.gitviz.service.OpenFailure;
import edu.pbl.gitviz.service.PersistenceService;
import edu.pbl.gitviz.service.RepositoryLoader;
import edu.pbl.gitviz.service.RepositoryRegistry;
import edu.pbl.gitviz.service.RepositoryRemovalService;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.service.SettingsService;
import edu.pbl.gitviz.service.StatsService;
import edu.pbl.gitviz.service.TimeDisplay;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitService;
import edu.pbl.gitviz.testutil.TestRepo;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * #21 交付走查的可复现脚本：用服务层与真实本地文件走一遍 §2.3.4 的四个典型场景、
 * 开题第七章验收标准 1–5 与 Windows 中文路径/中文提交说明，并逐项打印 PASS / FAIL。
 *
 * <p>不依赖界面，类名不以 Test 结尾，surefire 不会运行它。数据目录在目标目录内的临时路径，
 * 不触碰真实的 {@code ~/.gitviz}。运行方式见 docs/delivery/acceptance-report.md。
 */
public final class DeliveryWalkthrough {

    private static final List<String> FAILURES = new ArrayList<>();
    private static int passed;

    private DeliveryWalkthrough() {
    }

    public static void main(String[] args) throws Exception {
        Path base = Path.of(args.length > 0 ? args[0] : "target/验收演示/完整走查").toAbsolutePath().normalize();
        deleteTree(base);
        Files.createDirectories(base);
        System.out.println("走查根目录（中文路径）: " + base);

        TestRepo repo = buildChineseRepository(base);
        Path dataRoot = base.resolve("用户数据").resolve(".gitviz");
        Path cacheRoot = new DataDirectory(dataRoot).cacheDirectory();
        Clock clock = Clock.systemDefaultZone();

        // 必须放在 GitViz 仓库工作区之外：放在 target 下会被 git 向上发现 GitViz 自己的 .git，变成有效仓库
        Path notGit = Files.createTempDirectory("gitviz-walkthrough-notgit-");
        Files.writeString(notGit.resolve("说明.txt"), "普通文档目录\n");
        Path dataBefore = dataRoot.resolve("repositories.json");

        // ---------------------------------------------------------------- 场景一：首次使用
        System.out.println("\n== 场景一：首次使用（全量构建 + 筛选 + 统计 + 差异 + 书签 + 方案） ==");
        RepositoryRecord record;
        try (PersistenceService persistence = PersistenceService.open(dataRoot, clock);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence);
             SettingsService settings = SettingsService.open(persistence)) {
            BookmarkService bookmarks = BookmarkService.open(persistence, registry);
            FilterPresetService presets = FilterPresetService.open(persistence, registry);
            RepositoryLoader loader = registry.newLoader(new GitService());

            // 场景三：选错目录（打开非 Git 目录）
            System.out.println("\n-- 场景三：选错目录 --");
            try {
                loader.load(notGit);
                check("选错目录应失败并给出明确提示", false);
            } catch (OpenFailure failure) {
                check("选错目录失败类型为 NOT_A_REPOSITORY: " + failure.info().type(),
                        failure.info().type() == ErrorType.NOT_A_REPOSITORY);
                check("P9 文案为初学者可读的中文: " + failure.info().title(),
                        failure.info().title().contains("Git 仓库") && failure.info().message() != null
                                && !failure.info().message().isBlank());
                check("失败后没有留下仓库记录", registry.recentRepositories().isEmpty());
                check("失败后 repositories.json 未被创建", Files.notExists(dataBefore));
                check("失败后没有留下缓存目录", !Files.exists(cacheRoot) || isEmptyDirectory(cacheRoot));
            }
            try {
                loader.load(base.resolve("不存在的仓库"));
                check("无效路径应失败", false);
            } catch (OpenFailure failure) {
                check("无效路径失败类型为 PATH_MISSING: " + failure.info().type(),
                        failure.info().type() == ErrorType.PATH_MISSING);
            }

            // 场景一：(2) 首次全量打开
            RepositorySession first = loader.load(repo.root());
            record = first.record();
            check("首次打开执行全量构建: " + first.cacheStatus().describe(),
                    first.cacheStatus().kind() == CacheStatus.Kind.FULL_BUILD && first.statsReady());
            check("首次打开读到全部提交，中文提交说明原样保留",
                    first.commitCount() == 15 && first.commits().stream().anyMatch(c -> c.subject().equals("修复空输入时的解析异常")));
            check("仓库路径含中文（Windows 中文路径）: " + first.repoRoot(), containsChinese(first.repoRoot().toString()));
            registry.recordOpened(record);

            // 场景一：(4) 筛选（作者 + 时间 + 关键词（且））
            LocalDate today = LocalDate.of(2026, 12, 15);
            TimeDisplay display = TimeDisplay.defaults();
            FilterState state = new FilterState();
            state.authorEmails().add("zhangming@example.com");
            state.keywordProperty().set("筛选");
            FilterCriteria criteria = state.criteria(today);
            List<CommitRecord> filtered = CommitFilter.matching(first.commits(), criteria, display);
            check("按作者 + 关键词筛选得到预期提交: " + filtered.size() + " 条",
                    filtered.size() == 2 && filtered.stream().allMatch(c -> c.subject().contains("筛选")));
            FilterCriteria byDate = new FilterCriteria(Set.of(), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), false, "");
            List<CommitRecord> december = CommitFilter.matching(first.commits(), byDate, display);
            check("按时间范围筛选（2026-12）得到预期提交: " + december.size() + " 条",
                    december.size() == 6 && december.stream().allMatch(c -> display.displayDate(c)
                            .map(d -> d.getYear() == 2026 && d.getMonthValue() == 12).orElse(false)));
            // 场景一：(7) 点"重置"恢复全部条件（§2.2.2 ③）
            state.reset();
            List<CommitRecord> afterReset = CommitFilter.matching(first.commits(), state.criteria(today), display);
            check("点重置后恢复全部条件: " + afterReset.size() + " 条",
                    state.criteria(today).isAll()
                            && afterReset.size() == CommitFilter.matching(first.commits(), FilterCriteria.all(), display).size());

            // 场景一：(4) 统计
            StatsService.Report report = StatsService.summarize(first.commits(), FilterCriteria.all(), display);
            check("P4 统计：作者柱状图数据 " + report.authorBars().size() + " 位、时间分布 "
                            + report.timeline(report.recommendedGranularity()).size() + " 个时间桶",
                    report.authorBars().size() == 3 && !report.timeline(report.recommendedGranularity()).isEmpty()
                            && report.totalCommits() > 0);

            // 场景一：(5) 提交差异
            CommitRecord target = first.commits().stream()
                    .filter(c -> !c.fileChanges().isEmpty())
                    .filter(c -> c.subject().equals("完善收支记录的组合筛选"))
                    .findFirst().orElseThrow();
            DiffService diffService = new DiffService(new GitService());
            var diff = diffService.readFileDiff(repo.root(), target.hash(), target.fileChanges().get(0),
                    new CancellationToken());
            check("P5 能读到文件清单与文本差异（" + target.fileChanges().size() + " 个文件）",
                    !target.fileChanges().isEmpty() && diff != null);

            // 场景一：(6) 书签与笔记
            CommitBookmark draft = bookmarks.draftFor(record.repoId(), target);
            BookmarkService.SaveResult savedBookmark = bookmarks.saveEdits(draft, "先按作者和时间缩小范围，再在结果里看统计与差异。", List.of("筛选", "复习"));
            check("书签与笔记保存成功并排队写盘", savedBookmark.persisted());
            check("书签在本次会话中有效", bookmarks.entries(record.repoId(), first).stream().allMatch(BookmarkEntry::valid));

            // 场景一：(7) 保存筛选方案并设为默认
            FilterSnapshot snapshot = new FilterSnapshot(List.of("zhangming@example.com"), RangeType.LAST_30_DAYS,
                    null, null, null, false);
            FilterPresetService.SaveResult savedPreset = presets.save(new FilterPresetService.SaveRequest(
                    record.repoId(), "张明近 30 天", snapshot, false, true));
            check("筛选方案保存成功并设为默认: " + savedPreset.preset().name(), savedPreset.persisted() && savedPreset.isDefault());
            check("设置记录默认方案引用", registry.setDefaultPreset(record.repoId(), savedPreset.preset().presetId()).isPresent());

            // 场景一：(8) 关闭窗口：保存窗口状态与当前子页
            AppSettings savedSettings = settings.settings().withWindow(new WindowState(120.0, 80.0, 1100, 700, false, 0.6));
            settings.save(savedSettings);
            registry.updateLastActiveTab(record.repoId(), ActiveTab.STATS);
            waitForContent(dataRoot.resolve("repositories.json"), record.repoId());
            waitForContent(dataRoot.resolve("bookmarks.json"), record.repoId());
            waitForContent(dataRoot.resolve("filter_presets.json"), record.repoId());
            waitForContent(dataRoot.resolve("settings.json"), "1100");

            // 缓存文件检查（CSV UTF-8 BOM、中文内容、体积）
            Path cacheDir = cacheRoot.resolve(record.repoId());
            Path commitsCsv = cacheDir.resolve("commits.csv");
            Path changesCsv = cacheDir.resolve("file_changes.csv");
            byte[] commitsBytes = Files.readAllBytes(commitsCsv);
            String commitsText = new String(commitsBytes, StandardCharsets.UTF_8);
            String changesText = Files.readString(changesCsv, StandardCharsets.UTF_8);
            check("commits.csv 带 UTF-8 BOM 且中文提交说明未乱码",
                    commitsBytes.length >= 3 && (commitsBytes[0] & 0xFF) == 0xEF && (commitsBytes[1] & 0xFF) == 0xBB
                            && (commitsBytes[2] & 0xFF) == 0xBF && commitsText.contains("修复空输入时的解析异常"));
            check("file_changes.csv 中文路径未乱码", changesText.contains("docs/需求说明.md"));
            check("缓存三个文件齐全（meta.json 最后落盘）",
                    Files.exists(cacheDir.resolve("meta.json")) && Files.exists(commitsCsv) && Files.exists(changesCsv));
            long cacheBytes = cacheSize(cacheDir);
            System.out.println("    小仓库缓存体积: " + cacheBytes + " 字节");

        }

        // ---------------------------------------------------------------- 场景二：一周后再次打开
        System.out.println("\n== 场景二：一周后再次打开同一仓库 ==");
        try (PersistenceService persistence = PersistenceService.open(dataRoot, clock);
             RepositoryRegistry registry = RepositoryRegistry.open(persistence);
             SettingsService settings = SettingsService.open(persistence)) {
            BookmarkService bookmarks = BookmarkService.open(persistence, registry);
            FilterPresetService presets = FilterPresetService.open(persistence, registry);
            RepositoryRemovalService removal = new RepositoryRemovalService(registry, bookmarks, presets);
            RepositoryLoader loader = registry.newLoader(new GitService());

            check("重新启动后设置恢复窗口位置与尺寸",
                    settings.settings().window().equals(new WindowState(120.0, 80.0, 1100, 700, false, 0.6)));
            RepositoryRecord beforeOpen = registry.recentRepositories().stream()
                    .filter(r -> r.repoId() != null && r.displayName() != null)
                    .findFirst().orElseThrow();
            check("上次停留子页恢复为 STATS（P4）", beforeOpen.lastActiveTab() == ActiveTab.STATS);
            check("默认筛选方案恢复", presets.defaultPresetFor(beforeOpen.repoId()).isPresent());
            RepositorySession hit = loader.load(repo.root());
            RepositoryRecord reopened = hit.record();
            check("再次打开命中缓存: " + hit.cacheStatus().describe(), hit.cacheStatus().kind() == CacheStatus.Kind.HIT);
            check("缓存命中时直接统计就绪且提交数一致", hit.statsReady() && hit.commitCount() == 15);
            registry.recordOpened(reopened);
            check("默认方案自动应用（1 位作者、近 30 天）", applyDefaultPreset(presets, hit).authorEmails().size() == 1);
            List<BookmarkEntry> entries = bookmarks.entries(reopened.repoId(), hit);
            check("书签仍在且仍然有效", entries.size() == 1 && entries.get(0).valid()
                    && entries.get(0).bookmark().note().contains("先按作者和时间"));

            // 新增 2 次提交 → 增量打开
            repo.author("张明", "zhangming@example.com").at("2026-12-15T09:00:00+08:00")
                    .write("src/main/java/example/report/TextTable.java",
                            "package example.report;\n\npublic class TextTable {\n"
                                    + "    public String header(String... columns) {\n"
                                    + "        return String.join(\" | \", columns);\n    }\n}\n")
                    .commit("新增表格输出工具");
            repo.author("李华", "lihua@example.com").at("2026-12-15T10:30:00+08:00")
                    .write("docs/需求说明.md", "# 需求说明\n\n- 记录每一笔收支\n- 按分类汇总\n- 导出 CSV\n- 月度预算提醒\n- 空仓库与空输入要有明确提示\n- 支持按金额区间筛选\n")
                    .commit("补充金额区间筛选说明");
            RepositorySession incremental = loader.load(repo.root());
            check("HEAD 前进后增量更新: " + incremental.cacheStatus().describe(),
                    incremental.cacheStatus().kind() == CacheStatus.Kind.INCREMENTAL
                            && "已增量更新 2 条".equals(incremental.cacheStatus().describe()));
            check("增量后提交数为 17", incremental.commitCount() == 17);

            // 与全新全量构建对比，确认增量缓存结果与全量一致
            Path freshData = base.resolve("全新数据目录").resolve(".gitviz");
            List<CommitRecord> freshCommits;
            try (PersistenceService p2 = PersistenceService.open(freshData, clock);
                 RepositoryRegistry r2 = RepositoryRegistry.open(p2)) {
                freshCommits = r2.newLoader(new GitService()).load(repo.root()).commits();
            }
            check("增量更新结果与全新全量构建逐条一致", freshCommits.equals(incremental.commits()));

            // 写好第二条书签后改写历史，确认转到全量构建且书签变为失效
            CommitRecord toRewrite = incremental.commits().get(0);
            CommitBookmark draft2 = bookmarks.draftFor(reopened.repoId(), toRewrite);
            bookmarks.saveEdits(draft2, "这条笔记在 rebase 之后应保留", List.of("待复查"));
            waitForContent(dataRoot.resolve("bookmarks.json"), "待复查");
            repo.amendMessage("改写后的提交说明");
            RepositorySession rewritten = loader.load(repo.root());
            check("历史改写后转为全量构建: " + rewritten.cacheStatus().describe(),
                    rewritten.cacheStatus().kind() == CacheStatus.Kind.FULL_BUILD
                            && rewritten.commits().stream().anyMatch(c -> c.subject().equals("改写后的提交说明")));
            List<BookmarkEntry> afterRewrite = bookmarks.entries(reopened.repoId(), rewritten);
            check("被改写提交的书签变为已失效且保留笔记快照",
                    afterRewrite.stream().anyMatch(e -> !e.valid() && e.bookmark().note().contains("rebase 之后应保留")
                            && e.bookmark().subjectSnapshot().equals("补充金额区间筛选说明")));

            // 场景四：维护最近仓库列表——保留书签与方案 → 归档并删缓存 → 再次打开恢复 → 一并删除
            System.out.println("\n== 场景四：维护最近仓库列表 ==");
            final String rid = reopened.repoId();
            RepositoryRecord current = registry.findById(rid).orElseThrow();
            RepositoryRemovalService.InUse inUse = removal.inspect(current);
            check("移除前统计关联数据: 书签 " + inUse.bookmarkCount() + "、方案 " + inUse.presetCount()
                            + "、缓存 " + inUse.cacheBytes() + " 字节",
                    inUse.bookmarkCount() == 2 && inUse.presetCount() == 1 && inUse.cacheBytes() > 0);
            RepositoryRemovalService.Result archived = removal.remove(current,
                    RepositoryRemovalService.Mode.KEEP_USER_DATA);
            check("保留书签与方案：记录归档、缓存删除",
                    archived.archived() && archived.cacheRemoved()
                            && Files.notExists(cacheRoot.resolve(rid)));
            check("归档记录不出现在最近列表", registry.recentRepositories().stream()
                    .noneMatch(r -> r.repoId().equals(rid)));
            check("归档后书签与方案保留", bookmarks.forRepository(rid).size() == 2
                    && presets.forRepository(rid).size() == 1);
            waitForContent(dataRoot.resolve("repositories.json"), "\"archived\": true");

            RepositorySession reopenedArchived = loader.load(repo.root());
            registry.recordOpened(reopenedArchived.record());
            check("重新打开归档仓库后记录取消归档且书签方案仍在: archived="
                            + registry.findById(rid).orElseThrow().archived(),
                    !registry.findById(rid).orElseThrow().archived()
                            && bookmarks.forRepository(rid).size() == 2
                            && presets.forRepository(rid).size() == 1);
            RepositoryRemovalService.Result deleted = removal.remove(current,
                    RepositoryRemovalService.Mode.DELETE_USER_DATA);
            check("一并删除：书签 " + deleted.bookmarksRemoved() + "、方案 " + deleted.presetsRemoved()
                            + "、记录与缓存均已删除",
                    deleted.bookmarksRemoved() == 2 && deleted.presetsRemoved() == 1
                            && deleted.recordRemoved() && deleted.cacheRemoved());
            check("删除后没有孤儿书签或方案", registry.findById(current.repoId()).isEmpty()
                    && bookmarks.forRepository(current.repoId()).isEmpty()
                    && presets.forRepository(current.repoId()).isEmpty());
        }

        // 非 Git 目录建在系统临时目录里，走完即清理
        deleteTree(notGit);

        System.out.println("\n== 走查汇总 ==");
        System.out.println("通过 " + passed + " 项，失败 " + FAILURES.size() + " 项");
        for (String failure : FAILURES) {
            System.out.println("  FAIL: " + failure);
        }
        if (!FAILURES.isEmpty()) {
            System.exit(1);
        }
    }

    private static FilterCriteria applyDefaultPreset(FilterPresetService presets, RepositorySession session) {
        Optional<FilterPreset> preset = presets.defaultPresetFor(session.record().repoId());
        FilterState state = new FilterState();
        if (preset.isPresent()) {
            presets.apply(preset.get(), session.authors(), state);
        }
        return state.criteria(LocalDate.of(2026, 12, 15));
    }

    /**
     * 走查用的简化演示仓库（15 条提交）。截图工具 {@link ScreenshotApp} 另造一个 23 条提交的演示仓库，
     * 两者的文件与时间线不同、各自独立维护，不共用构造代码。
     */
    private static TestRepo buildChineseRepository(Path base) {
        TestRepo repo = TestRepo.init(base);
        repo.author("张明", "zhangming@example.com").at("2026-11-01T09:00:00+08:00")
                .write("README.md", "# 记账本\n")
                .write("src/main/java/example/Main.java", "package example;\n\npublic class Main {\n}\n")
                .commit("初始化项目");
        repo.author("李华", "lihua@example.com").at("2026-11-03T10:00:00+08:00")
                .write("src/main/java/example/model/Record.java",
                        "package example.model;\n\npublic record Record(String category, long cents, String note) {\n}\n")
                .commit("新增收支记录模型");
        repo.author("王芳", "wangfang@example.com").at("2026-11-05T11:00:00+08:00")
                .write("docs/需求说明.md", "# 需求说明\n\n- 记录每一笔收支\n- 按分类汇总\n- 导出 CSV\n")
                .commit("补充需求说明文档");
        repo.author("张明", "zhangming@example.com").at("2026-11-08T14:00:00+08:00")
                .write("src/main/java/example/store/RecordStore.java",
                        "package example.store;\n\nimport example.model.Record;\nimport java.util.ArrayList;\nimport java.util.List;\n\n"
                                + "public class RecordStore {\n    private final List<Record> records = new ArrayList<>();\n\n"
                                + "    public void add(Record record) {\n        records.add(record);\n    }\n}\n")
                .commit("实现内存记录存储");
        repo.author("李华", "lihua@example.com").at("2026-11-11T15:00:00+08:00")
                .write("src/main/java/example/cli/CommandParser.java",
                        "package example.cli;\n\npublic class CommandParser {\n"
                                + "    public String[] parse(String line) {\n        return line.trim().split(\"\\\\s+\");\n    }\n}\n")
                .commit("支持解析命令行输入");
        repo.author("李华", "lihua@example.com").at("2026-11-15T16:00:00+08:00")
                .write("src/main/java/example/cli/CommandParser.java",
                        "package example.cli;\n\npublic class CommandParser {\n"
                                + "    public String[] parse(String line) {\n"
                                + "        if (line == null || line.isBlank()) {\n            return new String[0];\n        }\n"
                                + "        return line.trim().split(\"\\\\s+\");\n    }\n}\n")
                .commit("修复空输入时的解析异常");
        repo.author("王芳", "wangfang@example.com").at("2026-11-20T10:00:00+08:00")
                .write("src/main/java/example/report/SummaryReport.java",
                        "package example.report;\n\nimport example.model.Record;\nimport java.util.List;\n\n"
                                + "public class SummaryReport {\n    public String render(List<Record> records) {\n"
                                + "        return \"共 \" + records.size() + \" 笔\";\n    }\n}\n")
                .commit("添加汇总报表");
        repo.author("张明", "zhangming@example.com").at("2026-11-25T09:30:00+08:00")
                .write("src/main/java/example/service/FilterEngine.java",
                        "package example.service;\n\nimport example.model.Record;\nimport java.util.ArrayList;\n"
                                + "import java.util.List;\n\npublic class FilterEngine {\n"
                                + "    public List<Record> matching(List<Record> records, String category) {\n"
                                + "        List<Record> result = new ArrayList<>();\n"
                                + "        for (Record r : records) {\n"
                                + "            if (category == null || r.category().equals(category)) {\n"
                                + "                result.add(r);\n            }\n        }\n"
                                + "        return result;\n    }\n}\n")
                .commit("添加记录筛选引擎");
        repo.author("王芳", "wangfang@example.com").at("2026-12-05T11:20:00+08:00")
                .write("src/main/java/example/service/BudgetService.java",
                        "package example.service;\n\nimport example.model.Record;\nimport java.util.List;\n\n"
                                + "public class BudgetService {\n    private final long limit;\n\n"
                                + "    public BudgetService(long limit) {\n        this.limit = limit;\n    }\n\n"
                                + "    public boolean isOverBudget(List<Record> records) {\n"
                                + "        return records.stream().mapToLong(Record::cents).sum() > limit;\n    }\n}\n")
                .commit("添加月度预算提醒");
        repo.author("张明", "zhangming@example.com").at("2026-12-08T14:10:00+08:00")
                .write("src/main/java/example/service/FilterEngine.java",
                        "package example.service;\n\nimport example.model.Record;\nimport java.util.ArrayList;\n"
                                + "import java.util.List;\n\npublic class FilterEngine {\n"
                                + "    public List<Record> matching(List<Record> records, String category) {\n"
                                + "        List<Record> result = new ArrayList<>();\n"
                                + "        for (Record r : records) {\n"
                                + "            if (category == null || r.category().equals(category)) {\n"
                                + "                result.add(r);\n            }\n        }\n"
                                + "        return result;\n    }\n\n"
                                + "    public List<Record> matching(List<Record> records, String category, String keyword) {\n"
                                + "        // 先复用分类条件，再按备注做关键词匹配\n"
                                + "        List<Record> base = matching(records, category);\n"
                                + "        if (keyword == null || keyword.isBlank()) {\n            return base;\n        }\n"
                                + "        List<Record> result = new ArrayList<>();\n"
                                + "        for (Record r : base) {\n"
                                + "            if (r.note().contains(keyword)) {\n                result.add(r);\n            }\n        }\n"
                                + "        return result;\n    }\n}\n")
                .commit("完善收支记录的组合筛选");
        repo.author("李华", "lihua@example.com").at("2026-12-10T16:20:00+08:00")
                .write("src/main/java/example/cli/CommandParser.java",
                        "package example.cli;\n\npublic class CommandParser {\n"
                                + "    public String[] parse(String line) {\n"
                                + "        if (line == null || line.isBlank()) {\n            return new String[0];\n        }\n"
                                + "        return line.trim().split(\"\\\\s+\");\n    }\n\n"
                                + "    public String commandName(String[] parts) {\n"
                                + "        return parts.length == 0 ? \"\" : parts[0];\n    }\n}\n")
                .commit("命令行解析提取子命令");
        repo.author("张明", "zhangming@example.com").at("2026-12-12T10:15:00+08:00")
                .write("src/main/java/example/report/SummaryReport.java",
                        "package example.report;\n\nimport example.model.Record;\nimport java.util.LinkedHashMap;\n"
                                + "import java.util.List;\nimport java.util.Map;\n\npublic class SummaryReport {\n"
                                + "    public String render(List<Record> records) {\n"
                                + "        Map<String, Long> byCategory = new LinkedHashMap<>();\n"
                                + "        for (Record r : records) {\n"
                                + "            byCategory.merge(r.category(), r.cents(), Long::sum);\n        }\n"
                                + "        StringBuilder out = new StringBuilder(\"共 \" + records.size() + \" 笔\\n\");\n"
                                + "        byCategory.forEach((k, v) -> out.append(k).append(\": \").append(v / 100.0).append('\\n'));\n"
                                + "        return out.toString();\n    }\n}\n")
                .commit("汇总报表按分类输出金额");
        repo.author("王芳", "wangfang@example.com").at("2026-12-13T09:00:00+08:00")
                .branch("feature/export")
                .checkout("feature/export")
                .write("docs/导出说明.md", "# 导出说明\n\n导出的 CSV 使用 UTF-8 编码。\n")
                .commit("补充导出说明");
        repo.checkout("main");
        repo.author("张明", "zhangming@example.com").at("2026-12-13T11:00:00+08:00")
                .merge("feature/export", "合并导出说明分支");
        repo.author("李华", "lihua@example.com").at("2026-12-14T15:10:00+08:00")
                .write("src/main/java/example/cli/CommandParser.java",
                        "package example.cli;\n\npublic class CommandParser {\n"
                                + "    public String[] parse(String line) {\n"
                                + "        if (line == null || line.isBlank()) {\n            return new String[0];\n        }\n"
                                + "        return line.trim().split(\"\\\\s+\");\n    }\n\n"
                                + "    public String commandName(String[] parts) {\n"
                                + "        return parts.length == 0 ? \"\" : parts[0];\n    }\n\n"
                                + "    public boolean isBlank(String[] parts) {\n"
                                + "        return parts == null || parts.length == 0;\n    }\n}\n")
                .commit("修复空仓库打开时报错的问题");
        return repo;
    }

    private static void check(String description, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  [PASS] " + description);
        } else {
            FAILURES.add(description);
            System.out.println("  [FAIL] " + description);
        }
    }

    private static boolean containsChinese(String text) {
        return text.codePoints().anyMatch(cp -> cp >= 0x4E00 && cp <= 0x9FFF);
    }

    private static boolean isEmptyDirectory(Path dir) throws IOException {
        try (Stream<Path> list = Files.list(dir)) {
            return list.findAny().isEmpty();
        }
    }

    private static long cacheSize(Path dir) throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(Files::isRegularFile).mapToLong(p -> {
                try {
                    return Files.size(p);
                } catch (IOException e) {
                    return 0L;
                }
            }).sum();
        }
    }

    private static void waitForContent(Path file, String needle) throws Exception {
        long deadline = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < deadline) {
            if (Files.exists(file)) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                if (text.contains(needle)) {
                    return;
                }
            }
            Thread.sleep(50);
        }
        throw new IllegalStateException("等待写盘超时: " + file + " 包含 " + needle);
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.delete(p);
                } catch (IOException ignored) {
                    // 清理失败时后续步骤会给出明确错误
                }
            });
        }
    }
}
