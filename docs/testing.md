# GitViz 测试说明

本文档说明如何运行 GitViz 的自动化测试、每个测试类覆盖什么、系统设计文档 §3.8「持久化测试要点」逐条对应哪些测试，以及无法自动化的手工检查项。验收走查与性能实测记录见 [交付验收报告](delivery/acceptance-report.md)。

## 1. 怎么运行

环境要求与 [README](../README.md) 一致：JDK 17 或更高、Git ≥ 2.31、Maven Wrapper（不需要单独安装 Maven）。**自动化测试建议使用 JDK 17**（本机验证环境：Windows 11、Microsoft JDK 17.0.21、Git 2.55.0）。

Windows（PowerShell 或 cmd）：

```
.\mvnw.cmd test
```

macOS、Linux 或 Git Bash：

```
./mvnw test
```

只跑一个测试类或一个方法：

```
.\mvnw.cmd test "-Dtest=RepositoryCacheTest"
.\mvnw.cmd test "-Dtest=AnalysisCacheTest#writesTheThreeFilesAndReadsTheSameCommitsBack"
```

第一次运行会下载 Maven 与依赖，需要联网。最近一次全量运行（2026-12-15，JDK 17）结果：**Tests run: 637, Failures: 0, Errors: 0, Skipped: 0**。JDK 25 上 `PersistenceExecutorTest` 有一个既有失败（JDK 版本间 `CancellationException` 文案差异导致断言不匹配），与本项目功能无关；按构建要求使用 JDK 17 运行即可。

### 测试环境的两条约定

- **测试 JVM 默认字符集故意设为 GBK**（`pom.xml` 的 surefire 配置 `-Dfile.encoding=GBK`）。中文 Windows 上 JDK 17 的默认字符集就是 GBK；漏写 `UTF-8` 的读写会在这套测试里直接变成乱码而失败。
- **不依赖本机状态**：测试仓库由 `testutil.TestRepo` 在 `@TempDir` 中现场用 git 创建，屏蔽本机 Git 配置（`GIT_CONFIG_NOSYSTEM` / `GIT_CONFIG_GLOBAL`），作者和时间通过环境变量固定；数据目录由 `service` 测试包内的 `TestDataDirectory` 指向临时目录，不碰真实的 `~/.gitviz`；“今天”由可注入的 `Clock` 决定（如 `FilterPresetServiceTest` 用不同日期验证相对时间范围重算）。

### 交付验证用的三个可复现脚本（不是 JUnit，surefire 不会运行）

| 脚本 | 位置 | 用途 | 运行方式（先编译并生成 classpath） |
| --- | --- | --- | --- |
| `DeliveryBenchmark` | `src/test/java/edu/pbl/gitviz/service/DeliveryBenchmark.java` | 在大仓库上实测首次全量打开、缓存命中、增量打开、筛选、统计与缓存体积（放在 `service` 包是为了使用包内的测试数据目录工具并直接度量服务层 API） | 见下 |
| `DeliveryWalkthrough` | `src/test/java/edu/pbl/gitviz/delivery/DeliveryWalkthrough.java` | 用中文路径/中文提交说明仓库走查 §2.3.4 四个场景与验收标准 1–5，共 40 项 PASS/FAIL | 见下 |
| `ScreenshotLauncher` | `src/test/java/edu/pbl/gitviz/delivery/ScreenshotLauncher.java`（应用类为同目录 `ScreenshotApp.java`） | 启动真实 `MainWindow`，截取 P1、P3、P3 筛选生效、P4、P5、P6、带最近记录的 P1、P8、P9 共 9 张 PNG | 见下 |

```bash
# 以 Windows + Git Bash 为例，JDK 17；PowerShell 把 $(cat ...) 换成 (Get-Content ...)
export JAVA_HOME=$HOME/.jdks/ms-17.0.21.0.2
./mvnw -q -DskipTests test-compile dependency:build-classpath -Dmdep.outputFile=target/cp.txt -DincludeScope=test
CP="target/test-classes;target/classes;$(cat target/cp.txt)"

# 基准（先把公开仓库克隆到任意目录；数据目录用临时路径，不碰真实的 ~/.gitviz）
java -Dfile.encoding=UTF-8 -cp "$CP" edu.pbl.gitviz.service.DeliveryBenchmark <仓库路径> target/bench/data open
# 在仓库里新增若干提交后，用同一数据目录再跑增量阶段
java -Dfile.encoding=UTF-8 -cp "$CP" edu.pbl.gitviz.service.DeliveryBenchmark <仓库路径> target/bench/data incremental

# 四场景走查（自动创建中文路径演示仓库并输出逐项 PASS/FAIL）
java -Dfile.encoding=UTF-8 -cp "$CP" edu.pbl.gitviz.delivery.DeliveryWalkthrough

# 界面截图（会短暂弹出程序窗口；数据目录由工具自己隔离到 <screenshotDir>/home/.gitviz 并每次清空，
# 不需要 -Duser.home，也不会碰真实的 ~/.gitviz）
java -Dfile.encoding=UTF-8 -cp "$CP" \
     edu.pbl.gitviz.delivery.ScreenshotLauncher "target/验收演示/第9组-记账本" "target/bench/shots"
```

