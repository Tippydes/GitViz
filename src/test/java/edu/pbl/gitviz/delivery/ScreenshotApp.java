package edu.pbl.gitviz.delivery;

import edu.pbl.gitviz.model.AppSettings;
import edu.pbl.gitviz.model.CommitBookmark;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.model.StyleMode;
import edu.pbl.gitviz.model.Theme;
import edu.pbl.gitviz.model.ThemePalette;
import edu.pbl.gitviz.service.FilterState;
import edu.pbl.gitviz.service.RepositorySession;
import edu.pbl.gitviz.testutil.TestRepo;
import edu.pbl.gitviz.ui.AppContext;
import edu.pbl.gitviz.ui.MainWindow;
import javafx.animation.PauseTransition;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/**
 * #21 交付验证用的界面截图工具：驱动真实的 {@link MainWindow} 打开演示仓库，把各页面快照写为 PNG。
 *
 * <p>不是自动化测试（类名不含 Test），也不纳入 surefire。数据目录由工具自己隔离到输出目录下的
 * {@code home/.gitviz}（见 {@link #prepare(String[])}），不需要也不接受外部 {@code -Duser.home}，
 * 主类选 {@link ScreenshotLauncher}。
 *
 * <p>用法：{@code ScreenshotLauncher <demoBaseDir> <screenshotDir>}
 * 先在 demoBaseDir 里用 {@link TestRepo} 造一个中文路径、中文提交说明的演示仓库，再依次截取
 * P1 欢迎页、P3 提交历史、P3 筛选生效、P4 贡献统计、P5 提交差异、P6 书签笔记、带最近记录的 P1、
 * P9 错误提示与 P8 设置。
 */
public final class ScreenshotApp extends Application {

    private static Path repoPath;
    private static Path notGitPath;
    private static Path outputDir;

    private Stage stage;
    private AppContext context;
    private MainWindow window;
    private RepositorySession session;

    /** 入口由 {@link ScreenshotLauncher} 调用。 */
    public static void configure(Path repo, Path notGit, Path out) {
        repoPath = repo;
        notGitPath = notGit;
        outputDir = out;
    }

    /** 由 {@link ScreenshotLauncher} 在启动 JavaFX 之前调用：准备演示仓库与输出目录。 */
    public static void prepare(String[] args) throws Exception {
        if (args.length < 2) {
            throw new IllegalArgumentException("用法: <demoBaseDir> <screenshotDir>");
        }
        Path base = Path.of(args[0]).toAbsolutePath().normalize();
        Path out = Path.of(args[1]).toAbsolutePath().normalize();
        makeDemoRepository(base);
        // 必须放在 GitViz 仓库工作区之外：放在 target 下会被 git 向上发现 GitViz 自己的 .git，变成有效仓库
        Path notGit = Files.createTempDirectory("gitviz-notgit-");
        Files.writeString(notGit.resolve("说明.txt"), "这里只是存放文档的普通文件夹，不是 Git 仓库。\n");
        Files.createDirectories(out);
        // MainWindow 走 AppContext.createDefault()，数据目录固定是 user.home/.gitviz。这里无条件改写
        // user.home，绝不依赖调用方记得传 -Duser.home：漏传时程序会写用户真实数据并抢占 app.lock。
        // 目录归本工具所有，每次运行先清空：残留的 repositories.json / settings.json 会让程序恢复上次的
        // 子页与缓存状态，截出来的"P3"就不再是首次打开的 P3。
        Path home = out.resolve("home");
        deleteTree(home);
        Files.createDirectories(home);
        System.setProperty("user.home", home.toString());
        System.out.println("数据目录已隔离到: " + home.resolve(".gitviz"));
        configure(base.resolve("repo"), notGit, out);
    }

