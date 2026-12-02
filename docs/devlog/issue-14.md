# Issue #14 开发留档：分析缓存增量更新与历史改写

- 对应 Issue：`#14`
- 依据文档：`docs/design/system-design.md`（§2.2.6(a)、§2.3.2②、§2.3.4 场景二、§3.4.6～§3.4.8、§3.6、§3.7 表 18、§3.8）
- 分支：`issue-14-incremental-cache`（从 `main` `9ee3ecb` 起，独立工作树 `C:\work\GitViz-issue-14`）
- 补充确认的设计约定（开发文档未明确细节的决策留档）：
  1. **`git merge-base --is-ancestor` 遇旧提交不存在（退出码 128）**：退出码 `0` 判为祖先，`1`（stderr 为空）判为非祖先；若旧提交哈希已不在仓库对象库中（如历史改写后经 `git gc` 回收、浅克隆或同路径换了仓库，退出码 `128` 且 stderr 含 `Not a valid commit name` / `Not a valid object name` / `Invalid object name` / `bad object`），同样视为“不是祖先”并安全降级为全量构建；取消、超时、非 Git 仓库或权限错误等仍抛出 `GitException`。
  2. **判定为祖先后读取旧缓存 CSV 发现损坏**：在判定旧 head 是新 HEAD 的祖先后，先读取并校验旧缓存 CSV；若旧缓存损坏（`CacheCorruptedException`），将 P2「检查缓存」结论更新为「缓存损坏，重新读取」，回退全量读取 `HEAD` 与全量重写缓存（`buildMode = FULL`），状态栏显示「缓存损坏，已重新构建」。
  3. **增量更新写盘失败或只读模式跳过**：与全量构建一致，写盘失败状态栏显示「未能写入缓存」，只读/跳过显示「未写入缓存」；仅在增量写入成功时显示「已增量更新 N 条」。
  4. **文案与设计文档同步**：按 Issue #14 AC 实现文案（P2 检查缓存结论「HEAD 已前进，增量更新」/「历史已改写，需全量构建」、读取步骤「读取新增提交 N / M」、状态栏「已增量更新 N 条」），并同步更新 `docs/design/system-design.md` 中的 `#13` 过渡说明与措辞。

---

## 小任务 1：Git 层祖先判定 `GitService.isAncestor`

### 完成内容
1. **[GitService.java](../../src/main/java/edu/pbl/gitviz/service/git/GitService.java)**
   - 新增 `isAncestor(Path repo, String ancestor, String descendant, CancellationToken token)` 及其不可取消重载，经由只读白名单命令 `GitCommand.of("merge-base", "--is-ancestor", ancestor, descendant)` 执行。
   - 入口先用 `requireRevision` 拦下以 `-` 开头的参数，防止选项注入。
   - 退出码 `0` 返回 `true`；退出码 `1` 且 stderr 为空返回 `false`；退出码 `128` 且 stderr 表明对象/提交不存在时返回 `false`（安全降级为全量重建）；其他非零退出码、超时、取消仍抛出 `GitException`。

### 自动化测试（TDD）
- **[GitServiceTest.java](../../src/test/java/edu/pbl/gitviz/service/git/GitServiceTest.java)**：新增 5 个用例（共 23 例），覆盖直接/间接祖先及自身判定、反向及分叉分支判定、旧提交哈希不存在时返回 `false`、非 Git 目录仍抛出 `NON_ZERO_EXIT`、非法 revision 拒绝与取消传播。
- 运行 `.\mvnw.cmd test -Dtest=GitServiceTest`：**Tests run: 23, Failures: 0, Errors: 0, Skipped: 0**。

---

## 小任务 2：持久化层增量写入 `AnalysisCache.writeIncremental`