## 2. 自动化测试总览

自动化测试共 637 个用例（80 个测试类），全部为 JUnit 5，按层分布：

| 层 / 包 | 测试类数 | 覆盖范围 |
| --- | :---: | --- |
| `model` | 10 | 不可变值对象、字段校验边界、书签与筛选方案规则、窗口状态约束 |
| `persistence` | 12 | JSON 往返、损坏恢复与 `.bak`、版本迁移、原子写入、写线程、CSV 缓存读写与校验、单实例锁 |
| `service` | 38 | Git 只读白名单与输出解析、打开仓库校验链、两阶段加载与缓存、筛选、统计、差异、书签、筛选方案、最近仓库、移除归档、只读模式 |
| `ui` | 20 | 不启动 JavaFX 工具包的纯界面逻辑：筛选下拉状态、保存方案校验、摘要/时间线/统计格式、加载对话框文案与延迟、工作区子页、以及 P3/P5/P4/P6 视觉契约与样式表令牌约束 |

测试原则：业务规则与边界优先覆盖，不绑定无关实现；时间、Git 仓库与文件系统依赖都可控；每个 Bug 修复带能在旧代码上失败的回归用例。界面中只有“不依赖 JavaFX 工具包”的状态与格式化逻辑进自动化测试，真实窗口内的操作（见第 5 节）列为手工检查。

## 3. 系统设计文档 §3.8「持久化测试要点」逐条对应

