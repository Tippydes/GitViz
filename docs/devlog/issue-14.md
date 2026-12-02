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