### 完成内容
1. **[AnalysisCache.java](../../src/main/java/edu/pbl/gitviz/persistence/AnalysisCache.java)** & **[CacheMeta.java](../../src/main/java/edu/pbl/gitviz/persistence/CacheMeta.java)**
   - 新增不可变请求 `AnalysisCache.IncrementalRequest(repoId, headRef, headHash, gitVersion, newCommits, previousMeta)`，构造时校验规范 UUID、非空 `newCommits` 以及 `previousMeta.repoId` 一致性。
   - 新增 `writeIncremental(IncrementalRequest, BooleanSupplier)`，经单线程 `PersistenceExecutor` 排队执行，与全量 `write` 共用 `writeFiles(...)` 原子协议：先删旧 `meta.json` → 两个 CSV 先写新行到 `.tmp` 再通过 `CSVParser` 流式逐行复制旧 CSV 数据行并核对表头/列数/行数 → 原子替换两个 CSV → 最后写新 `meta.json`（`buildMode = INCREMENTAL`，`commitCount` 与 `fileChangeCount` 累加上新计数）。
   - 流式复制在写入每条旧行前均检查取消标志；旧文件句柄在 `writeTemp` 内关闭后再执行原子替换，避免 Windows 文件占用；取消或旧 CSV 损坏/缺行时清理所有 `.tmp` 且不保留 `meta.json`。

### 自动化测试（TDD）
- **[AnalysisCacheTest.java](../../src/test/java/edu/pbl/gitviz/persistence/AnalysisCacheTest.java)**：新增 4 个用例（共 31 例），覆盖增量写入保持“新在前、旧在后”顺序且与全量构建 CSV 逐字节一致（含 BOM/CRLF/特殊字符/未知时间）、复制旧行阶段取消不留 `meta.json` 与 `.tmp`、旧 CSV 篡改/缺行安全失败、禁用/只读跳过及参数校验。
- 运行 `.\mvnw.cmd test -Dtest=AnalysisCacheTest`：**Tests run: 31, Failures: 0, Errors: 0, Skipped: 0**。

---

## 小任务 3：服务层与 P2 / 状态栏接入增量更新与历史改写

### 完成内容
1. **[CacheStatus.java](../../src/main/java/edu/pbl/gitviz/service/CacheStatus.java)**
   - 新增 `Kind.INCREMENTAL` 与 `incrementalCount` 字段及工厂方法 `CacheStatus.incremental(int addedCommits)`，状态栏 `describe()` 输出 `已增量更新 N 条`。
   - 新增 `conclusionForHeadChanged(boolean isAncestor)`：祖先为真返回 `HEAD 已前进，增量更新`，为假返回 `历史已改写，需全量构建`。
   - 写盘失败/只读跳过仍分别返回 `未能写入缓存` / `未写入缓存`，与全量路径一致。
2. **[LoadProgress.java](../../src/main/java/edu/pbl/gitviz/service/LoadProgress.java)**、**[LoadStep.java](../../src/main/java/edu/pbl/gitviz/service/LoadStep.java)** 与 **[LoadTask.java](../../src/main/java/edu/pbl/gitviz/ui/LoadTask.java)**
   - `LoadProgress` 新增 `incremental` 标志及 `startingIncremental` / `countingIncremental` / `readingIncremental` 工厂方法（保留原有 3/4 参构造兼容）。
   - `LoadTask.describe(LoadProgress)` 在 `READ_COMMITS` 且 `incremental == true` 时渲染为 `读取新增提交` / `读取新增提交 N / M`。
3. **[RepositoryLoader.java](../../src/main/java/edu/pbl/gitviz/service/RepositoryLoader.java)**
   - `lookup.kind() == HEAD_CHANGED` 时调用 `git.isAncestor(root, oldHead, head.hash(), token)`：
     - 是祖先：报告 `HEAD 已前进，增量更新`，先读取并校验旧缓存 CSV；若损坏则改写 P2 结论为 `缓存损坏，重新读取` 并回退全量读取与全量重写（`REBUILT_CORRUPT`）；旧缓存完好则按 `旧head..HEAD` 调用 `rev-list --count` 与 `readLogWithWarnings`（进度报告为增量读取），合并新旧提交并按 `NEWEST_FIRST` 统一排序，通过 `cache.writeIncremental` 落盘，返回 `CacheStatus.incremental(newCommits.size())`。
     - 不是祖先（`amend` / `reset` / 切分叉分支 / 旧对象不存在）：报告 `历史已改写，需全量构建`，回退全量读取与全量重写（`FULL_BUILD`）。
   - 增量写缓存期间取消仍抛出取消态 `OpenFailure`（不弹 P9、不写 `repositories.json`、不留 `meta.json` 与 `.tmp`）。