| §3.8 要点 | 自动化测试（类#方法） | 覆盖情况 |
| --- | --- | --- |
| **JSON 往返**：每个实体保存后再读取字段相等，含 null、中文、换行笔记、反斜杠路径 | `RepositoryStoreTest#roundTripKeepsEveryFieldIncludingNullsAndChinese`、`SettingsStoreTest#roundTripKeepsEveryFieldIncludingTheNestedWindow`、`BookmarkStoreTest#roundTripKeepsNewlineNotesChineseTagsAndEmptyNotes` 与 `#roundTripAllowsAnUnknownCommitTime`、`FilterPresetStoreTest#roundTripKeepsRelativeAndCustomPresetsAndNullFields`、`FilterPresetTest`、`CommitBookmarkTest`、`RepositoryRecordTest` | 已覆盖；中文路径与反斜杠路径在 `RepositoryStoreTest` 的路径转义用例中覆盖 |
| **约束校验**：3.4 节各表边界值（如字号 11/12/20/21） | `AppSettingsTest`（字号、最近仓库数、`timeZoneMode` 等边界）、`SettingsStoreTest#boundaryValuesAreAccepted` 与 `#outOfRangeAndUnknownValuesFallBackFieldByField`、`CommitBookmarkTest`、`BookmarkRulesTest`、`FilterPresetTest`、`FilterPresetRulesTest`、`FilterPresetStoreTest#enforcesTwentyPresetsPerRepositoryAndAllowsOverwritingAtLimit`、`RepositoryRecordTest`、`WindowStateTest`、`RepositoryStoreTest` 的非法记录跳过用例 | 已覆盖；加载时逐字段回退由 `JsonDocumentLoaderTest` 覆盖 |
| **损坏恢复**：截断 JSON 被改名隔离、从 `.bak` 恢复；`.bak` 也坏时回退默认值且不崩溃 | `JsonDocumentLoaderTest#quarantinesTruncatedJsonAndRestoresFromBackupAndWritesBack`、`#fallsBackToDefaultsWhenBothMainAndBackupAreCorruptWithoutRenamingBackup`、`RepositoryStoreTest#skipsRecordMissingPrimaryKeyOrWrongTypeAfterCopyingCorruptSnapshotAndRepairsEnumAndPreset`、`#skipsMissingLastActiveTabAndRelativePathAndRecoversEmptyWhenBothMainAndBackupCorrupt`、`FilterPresetStoreTest#recoversFromBackupWhenMainFileIsCorrupted`、`#skipsCustomMissingDatesReversedDatesAndDuplicatesAfterCorruptBackup`、`BookmarkStoreTest#skipsInvalidRecordsAfterCopyingCorruptSnapshot`、`SettingsStoreTest#missingFileUsesDefaultsAndIsNotCreatedUntilTheFirstSave`、`PersistenceServiceTest`（只读模式、单实例） | 已覆盖；另含更高版本只读、迁移前备份失败转为只读等 `JsonDocumentLoaderTest` 用例 |
| **原子写入**：写 `.tmp` 后移动前中断，目标文件仍是旧内容，下次启动清理 `.tmp` | `AtomicFileWriterTest#aCrashBetweenTempAndMoveLeavesTheOldTargetAndStartupCleansTheTempFile`、`#rewritingKeepsThePreviousVersionInTheBackupFile`、`#writesUtf8WithoutBom`、`PersistenceExecutorTest`（后台线程、同文件合并、失败不阻断后续、关闭等待）、`PersistenceRuntimeTest#initializesDirectoryCleansTempFilesOpensLogAndReleasesLockOnClose`、`AnalysisCacheTest#cancellingDuringTheWriteLeavesNoMetaAndNoTempFiles` | 已覆盖 |
| **增量等于全量**：先构建缓存，再新增提交并增量更新，结果与重新全量构建逐行相同 | `RepositoryCacheTest#theSecondOpenComesFromTheCacheAndMatchesTheFirstExactly`、`#incrementalUpdateWithNewAndMergeCommitsMatchesFullBuildRowByRow`、`#specialCommitContentSurvivesTheCacheRoundTrip`、`AnalysisCacheTest#writesTheThreeFilesAndReadsTheSameCommitsBack` | 已覆盖；增量与全量的两个 CSV 排序后逐行比较，含合并提交、重命名与二进制文件 |
| **历史改写**：`git commit --amend` 和 `git reset` 后转全量构建，相应书签变为失效 | `RepositoryCacheTest#rewritingHistoryWithAmendTriggersFullBuild`、`#rewritingHistoryWithResetTriggersFullBuild`、`#switchingToAnotherDivergedBranchTriggersFullBuild`、`BookmarkDanglingTest#amendingACommitMakesItsBookmarkDanglingAndKeepsTheNote`、`#resettingHistoryMakesTheBookmarkDanglingWithoutRewritingTheFile`、`BookmarkServiceTest#entriesMarkBookmarksAsValidOrDanglingAgainstTheSession`、`GitServiceTest`（`merge-base --is-ancestor` 各分支） | 已覆盖；`DeliveryWalkthrough` 另外做了真实仓库的 amend 走查 |
| **CSV 转义**：逗号、引号、Emoji、中文路径往返不变；带 BOM 能读；Excel 打开中文不乱码 | 自动化：`AnalysisCacheTest#csvFilesStartWithBomAndUseCrlfSoExcelShowsChineseCorrectly`、`#subjectsWithCommasQuotesAndEmojiSurviveTheRoundTrip`、`#aCsvWithoutBomIsStillReadable`、`#truncatingNeverSplitsAnEmojiInHalf`、`RepositoryCacheTest#specialCommitContentSurvivesTheCacheRoundTrip`；手工：用 Excel 实际打开 CSV 检查中文显示（见第 5 节） | 自动化已覆盖 BOM/CRLF/转义；Excel 实际打开属手工检查 |
| **缓存校验**：删 CSV 一行、加孤儿行、删 meta.json 三种情况触发重建 | `AnalysisCacheTest#aDeletedCommitRowMakesTheCacheUnusable`、`#anOrphanFileChangeMakesTheCacheUnusable`、`#aMissingMetaFileMeansNoCacheAtAll`、`#aCacheWhoseMetaIsGoneIsNeverAHitEvenIfTheCsvFilesRemain`、`#aTamperedSummaryColumnIsRejected`、`#aNonBooleanBinaryFlagIsRejected`、`#aChangeTypeThatIsNotASingleEnumLetterIsRejected`、`#aDuplicatePathInTheSameCommitIsRejected`、`#aCopiedCacheDirectoryIsRejectedBecauseTheRepoIdDoesNotMatch`、`#aDifferentSchemaVersionIsRejected`、`RepositoryCacheTest#aTruncatedCacheIsRebuiltAndReported`、`#aCacheWithoutMetaIsRebuilt`、`#corruptedOldCacheDuringIncrementalUpdateFallsBackToFullRebuild` | 已覆盖 |
| **特殊仓库与单实例**：空仓库不建缓存并显示空状态；合并提交增删行不重复统计；第二个实例获取锁失败后正常退出 | `RepositoryCacheTest#anEmptyRepositoryGetsNoCacheAtAll`、`RepositoryTwoStageLoadTest`、`StatsServiceTest#mergeCommitsAreExcludedFromLineAndFileStatsWhenIncludedInCommitCount`、`SingleInstanceLockTest`（获取、拒绝第二实例、释放）、`PersistenceRuntimeTest#rejectsSecondInstanceWithoutTouchingRunningTempFiles`、`PersistenceServiceTest#secondInstanceThrowsAppAlreadyRunningExceptionUntilFirstCloses`、`RepositoryLoaderTest`（空仓库、错误类型） | 已覆盖 |

