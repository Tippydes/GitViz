package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.AppSettings;
import edu.pbl.gitviz.model.CommitRecord;
import edu.pbl.gitviz.persistence.DataDirectory;
import edu.pbl.gitviz.service.git.CancellationToken;
import edu.pbl.gitviz.service.git.GitEnvironment;
import edu.pbl.gitviz.service.git.GitService;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * #21 交付验证用的大仓库实测程序（不是自动化测试，surefire 不会运行它，类名也不以 Test 结尾）。
 *
 * <p>直接调用服务层与持久化层，模拟界面打开仓库时的调用顺序：阶段一 {@code loadStage1}（首屏可见）→
 * 阶段二 {@code completeFullStats}（补齐文件变更统计）→ {@code writeCacheForSession}（后台写缓存）。
 * 同时测量缓存命中打开、增量打开、一次筛选、一次统计与缓存体积。
 *
 * <p>用法（在仓库根目录，用 JDK 17 运行）：
 * <pre>
 * mvnw.cmd -q -DskipTests test-compile dependency:build-classpath -Dmdep.outputFile=target/cp.txt -DincludeScope=test
 * java -Dfile.encoding=UTF-8 -cp "target/test-classes;target/classes;$(cat target/cp.txt)" \
 *      edu.pbl.gitviz.service.DeliveryBenchmark &lt;repoPath&gt; &lt;dataDir&gt; open|incremental
 * </pre>
 *
 * <p>open 阶段会写入缓存与 repositories.json（数据目录由调用方指定，通常是 target/bench/data，不触碰真实的
 * {@code ~/.gitviz}）；改完增量提交后用同一个数据目录再次以 incremental 运行。增量阶段依赖"先跑过 open"，
 * 所以没有 all 阶段：两个阶段之间必须由人在仓库里新增提交。
 */
public final class DeliveryBenchmark {