### 自动化测试（TDD）
- **[RepositoryCacheTest.java](../../src/test/java/edu/pbl/gitviz/service/RepositoryCacheTest.java)**：将原 `#13` 占位用例替换为 6 个增量/改写集成测试（共 14 例），全部使用真实 `TestRepo` 仓库：
  - 新增普通提交、跨时间分支提交、重命名、二进制文件与合并提交后增量更新，与全新目录全量构建对比：`commits.csv` 与 `file_changes.csv` 排序后逐行完全相同，内存提交列表相同，P2 结论为 `HEAD 已前进，增量更新` 且进度为增量 `1..4 / 4`，状态栏为 `已增量更新 4 条`，`meta.json` 的 `buildMode` 为 `INCREMENTAL`，第三次打开直接 `HIT`。
  - `git commit --amend` 改写历史转全量构建（`历史已改写，需全量构建`、`buildMode = FULL`）。
  - `git reset --hard HEAD~2` 回退历史转全量构建。
  - 切换到另一条分叉分支转全量构建。
  - HEAD 前进但旧缓存 CSV 损坏时回退全量重建并写回（`REBUILT_CORRUPT`、`缓存损坏，重新读取`）。
  - 增量写盘期间取消不留 `meta.json` 与 `.tmp`，下次打开全量重建成功。
- **[LoadTaskTest.java](../../src/test/java/edu/pbl/gitviz/ui/LoadTaskTest.java)**（共 7 例）与 **[LoadingDialogTextTest.java](../../src/test/java/edu/pbl/gitviz/ui/LoadingDialogTextTest.java)**（共 4 例）：验证 `读取新增提交`、`读取新增提交 12 / 16`、完成态保留 `读取新增提交 16 / 16` 以及 `检查缓存（HEAD 已前进，增量更新）` / `检查缓存（历史已改写，需全量构建）`。
- 运行 `.\mvnw.cmd test "-Dtest=RepositoryCacheTest,LoadTaskTest,LoadingDialogTextTest,LoadProgressTest,RepositoryLoaderProgressTest"`：**Tests run: 33, Failures: 0, Errors: 0, Skipped: 0**。

---

## 小任务 4：设计文档同步、全量测试与 Code Review 收口

### 完成内容
1. **[system-design.md](../design/system-design.md)**
   - §2.2.6(a)：对齐 P2「检查缓存」结论文案（`HEAD 已前进，增量更新`、`历史已改写，需全量构建`）及缓存损坏改写说明。
   - §2.3.2② 与 §3.4.6 表 14：移除 `#13` 阶段“当前只写 FULL、由 #14 接入”的过渡说明，记录增量构建、旧提交不存在（退出码 128）降级全量与旧缓存损坏回退全量的真实行为。
2. **Code Review 收口（Standards + Spec 双轴审查）**
   - **Standards**：合并 [RepositoryLoader.java](../../src/main/java/edu/pbl/gitviz/service/RepositoryLoader.java) `updateCache` 中重复的 `AnalysisCache.WriteOutcome` `switch`（消除 Repeated Switches 代码异味）；收紧 [CacheStatus.java](../../src/main/java/edu/pbl/gitviz/service/CacheStatus.java) 构造约束，非 `INCREMENTAL` 状态强制要求 `incrementalCount == 0` 以与注释契约一致。
   - **Spec**：逐条核对 Issue #14 的 7 条验收标准与设计文档 §2.2.6(a)、§2.3.2②、§3.4.6～§3.4.8、§3.7 表 18、§3.8，无缺失项、无范围蔓延（“被改写提交的书签标为已失效”按要求留给 `#16`）。