## 4. 按功能域的其他自动化覆盖

| 功能域 | 主要测试类 | 覆盖点 |
| --- | --- | --- |
| Git 只读与输出解析 | `GitCommandTest`、`GitRunnerTest`、`GitServiceTest`、`GitServiceDiffTest`、`GitLogParserTest`、`GitDiffParserTest`、`GitVersionTest`、`GitEnvironmentTest`、`CancellationTokenTest` | 白名单命令参数校验、-c 配置固定与个人配置隔离、非零退出/超时/取消、中文与特殊字符输出解析、版本解析 |
| 打开仓库与错误提示 | `RepositoryLoaderTest`、`RepositoryLoaderCancelTest`、`RepositoryLoaderProgressTest`、`RepositoryTwoStageLoadTest`、`RepositoryLocationTest`、`ErrorInfoTest`、`ErrorTypeTest`、`LoadProgressTest` | 校验链、9 类错误提示与操作、取消不改原会话、两阶段加载、重新定位比对根提交 |
| 提交历史与筛选 | `CommitFilterTest`、`FilterStateTest`、`HistoryViewTest`、`TimelineViewTest`、`TimelineGroupsTest`、`CommitSummaryViewTest`、`CommitNavigationTest`、`FileChangeFormatTest`、`TimeDisplayTest`、`AuthorTimeTest` | 作者/时间/关键词/合并条件、相对时间范围、时间线分组、摘要、上一条/下一条 |
| 贡献统计（P4） | `StatsServiceTest`、`StatsChartFormatTest`、`StatsLayoutTest`、`P4VisualContractTest` | 作者识别、合并提交口径、二进制文件、Top10 + 其他、下钻、图表轴刻度、紧凑断点布局、视觉样式契约 |
| 差异（P5） | `DiffServiceTest`、`DiffFoldTest`、`DiffOptionsTest`、`P3P5VisualContractTest` | 按需 `git show`、上下文行数、忽略空白、大差异折叠、重命名/二进制、缓存边界 |
| 书签笔记（P6/P7） | `BookmarkServiceTest`、`BookmarkDanglingTest`、`BookmarkQueryTest`、`BookmarkEditorStateTest`、`BookmarksViewTest` | 新建/编辑/删除、标签去重、搜索/筛选/排序、失效书签保留快照、只读模式 |
| 筛选方案（P10） | `FilterPresetServiceTest`、`FilterPresetTest`、`FilterPresetRulesTest`、`SavePresetStateTest`、`PresetDropdownStateTest`、`FilterPresetStoreTest` | 保存/覆盖/20 上限、默认方案、相对时间重算、同名覆盖保留主键、下拉“（已修改）”状态机 |
| 设置（P8）与主题（#66） | `SettingsStoreTest`、`AppSettingsTest`、`ThemeAppearanceTest`、`WindowStateTest`、`ViewSelectionTest` | 字段校验与回退、v1→v2 迁移备份、四套色板 × 浅/深对比度、标准/高表现力样式类、窗口状态 |
| 最近仓库与移除（#20） | `RecentReposTest`、`RepositoryRemovalServiceTest`、`RepositoryRegistryTest`、`RepositorySessionTest`、`CacheUsageTest`、`DataDirectoryTest`、`AppLogTest` | 置顶排序、显示上限、归档隐藏、保留/一并删除的跨文件顺序、崩溃无孤儿、缓存占用统计 |
| 数据目录与只读（#5/#19） | `PersistenceServiceTest`、`PersistenceRuntimeTest`、`PersistenceNoticeBoardTest`、`PersistenceExecutorTest`、`JsonDocumentLoaderTest`、`AtomicFileWriterTest` | 单实例锁、只读模式与持久提示、写失败提示、请求写盘的生命周期 |
| 界面外壳与加载对话框 | `WorkspaceShellStateTest`、`WorkspaceTabTest`、`LoadDialogDelayTest`、`LoadTaskTest`、`LoadingDialogTextTest`、`ChangeBadgeStyleTest`、`P3P5VisualContractTest`、`P4VisualContractTest`、`ThemeAppearanceTest` | 子页记忆与默认方案应用提示、300 ms 延迟显示 P2、步骤文案（含增量“读取新增提交 N / M”）、视觉令牌/圆角/无硬编码 Hex 契约 |