    @Override
    public void start(Stage primaryStage) throws Exception {
        this.stage = primaryStage;
        this.context = AppContext.createDefault();
        // 固定浅色标准风格，保证截图可复现
        context.applySettings(context.settings().withAppearance(
                Theme.LIGHT, StyleMode.STANDARD, ThemePalette.COBALT, AppSettings.DEFAULT_FONT_SIZE));
        this.window = new MainWindow(stage, context);
        window.show();

        sequence();
    }

    private void sequence() {
        after(600, () -> {
            snapshot("p1-welcome.png");
            try {
                Method load = MainWindow.class.getDeclaredMethod("load", Path.class, boolean.class);
                load.setAccessible(true);
                load.invoke(window, repoPath, true);
            } catch (ReflectiveOperationException e) {
                fail(e);
                return;
            }
            waitUntil(this::workspaceReady, this::captureWorkspace, 200);
        });
    }

    private boolean workspaceReady() {
        try {
            RepositorySession current = (RepositorySession) field(window, "session");
            if (current == null) {
                return false;
            }
            session = current;
            Object stage2Token = field(window, "stage2Token");
            return current.statsReady() && stage2Token == null;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private void captureWorkspace() {
        after(500, () -> {
            snapshot("p3-history.png");
            try {
                Object workspace = field(window, "workspaceView");
                // 验收标准 2（按作者或时间筛选）需要一张筛选生效的 P3 截图，截完立刻重置回"全部"
                FilterState filterState = (FilterState) field(workspace, "filterState");
                filterState.onlyAuthor("zhangming@example.com");
                filterState.keywordProperty().set("筛选");
                after(500, () -> {
                    snapshot("p3-filtered.png");
                    filterState.reset();
                    captureBookmarksAndStats(workspace);
                });
            } catch (ReflectiveOperationException e) {
                fail(e);
            }
        });
    }

    private void captureBookmarksAndStats(Object workspace) {
        // 给两条提交写书签，供 P6 截图与 P3 书签标记使用
        try {
            addBookmarks();
            Method setSession = workspace.getClass().getMethod("setSession",
                    RepositorySession.class, List.class, boolean.class);
            setSession.invoke(workspace, session,
                    context.registry().recentRepositories(context.settings().maxRecentRepos()), false);
            Method showStats = workspace.getClass().getMethod("showStats");
            showStats.invoke(workspace);
        } catch (ReflectiveOperationException e) {
            fail(e);
            return;
        }
        after(700, () -> {
            snapshot("p4-stats.png");
            openDetail();
        });
    }

    private void openDetail() {
        after(300, () -> {
            try {
                Object workspace = field(window, "workspaceView");
                workspace.getClass().getMethod("showHistory").invoke(workspace);
                CommitRecord target = session.commits().stream()
                        .filter(c -> !c.fileChanges().isEmpty())
                        .filter(c -> c.subject().contains("筛选"))
                        .findFirst()
                        .orElse(session.commits().stream().filter(c -> !c.fileChanges().isEmpty())
                                .findFirst().orElseThrow());
                List<String> hashes = session.commits().stream().map(CommitRecord::hash).toList();
                Method open = workspace.getClass().getDeclaredMethod("openCommitDetail", CommitRecord.class, List.class);
                open.setAccessible(true);
                open.invoke(workspace, target, hashes);
            } catch (ReflectiveOperationException | RuntimeException e) {
                fail(e);
                return;
            }
            after(1300, () -> {
                snapshot("p5-diff.png");
                try {
                    Object workspace = field(window, "workspaceView");
                    workspace.getClass().getMethod("showBookmarks").invoke(workspace);
                } catch (ReflectiveOperationException e) {
                    fail(e);
                    return;
                }
                after(500, () -> {
                    snapshot("p6-bookmarks.png");
                    try {
                        Method goHome = MainWindow.class.getDeclaredMethod("goHome");
                        goHome.setAccessible(true);
                        goHome.invoke(window);
                    } catch (ReflectiveOperationException e) {
                        fail(e);
                        return;
                    }
                    after(600, () -> {
                        snapshot("p1-welcome-recent.png");
                        // 场景三：选错目录 → P9 错误提示
                        try {
                            Method load = MainWindow.class.getDeclaredMethod("load", Path.class, boolean.class);
                            load.setAccessible(true);
                            load.invoke(window, notGitPath, true);
                        } catch (ReflectiveOperationException e) {
                            fail(e);
                            return;
                        }
                        after(1200, () -> {
                            snapshotDialog("p9-error.png", "打开仓库失败");
                            after(600, this::openSettingsDialog);
                        });
                    });
                });
            });
        });
    }

    private void addBookmarks() throws ReflectiveOperationException {
        String repoId = session.record().repoId();
        List<CommitRecord> commits = session.commits();
        CommitRecord first = commits.stream().filter(c -> c.subject().contains("筛选")).findFirst().orElse(commits.get(0));
        CommitBookmark draft = context.bookmarkService().draftFor(repoId, first);
        context.bookmarkService().saveEdits(draft, "先按作者和时间缩小范围，再在结果里看统计与差异。", List.of("筛选", "复习"));
        CommitRecord second = commits.stream().filter(c -> c.subject().contains("空仓库")).findFirst()
                .orElse(commits.size() > 3 ? commits.get(3) : commits.get(0));
        CommitBookmark draft2 = context.bookmarkService().draftFor(repoId, second);
        context.bookmarkService().saveEdits(draft2, "空仓库不是错误：进入 P3 显示空状态，不建缓存。", List.of("边界"));
    }

    private void openSettingsDialog() {
        // 先排快照（PauseTransition 在对话框的嵌套事件循环中仍会触发），再用 Platform.runLater 打开模态框：
        // showAndWait 不能在动画回调里调用，而且 invoke 会一直阻塞到对话框关闭
        after(900, () -> {
            snapshotDialog("p8-settings.png", "设置");
            finish();
        });
        Platform.runLater(() -> {
            try {
                Method open = MainWindow.class.getDeclaredMethod("openGeneralSettings");
                open.setAccessible(true);
                open.invoke(window);
            } catch (ReflectiveOperationException e) {
                fail(e);
            }
        });
    }

    private void snapshotDialog(String name, String expectedTitle) {
        Window dialog = Window.getWindows().stream()
                .filter(w -> w != stage && w.isShowing())
                .findFirst()
                .orElse(null);
        if (dialog == null) {
            fail(new IllegalStateException("没有找到对话框窗口: " + name + "（期望标题: " + expectedTitle + "）"));
            return;
        }
        String title = dialog instanceof Stage dialogStage ? dialogStage.getTitle() : null;
        if (!expectedTitle.equals(title)) {
            fail(new IllegalStateException("对话框标题不符合预期: " + name + "，期望“" + expectedTitle + "”，实际“" + title + "”"));
            return;
        }
        try {
            WritableImage image = dialog.getScene().snapshot(null);
            writePng(image, name);
            System.out.println("对话框标题: " + title);
        } finally {
            dialog.hide();
        }
    }

    private void writePng(WritableImage image, String name) {
        try {
            int width = (int) image.getWidth();
            int height = (int) image.getHeight();
            BufferedImage buffered = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            int[] row = new int[width];
            for (int y = 0; y < height; y++) {
                image.getPixelReader().getPixels(0, y, width, 1,
                        PixelFormat.getIntArgbInstance(), row, 0, width);
                buffered.setRGB(0, y, width, 1, row, 0, width);
            }
            Path file = outputDir.resolve(name);
            ImageIO.write(buffered, "png", file.toFile());
            System.out.println("已保存截图: " + file + " (" + width + "x" + height + ")");
            System.out.flush();
        } catch (IOException e) {
            fail(e);
        }
    }

    private void snapshot(String name) {
        try {
            writePng(stage.getScene().snapshot(null), name);
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    private void waitUntil(BooleanSupplier condition, Runnable then, int attempts) {
        if (condition.getAsBoolean()) {
            then.run();
            return;
        }
        if (attempts <= 0) {
            fail(new IllegalStateException("等待界面状态超时"));
            return;
        }
        after(150, () -> waitUntil(condition, then, attempts - 1));
    }

    private void after(int millis, Runnable action) {
        PauseTransition pause = new PauseTransition(Duration.millis(millis));
        pause.setOnFinished(event -> action.run());
        pause.play();
    }

    private void finish() {
        stage.hide();
        context.shutdown();
        deleteTree(notGitPath);
        Platform.exit();
    }

    /** 递归删除目录；只用于本工具自己创建的目录（演示仓库、隔离数据目录、系统临时目录里的非 Git 目录）。 */
    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.delete(p);
                } catch (IOException ignored) {
                    // 清理失败时后续步骤（git init、启动程序）会给出更明确的错误
                }
            });
        } catch (IOException ignored) {
            // 同上
        }
    }

    private static Object field(Object target, String name) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void fail(Throwable error) {
        error.printStackTrace();
        deleteTree(notGitPath);
        Platform.exit();
        System.exit(1);
    }

    /** 用 TestRepo 造一个带中文路径、中文提交说明、三个作者与多类文件的演示仓库。 */
    private static void makeDemoRepository(Path base) throws Exception {
        deleteTree(base);
        Files.createDirectories(base);
        TestRepo repo = TestRepo.init(base);
        repo.author("张明", "zhangming@example.com").at("2026-09-02T09:15:00+08:00")
                .write("README.md", "# 记账本\n\n课程实践小项目：记录日常收支。\n")
                .write("src/main/java/example/Main.java",
                        "package example;\n\npublic class Main {\n    public static void main(String[] args) {\n"
                                + "        System.out.println(\"记账本启动\");\n    }\n}\n")
                .commit("初始化项目骨架");

        repo.author("李华", "lihua@example.com").at("2026-09-05T14:20:00+08:00")
                .write("src/main/java/example/model/Record.java",
                        "package example.model;\n\npublic record Record(String category, long cents, String note) {\n}\n")
                .commit("新增收支记录模型");
        repo.author("张明", "zhangming@example.com").at("2026-09-08T10:05:00+08:00")
                .write("src/main/java/example/store/RecordStore.java",
                        "package example.store;\n\nimport example.model.Record;\nimport java.util.ArrayList;\n"
                                + "import java.util.List;\n\npublic class RecordStore {\n"
                                + "    private final List<Record> records = new ArrayList<>();\n\n"
                                + "    public void add(Record record) {\n        records.add(record);\n    }\n\n"
                                + "    public List<Record> all() {\n        return List.copyOf(records);\n    }\n}\n")
                .commit("实现内存记录存储");
        repo.author("王芳", "wangfang@example.com").at("2026-09-12T16:40:00+08:00")
                .write("docs/需求说明.md", "# 需求说明\n\n- 记录每一笔收支\n- 按分类汇总\n- 导出 CSV\n")
                .commit("补充需求说明文档");
        repo.author("李华", "lihua@example.com").at("2026-09-18T11:30:00+08:00")
                .write("src/main/java/example/model/Category.java",
                        "package example.model;\n\npublic enum Category {\n    餐饮, 交通, 学习, 其他\n}\n")
                .commit("增加收支分类枚举");
        repo.author("张明", "zhangming@example.com").at("2026-09-25T09:00:00+08:00")
                .write("src/main/java/example/store/RecordStore.java",
                        "package example.store;\n\nimport example.model.Record;\nimport java.util.ArrayList;\n"
                                + "import java.util.List;\n\npublic class RecordStore {\n"
                                + "    private final List<Record> records = new ArrayList<>();\n\n"
                                + "    public void add(Record record) {\n        records.add(record);\n    }\n\n"
                                + "    public List<Record> all() {\n        return List.copyOf(records);\n    }\n\n"
                                + "    public long totalCents() {\n        long total = 0;\n"
                                + "        for (Record r : records) {\n            total += r.cents();\n        }\n"
                                + "        return total;\n    }\n}\n")
                .commit("新增合计金额计算");
        repo.author("王芳", "wangfang@example.com").at("2026-10-03T15:10:00+08:00")
                .write("src/main/java/example/report/SummaryReport.java",
                        "package example.report;\n\nimport example.model.Record;\nimport java.util.List;\n\n"
                                + "public class SummaryReport {\n    public String render(List<Record> records) {\n"
                                + "        return \"共 \" + records.size() + \" 笔\";\n    }\n}\n")
                .commit("添加汇总报表");
        repo.author("张明", "zhangming@example.com").at("2026-10-09T10:25:00+08:00")
                .write("src/main/java/example/cli/CommandParser.java",
                        "package example.cli;\n\npublic class CommandParser {\n"
                                + "    public String[] parse(String line) {\n        return line.trim().split(\"\\\\s+\");\n"
                                + "    }\n}\n")
                .commit("支持解析命令行输入");
        repo.author("李华", "lihua@example.com").at("2026-10-15T13:55:00+08:00")
                .write("src/main/java/example/cli/CommandParser.java",
                        "package example.cli;\n\npublic class CommandParser {\n"
                                + "    public String[] parse(String line) {\n"
                                + "        if (line == null || line.isBlank()) {\n            return new String[0];\n        }\n"
                                + "        return line.trim().split(\"\\\\s+\");\n    }\n}\n")
                .commit("修复空输入时的解析异常");
        repo.author("王芳", "wangfang@example.com").at("2026-10-22T17:05:00+08:00")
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
        repo.author("张明", "zhangming@example.com").at("2026-10-28T11:40:00+08:00")
                .write("src/main/java/example/store/RecordStore.java",
                        "package example.store;\n\nimport example.model.Record;\nimport java.util.ArrayList;\n"
                                + "import java.util.List;\n\npublic class RecordStore {\n"
                                + "    private final List<Record> records = new ArrayList<>();\n\n"
                                + "    public void add(Record record) {\n        records.add(record);\n    }\n\n"
                                + "    public List<Record> all() {\n        return List.copyOf(records);\n    }\n\n"
                                + "    public long totalCents() {\n        long total = 0;\n"
                                + "        for (Record r : records) {\n            total += r.cents();\n        }\n"
                                + "        return total;\n    }\n\n"
                                + "    public List<Record> findByCategory(String category) {\n"
                                + "        return records.stream().filter(r -> r.category().equals(category)).toList();\n"
                                + "    }\n}\n")
                .commit("查询记录时支持按分类筛选");
        repo.author("李华", "lihua@example.com").at("2026-11-03T09:50:00+08:00")
                .write("src/main/java/example/service/BudgetService.java",
                        "package example.service;\n\nimport example.model.Record;\nimport java.util.List;\n\n"
                                + "public class BudgetService {\n    private final long monthlyLimitCents;\n\n"
                                + "    public BudgetService(long monthlyLimitCents) {\n        this.monthlyLimitCents = monthlyLimitCents;\n    }\n\n"
                                + "    public boolean isOverBudget(List<Record> records) {\n"
                                + "        long total = records.stream().mapToLong(Record::cents).sum();\n"
                                + "        return total > monthlyLimitCents;\n    }\n}\n")
                .commit("添加月度预算提醒");
        repo.author("王芳", "wangfang@example.com").at("2026-11-11T15:30:00+08:00")
                .write("src/main/java/example/export/CsvExporter.java",
                        "package example.export;\n\nimport example.model.Record;\nimport java.util.List;\n\n"
                                + "public class CsvExporter {\n    public String export(List<Record> records) {\n"
                                + "        StringBuilder out = new StringBuilder(\"分类,金额（元）,备注\\n\");\n"
                                + "        for (Record r : records) {\n"
                                + "            out.append(r.category()).append(',').append(r.cents() / 100.0)\n"
                                + "                    .append(',').append(escape(r.note())).append('\\n');\n        }\n"
                                + "        return out.toString();\n    }\n\n"
                                + "    private String escape(String text) {\n"
                                + "        return text == null ? \"\" : text.replace(\"\\\"\", \"\\\"\\\"\");\n    }\n}\n")
                .commit("支持导出 CSV 报表");
        repo.author("张明", "zhangming@example.com").at("2026-11-18T10:10:00+08:00")
                .write("src/test/java/example/store/RecordStoreTest.java",
                        "package example.store;\n\nimport example.model.Record;\nimport java.util.List;\n\n"
                                + "public class RecordStoreTest {\n    public void totalAddsUp() {\n"
                                + "        RecordStore store = new RecordStore();\n"
                                + "        store.add(new Record(\"餐饮\", 1250, \"午饭\"));\n"
                                + "        store.add(new Record(\"交通\", 600, \"地铁\"));\n"
                                + "        assert store.all().size() == 2;\n"
                                + "        assert store.findByCategory(\"餐饮\").size() == 1;\n    }\n}\n")
                .commit("补充按分类查询的测试");
        repo.author("李华", "lihua@example.com").at("2026-11-24T14:45:00+08:00")
                .write("src/main/java/example/service/BudgetService.java",
                        "package example.service;\n\nimport example.model.Record;\nimport java.util.List;\n\n"
                                + "public class BudgetService {\n    private final long monthlyLimitCents;\n\n"
                                + "    public BudgetService(long monthlyLimitCents) {\n        this.monthlyLimitCents = monthlyLimitCents;\n    }\n\n"
                                + "    public boolean isOverBudget(List<Record> records) {\n"
                                + "        long total = records.stream().mapToLong(Record::cents).sum();\n"
                                + "        return total > monthlyLimitCents;\n    }\n\n"
                                + "    public long remainingCents(List<Record> records) {\n"
                                + "        long total = records.stream().mapToLong(Record::cents).sum();\n"
                                + "        return Math.max(0, monthlyLimitCents - total);\n    }\n}\n")
                .commit("预算服务补充剩余额度计算");
        repo.author("王芳", "wangfang@example.com").at("2026-12-01T11:05:00+08:00")
                .write("docs/需求说明.md",
                        "# 需求说明\n\n- 记录每一笔收支\n- 按分类汇总\n- 导出 CSV\n- 月度预算提醒\n- 空仓库与空输入要有明确提示\n")
                .commit("更新需求说明");
        repo.author("张明", "zhangming@example.com").at("2026-12-04T09:35:00+08:00")
                .write("src/main/java/example/service/FilterEngine.java",
                        "package example.service;\n\nimport example.model.Record;\nimport java.util.ArrayList;\n"
                                + "import java.util.List;\nimport java.util.Locale;\n\n"
                                + "/** 按分类、关键词与金额区间筛选记录。 */\npublic class FilterEngine {\n"
                                + "    public List<Record> matching(List<Record> records, String category, String keyword) {\n"
                                + "        List<Record> result = new ArrayList<>();\n"
                                + "        String needle = keyword == null ? \"\" : keyword.strip().toLowerCase(Locale.ROOT);\n"
                                + "        for (Record r : records) {\n"
                                + "            if (category != null && !category.isBlank() && !r.category().equals(category)) {\n"
                                + "                continue;\n            }\n"
                                + "            if (!needle.isEmpty() && !r.note().toLowerCase(Locale.ROOT).contains(needle)) {\n"
                                + "                continue;\n            }\n"
                                + "            result.add(r);\n        }\n"
                                + "        return result;\n    }\n}\n")
                .commit("完善收支记录的组合筛选");
        repo.author("李华", "lihua@example.com").at("2026-12-08T16:20:00+08:00")
                .write("src/main/java/example/cli/CommandParser.java",
                        "package example.cli;\n\npublic class CommandParser {\n"
                                + "    public String[] parse(String line) {\n"
                                + "        if (line == null || line.isBlank()) {\n            return new String[0];\n        }\n"
                                + "        return line.trim().split(\"\\\\s+\");\n    }\n\n"
                                + "    public String commandName(String[] parts) {\n"
                                + "        return parts.length == 0 ? \"\" : parts[0];\n    }\n}\n")
                .commit("命令行解析提取子命令");
        repo.author("张明", "zhangming@example.com").at("2026-12-10T10:15:00+08:00")
                .write("src/main/java/example/service/FilterEngine.java",
                        "package example.service;\n\nimport example.model.Record;\nimport java.util.ArrayList;\n"
                                + "import java.util.List;\nimport java.util.Locale;\n\n"
                                + "/** 按分类、关键词与金额区间筛选记录。 */\npublic class FilterEngine {\n"
                                + "    public List<Record> matching(List<Record> records, String category, String keyword) {\n"
                                + "        return matching(records, category, keyword, 0, Long.MAX_VALUE);\n    }\n\n"
                                + "    public List<Record> matching(List<Record> records, String category, String keyword,\n"
                                + "                                 long minCents, long maxCents) {\n"
                                + "        List<Record> result = new ArrayList<>();\n"
                                + "        String needle = keyword == null ? \"\" : keyword.strip().toLowerCase(Locale.ROOT);\n"
                                + "        for (Record r : records) {\n"
                                + "            if (category != null && !category.isBlank() && !r.category().equals(category)) {\n"
                                + "                continue;\n            }\n"
                                + "            if (r.cents() < minCents || r.cents() > maxCents) {\n                continue;\n            }\n"
                                + "            if (!needle.isEmpty() && !r.note().toLowerCase(Locale.ROOT).contains(needle)) {\n"
                                + "                continue;\n            }\n"
                                + "            result.add(r);\n        }\n"
                                + "        return result;\n    }\n}\n")
                .write("README.md", "# 记账本\n\n课程实践小项目：记录日常收支。\n\n## 功能\n\n- 记录与查询收支\n- 分类汇总报表\n- 导出 CSV\n")
                .commit("完善筛选引擎与项目说明");
        repo.author("王芳", "wangfang@example.com").at("2026-12-12T13:30:00+08:00")
                .write("src/test/java/example/service/FilterEngineTest.java",
                        "package example.service;\n\nimport example.model.Record;\nimport java.util.List;\n\n"
                                + "public class FilterEngineTest {\n    public void filtersByCategoryAndKeyword() {\n"
                                + "        List<Record> records = List.of(\n"
                                + "                new Record(\"餐饮\", 1800, \"午饭\"),\n"
                                + "                new Record(\"交通\", 600, \"地铁\"));\n"
                                + "        FilterEngine engine = new FilterEngine();\n"
                                + "        assert engine.matching(records, \"餐饮\", \"\").size() == 1;\n"
                                + "        assert engine.matching(records, \"\", \"地铁\").size() == 1;\n    }\n}\n")
                .commit("补充筛选引擎测试");
        // 一个空仓库分支外的合并提交，让时间线和统计更有层次
        repo.author("张明", "zhangming@example.com").at("2026-12-13T09:00:00+08:00")
                .branch("feature/export")
                .checkout("feature/export")
                .write("docs/导出说明.md", "# 导出说明\n\n导出的 CSV 使用 UTF-8 编码，可直接用 Excel 打开。\n")
                .commit("补充导出说明");
        repo.checkout("main");
        repo.author("张明", "zhangming@example.com").at("2026-12-13T11:00:00+08:00")
                .merge("feature/export", "合并导出说明分支");
        // 收尾：一次小修复，供 P5 截图默认选中带“筛选”字样的提交（上面匹配不到时回退到第一个有变更的提交）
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
        System.out.println("演示仓库已创建: " + base.resolve("repo"));
    }
}