### 全量测试
- 运行 `.\mvnw.cmd test`（含 `-Xlint:all` 与 `-Dfile.encoding=GBK`）：**Tests run: 462, Failures: 0, Errors: 0, Skipped: 0**，零编译警告。

### 验收标准对照
| 验收标准 | 实现与验证 |
| --- | --- |
| HEAD 与 `meta.headHash` 不同时用 `git merge-base --is-ancestor` 判定 | `GitService.isAncestor`（白名单命令）+ `RepositoryLoader.read`；`GitServiceTest` 5 例 + `RepositoryCacheTest` 覆盖 |
| 增量仅读 `旧head..HEAD`；P2 显示「读取新增提交 N / M」与「检查缓存」结论 | `RepositoryLoader.readCommitsFromGit` + `LoadProgress` + `LoadTask.describe` + `CacheStatus.conclusionForHeadChanged`；`RepositoryCacheTest` / `LoadTaskTest` / `LoadingDialogTextTest` 覆盖 |
| 两个 CSV 先写新行到 `.tmp` 再逐行复制旧数据行，原子替换，先删 meta 后写 meta，`buildMode = INCREMENTAL` | `AnalysisCache.writeIncremental`；`AnalysisCacheTest` 4 例覆盖 |
| 状态栏「已增量更新 N 条」 | `CacheStatus.incremental(n)` + `WorkspaceView.updateHistoryStatus()`；`RepositoryCacheTest` 断言验证 |
| 新增含合并提交后增量更新，与全量构建排序后逐行相同 | `RepositoryCacheTest.incrementalUpdateWithNewAndMergeCommitsMatchesFullBuildRowByRow` |
| `git commit --amend` 与 `git reset` 改写历史转全量构建 | `RepositoryCacheTest.rewritingHistoryWithAmendTriggersFullBuild` / `rewritingHistoryWithResetTriggersFullBuild` |
| 切换另一条分支（非祖先）转全量构建 | `RepositoryCacheTest.switchingToAnotherDivergedBranchTriggersFullBuild` |

---

## 合并 `origin/main` 与 PR #46 复审收口

1. **合并最新 `origin/main`（`6fcf900`）**：仅在 `GitService.java` 顶部导入区出现 1 处冲突（保留 `Locale` 与 `Map`），合并提交为 `005aa68`。
2. **PR #46 复审意见逐项收口**：
   - **Spec 边界修复（`GitService.isAncestor`）**：退出码 `1` 直接返回 `false`，不再要求 `stderr` 为空，避免 git 输出无害 `warning:` 时误抛 `GitException`；在 [GitServiceTest.java](../../src/test/java/edu/pbl/gitviz/service/git/GitServiceTest.java) 新增带 warning stderr 的退出码 `1` 单测（借助 [FakeGit.java](../../src/test/java/edu/pbl/gitviz/testutil/FakeGit.java)）。
   - **去重 CSV 遍历骨架（`AnalysisCache.streamCsvRows`）**：抽取 `readRows` 与 `copyOldCsvRows` 共享的去 BOM、核对表头与列数的流式遍历辅助。
   - **消除参数膨胀与隐式哨兵（`RepositoryLoader.CachePlan`）**：引入私有 `sealed interface CachePlan`（`Hit` / `Incremental` / `FullBuild`），将 `updateCache` 参数从 8 个收口为 6 个并消除 `newCommits != null` 哨兵。
   - **收紧 `LoadProgress` 增量工厂与 `CacheStatus.conclusionOf`**：移除 `startingIncremental` / `countingIncremental` 多余的 `LoadStep` 参数（固定为 `LoadStep.READ_COMMITS`）；`CacheStatus.conclusionOf(HEAD_CHANGED)` 显式抛出 `IllegalArgumentException`，防止滞留死分支；更新 `AnalysisCacheTest` 过时提示文案。
3. **合并后全量验证**：`.\mvnw.cmd -B test`（111 个主类、65 个测试类，含 `-Xlint:all` 与 `-Dfile.encoding=GBK`）：**Tests run: 485, Failures: 0, Errors: 0, Skipped: 0**，零编译警告。