## 5. 需要手工检查的项目

以下项目依赖真实桌面环境、真实 Excel 或多显示器，未纳入自动化测试；本次交付用 `ScreenshotLauncher` 截取了 P1/P3/P3 筛选生效/P4/P5/P6/带最近记录的 P1/P8/P9 的界面截图、用 `DeliveryWalkthrough` 在服务层走查了 §2.3.4 四场景（记录见 [验收报告](delivery/acceptance-report.md)），但下面各项均未由脚本完成，需在真机上人工复核：

1. **用 Excel 打开 CSV 中文不乱码**：打开 `~/.gitviz/cache/{repoId}/commits.csv` 与 `file_changes.csv`，确认中文提交说明与中文路径正常显示、无乱码（自动化已断言文件以 UTF-8 BOM 开头并使用 CRLF）。
2. **多显示器下窗口位置恢复**：在副屏移动/调整窗口后退出再启动，窗口回到原显示器原位置；把窗口拖到副屏再拔掉副屏后启动，窗口回到主屏居中显示（不落在屏幕外）。
3. **单实例提示退出**：同时运行两次 `.\mvnw.cmd javafx:run`，第二个实例弹出“程序已在运行”模态框后正常退出，不影响第一个实例；关闭首实例后 `app.lock` 释放，可再次正常启动。
4. **损坏恢复与打开数据目录**：向 `repositories.json` 写入截断 JSON（保留有效 `.bak`）后启动，确认 P1 顶部提示条显示恢复提醒、“打开数据目录”可在资源管理器中定位 `.corrupt-<时间戳>`，进入工作区后状态栏同步保留提示且可手动关闭。
5. **高版本只读持续警告**：将 `repositories.json` 的 `schemaVersion` 改为 `99` 后启动，确认 P1 提示条与工作区状态栏均持续显示只读提醒（无关闭按钮），切换或刷新仓库后提示不被清除，退出后原文件与新版字段不被覆写。
6. **P2 加载进度与取消（小仓库/大仓库）**：小仓库缓存命中（< 300 ms）不弹 P2 直接进入 P3；上万条提交的大仓库约 300 ms 后弹出 P2，路径、步骤勾选、`▶` 标记、计数与百分比实时更新；加载中点“取消” / 按 `Esc` / 点右上角关闭后 P2 关闭、停留在发起页、任务管理器无残留 `git` 进程；工作区按 `F5` 后立即取消停留在原工作区且会话不变；打开非 Git 目录时 P2 先关闭再弹 P9。
7. **拖放与系统目录选择器**：把仓库文件夹拖入 P1 打开区打开；点“选择文件夹…”走系统目录选择器；`Ctrl+O`、`Ctrl+F`、`Ctrl+D`、`Ctrl+,`、`Ctrl+1/2/3`、`F5`、`Esc`、`Alt+↑/↓` 等快捷键在真实窗口中的行为。
8. **视觉矩阵走查**：1280×800 与 960×640 两个分辨率 × 浅色/深色主题（及 4 套预设色板 × 标准/高表现力风格）逐页检查文字截断、边框重叠、横向滚动条与对比度；该项由 issue #67 跟踪。`docs/screenshots/` 中保存的是主窗口默认尺寸（PNG 实际 1266×763）浅色标准风格的界面截图，P8/P9 对话框截图分别为 640×613 与 620×361，不能代替该视觉矩阵。
9. **主题与设置的即时预览/取消还原**：P8 中切换主题、风格、色板时即时预览，取消/关闭/Esc 还原；保存后重启仍生效（自动化覆盖色板对比度与样式类映射，交互需人工确认）。
10. **只读数据目录**：将 `~/.gitviz` 设为不可写后启动，确认只读提示持续显示、书签保存失败时对话框不关闭、修改只在本次运行有效。