    private DeliveryBenchmark() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("用法: DeliveryBenchmark <repoPath> <dataDir> open|incremental");
            System.exit(2);
            return;
        }
        Path repo = Path.of(args[0]).toAbsolutePath().normalize();
        Path dataDir = Path.of(args[1]).toAbsolutePath().normalize();
        String phase = args[2];
        if (!List.of("open", "incremental").contains(phase)) {
            System.err.println("未知阶段: " + phase + "（可选 open|incremental）");
            System.exit(2);
            return;
        }
        if (!Files.isDirectory(repo)) {
            System.err.println("仓库不存在: " + repo);
            System.exit(2);
            return;
        }

        printEnvironment(repo);
        TestDataDirectory data = TestDataDirectory.create(dataDir.resolve("temp"), Clock.systemDefaultZone());
        try {
            RepositoryRegistry registry = data.registry();
            GitService git = new GitService();
            RepositoryLoader loader = registry.newLoader(git);
            Path cacheRoot = new DataDirectory(data.dataRoot()).cacheDirectory();

            RepositorySession session;
            if ("open".equals(phase)) {
                session = measureFullOpen(loader, registry, repo, cacheRoot);
            } else {
                session = measureIncrementalOpen(loader, repo, cacheRoot);
            }
            // 先等缓存与仓库记录全部落盘，再统计体积和测缓存命中，避免读到写到一半的目录
            data.awaitWrites();
            measureCacheHit(loader, repo);
            measureFilterAndStats(session);
            printCacheSizes(cacheRoot);
        } finally {
            data.close();
        }
    }

    private static void printEnvironment(Path repo) throws Exception {
        String gitVersion;
        try {
            GitEnvironment environment = new GitService().environment(new CancellationToken());
            gitVersion = environment.version().toString();
        } catch (RuntimeException e) {
            gitVersion = "未知: " + e.getMessage();
        }
        System.out.println("== 环境 ==");
        System.out.println("时间: " + java.time.ZonedDateTime.now());
        System.out.println("仓库: " + repo);
        System.out.println("系统: " + System.getProperty("os.name") + " " + System.getProperty("os.version")
                + " / " + System.getProperty("os.arch"));
        System.out.println("CPU 逻辑核数: " + Runtime.getRuntime().availableProcessors());
        System.out.println("JDK: " + System.getProperty("java.version") + " (" + System.getProperty("java.vendor") + ")");
        System.out.println("Git: " + gitVersion);
        System.out.println();
    }

    private static RepositorySession measureFullOpen(RepositoryLoader loader, RepositoryRegistry registry,
                                                     Path repo, Path cacheRoot) throws Exception {
        System.out.println("== 首次全量打开（无缓存，按界面两阶段流程） ==");
        long start = System.nanoTime();
        RepositorySession stage1 = loader.loadStage1(repo, new CancellationToken(), true, LoadListener.NONE);
        long stage1Ms = elapsedMs(start);
        registry.recordOpened(stage1.record());

        long stage2Start = System.nanoTime();
        RepositorySession full = loader.completeFullStats(stage1, new CancellationToken());
        long stage2Ms = elapsedMs(stage2Start);

        long writeStart = System.nanoTime();
        CacheStatus cacheStatus = loader.writeCacheForSession(full, new CancellationToken());
        long writeMs = elapsedMs(writeStart);

        long totalMs = elapsedMs(start);
        System.out.printf(Locale.ROOT, "提交数: %d，文件变更数: %d，作者数: %d%n",
                full.commitCount(), countFileChanges(full.commits()), full.authorCount());
        System.out.printf(Locale.ROOT, "阶段一（首屏可见，仅元数据）: %d ms%n", stage1Ms);
        System.out.printf(Locale.ROOT, "阶段二（补全文件变更统计）: %d ms%n", stage2Ms);
        System.out.printf(Locale.ROOT, "写缓存: %d ms（%s）%n", writeMs, cacheStatus.describe());
        System.out.printf(Locale.ROOT, "首次全量打开合计（首屏 + 统计 + 写缓存）: %d ms%n%n", totalMs);

        RepositorySession persisted = full.withCacheStatus(cacheStatus);
        System.out.println("缓存目录: " + cacheRoot.resolve(persisted.record().repoId()));
        System.out.println();
        return persisted;
    }

    private static RepositorySession measureIncrementalOpen(RepositoryLoader loader, Path repo, Path cacheRoot)
            throws Exception {
        System.out.println("== 增量打开（HEAD 已前进，旧缓存完好） ==");
        long start = System.nanoTime();
        RepositorySession session = loader.loadStage1(repo, new CancellationToken(), true, LoadListener.NONE);
        long ms = elapsedMs(start);
        System.out.printf(Locale.ROOT, "耗时: %d ms%n", ms);
        System.out.println("缓存结论: " + session.cacheStatus().describe());
        System.out.printf(Locale.ROOT, "提交数: %d%n", session.commitCount());
        System.out.println("缓存目录: " + cacheRoot.resolve(session.record().repoId()));
        System.out.println();
        return session;
    }

    private static void measureCacheHit(RepositoryLoader loader, Path repo) throws Exception {
        System.out.println("== 缓存命中打开 ==");
        List<Long> samples = new ArrayList<>();
        CacheStatus last = null;
        RepositorySession lastSession = null;
        for (int i = 0; i < 6; i++) {
            long start = System.nanoTime();
            RepositorySession session = loader.loadStage1(repo, new CancellationToken(), true, LoadListener.NONE);
            long ms = elapsedMs(start);
            last = session.cacheStatus();
            lastSession = session;
            if (i > 0) {
                samples.add(ms); // 第一次包含 JIT 预热与磁盘缓存冷启动，统计取后 5 次
            }
        }
        samples.sort(Long::compareTo);
        System.out.println("缓存结论: " + (last == null ? "?" : last.describe()));
        System.out.printf(Locale.ROOT, "5 次耗时（ms）: %s%n", samples);
        System.out.printf(Locale.ROOT, "中位数: %d ms，最小: %d ms，最大: %d ms，提交数: %d%n%n",
                samples.get(samples.size() / 2), samples.get(0), samples.get(samples.size() - 1),
                lastSession == null ? 0 : lastSession.commitCount());
    }

    private static void measureFilterAndStats(RepositorySession session) {
        List<CommitRecord> commits = session.commits();
        if (commits.isEmpty()) {
            System.out.println("仓库没有提交，跳过筛选与统计测量");
            return;
        }
        TimeDisplay display = TimeDisplay.of(AppSettings.defaults(), java.time.ZoneId.systemDefault());

        // 选一位提交最多的作者，再配上时间范围与关键词，模拟一次有代表性的组合筛选
        String topAuthor = mostActiveAuthor(session);
        java.time.LocalDate latest = commits.stream()
                .map(c -> display.displayDate(c))
                .flatMap(java.util.Optional::stream)
                .max(Comparator.naturalOrder())
                .orElse(java.time.LocalDate.now());
        java.time.LocalDate from = latest.minusDays(90);
        FilterCriteria authorOnly = new FilterCriteria(java.util.Set.of(topAuthor), null, null, false, "");
        FilterCriteria combined = new FilterCriteria(java.util.Set.of(topAuthor), from, latest, false, "fix");

        System.out.println("== 一次筛选（内存遍历，不调用 Git） ==");
        System.out.println("提交总数: " + commits.size() + "，示例作者: " + topAuthor
                + "，时间范围: " + from + " ~ " + latest + "，关键词: fix，不含合并提交");
        List<CommitRecord> authorFiltered = CommitFilter.matching(commits, authorOnly, display);
        List<CommitRecord> combinedFiltered = CommitFilter.matching(commits, combined, display);
        System.out.println("仅按作者筛选命中: " + authorFiltered.size() + " 条");
        System.out.println("组合条件筛选命中: " + combinedFiltered.size() + " 条");

        repeat("仅作者筛选", 50, () -> CommitFilter.matching(commits, authorOnly, display));
        repeat("组合条件筛选", 50, () -> CommitFilter.matching(commits, combined, display));
        System.out.println();

        System.out.println("== 一次统计（StatsService 一次遍历，含图表数据整理） ==");
        repeat("统计（全量提交）", 30, () -> StatsService.summarize(commits, FilterCriteria.all(), display));
        repeat("统计（组合筛选结果）", 30, () -> StatsService.summarize(combinedFiltered, combined, display));
        StatsService.Report report = StatsService.summarize(combinedFiltered, combined, display);
        System.out.println("组合筛选统计: 作者 " + report.authorCount() + " 位，提交 " + report.totalCommits()
                + " 次，新增 " + report.totalAdditions() + " 行，删除 " + report.totalDeletions() + " 行");
        System.out.println();
    }

    private static void repeat(String label, int iterations, Runnable action) {
        for (int i = 0; i < 10; i++) {
            action.run();
        }
        long[] samples = new long[iterations];
        for (int i = 0; i < iterations; i++) {
            long start = System.nanoTime();
            action.run();
            samples[i] = System.nanoTime() - start;
        }
        Arrays.sort(samples);
        System.out.printf(Locale.ROOT, "%s: 中位数 %.3f ms，P95 %.3f ms，最小 %.3f ms，最大 %.3f ms（%d 次）%n",
                label, nanosToMs(samples[iterations / 2]),
                nanosToMs(samples[(int) Math.ceil(iterations * 0.95) - 1]),
                nanosToMs(samples[0]), nanosToMs(samples[iterations - 1]), iterations);
    }

    private static String mostActiveAuthor(RepositorySession session) {
        return session.authors().stream()
                .max(Comparator.comparingInt(a -> a.commitCount()))
                .map(Authors.Summary::email)
                .orElse("");
    }

    private static void printCacheSizes(Path cacheRoot) throws IOException {
        System.out.println("== 缓存文件大小 ==");
        if (!Files.isDirectory(cacheRoot)) {
            System.out.println("缓存目录不存在: " + cacheRoot);
            return;
        }
        long total = 0;
        try (Stream<Path> repos = Files.list(cacheRoot)) {
            List<Path> dirs = repos.sorted().toList();
            for (Path dir : dirs) {
                if (!Files.isDirectory(dir)) {
                    continue;
                }
                long repoTotal = 0;
                List<Path> files;
                try (Stream<Path> list = Files.list(dir)) {
                    files = list.sorted().toList();
                }
                for (Path file : files) {
                    long size = Files.size(file);
                    repoTotal += size;
                    System.out.printf(Locale.ROOT, "  %s/%s: %d 字节（%.2f KB）%n",
                            dir.getFileName(), file.getFileName(), size, size / 1024.0);
                }
                System.out.printf(Locale.ROOT, "  仓库目录合计: %d 字节（%.2f KB / %.2f MB）%n",
                        repoTotal, repoTotal / 1024.0, repoTotal / (1024.0 * 1024.0));
                total += repoTotal;
            }
        }
        System.out.printf(Locale.ROOT, "缓存总计: %d 字节（%.2f MB）%n",
                total, total / (1024.0 * 1024.0));
    }

    private static long countFileChanges(List<CommitRecord> commits) {
        return commits.stream().mapToLong(c -> c.fileChanges().size()).sum();
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private static double nanosToMs(long nanos) {
        return nanos / 1_000_000.0;
    }
}
