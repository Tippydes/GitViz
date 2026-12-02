# Issue #13 开发留档：分析缓存首次构建与再次打开命中

- 对应 Issue：`#13`
- 依据文档：`docs/design/system-design.md`（§1.3 表 1、§2.2.6(a)、§2.3.2②、§3.2 表 7、§3.4.5～§3.4.8、§3.6、§3.7 表 18）
- 分支：`issue-13-cache-build`（从 `3a00af0` 起）
- 交付：PR #38

---

## 小任务 1：持久化层的 AnalysisCache

### 完成内容

1. **`persistence/CacheMeta`**：`meta.json` 的不可变记录（§3.4.6 表 14）。
   - 构造时校验 `schemaVersion > 0`、`repoId` 是规范的 36 位小写 UUID、`headRef ≤ 255`、`headHash` 为 40/64 位小写十六进制（复用 `CommitRecord.isValidHash`）、`commitCount ≥ 1`、`fileChangeCount ≥ 0`、`gitVersion ≤ 64`。
   - 解析走 `JsonFieldReader` 的严格管道（`parseStrictObject`、`requireInt`、`requireUuid`、`requireString`、`optionalString`、`requireOffsetDateTime`）：`"1"` 不会被当成整数、数字不会被当成字符串、尾随垃圾文本会被拒绝（§3.7 表 18）。`buildMode` 不做回退——读不出构建方式说明文件不是本程序写的。
2. **`persistence/AnalysisCache`**：`inspect` / `read` / `write` / `delete` / `deleteOrphanedCaches`。
   - **写入顺序**：先删旧 `meta.json` → 两个 CSV 写 `.tmp` 后原子替换 → 最后写 `meta.json`。`meta.json` 充当"缓存完整"的原子标记（§2.3.2②、§3.7 表 18）。
   - **CSV**：Apache Commons CSV 1.14.0 按 RFC 4180 流式写出，UTF-8 **带 BOM**、**CRLF**；读取时跳过 BOM。列长度按 §3.4.7/§3.4.8 截断，且不把代理对（Emoji）切成两半。
   - **判定**：`schemaVersion` 不一致 → `VERSION_MISMATCH`；`repoId` 与目录名不一致 → `REPO_ID_MISMATCH`；HEAD 不同 → `HEAD_CHANGED`；都通过 → `HIT`。本 ticket 不做增量（#14）。
   - **读取校验**：以 `hash` 建 `LinkedHashMap`、按 `commit_hash` 关联文件变更；核对两个 CSV 行数与 meta 一致；不允许孤儿行；`(commit_hash, path)` 联合唯一；`change_type` 必须是单个枚举名，`binary` 必须是 `true`/`false`；`files_changed`/`additions`/`deletions` 必须与文件变更算出的值一致。任何一条不符都抛 `CacheCorruptedException`，由上层丢弃重建。
   - **线程**：`write`、`delete`、`deleteOrphanedCaches` 都排队到单线程 `PersistenceExecutor` 并等它完成（§3.6），删除与写入不会互相踩到半个目录；`write` 用 `Future.get()` 而不是 `join()`，程序退出强停写线程时不会把调用方挂住。
3. **`persistence/AtomicFileWriter`**：新增 `writeStreaming` / `writeTemp` / `writeAndForce`，`moveIntoPlace` 与 `deleteQuietly` 改为可复用。
4. **`persistence/PersistenceExecutor`**：新增 `submitJob(Runnable)`（流式写入排队，调用方可等 future）；`close` 超时强停后把残余任务 `completeExceptionally`，避免等待方死等；作废的顺序是**先在锁内清空队列并置 `aborted`，再 `shutdownNow()`**——反过来的话，正在执行的任务响应中断返回后，写线程会抢在清空之前把本该作废的任务取走跑完，等待方就永远等不到结果；`isIdle`/`awaitIdleUntil` 显式检查 `jobs`；`takeNext` 返回 `sealed interface` 而不是 `Object`。

## 小任务 2：接进"打开仓库"（服务层）

1. **判定顺序**（§2.3.2②）：缓存未启用 → `DISABLED`（**先判**，否则首次打开的仓库会误报"还没有缓存"）→ 没有记录 → `MISSING` → 其余交给 `AnalysisCache.inspect`。
2. **`LoadStep`** 增加"检查缓存""写入缓存与仓库记录"两步；`CACHE_CHECK` 一行写明结论，文案由服务层的 `CacheStatus.conclusionOf` 给出（持久化层只回答"为什么不能用"）。
3. **命中但读取报损坏**：数据改由 `git log` 重读，缓存就地重写，状态为 `REBUILT_CORRUPT`——否则损坏的缓存永远不会被修好，每次打开都重复失败一次。
4. **取消**：写缓存期间取消 → 删 `.tmp`、不写 `meta.json`、不写 `repositories.json`，报 `OpenFailure.isCancellation()` 而不是 P9 错误。
5. **空仓库不建缓存**（没有 HEAD 就没有 `headHash`）；**只读模式**只读不写不删。
6. **启动清理**：打开数据目录时删掉没有仓库记录的 `cache/{repoId}`（只列目录名，不读内容）。

## 小任务 3：P2 与状态栏

1. **`LoadTask` 按步骤留住结论**（`StepDetails`）：P2 延迟 300 毫秒才创建，小型仓库此时已越过"检查缓存"，而 `LoadTask.publish` 又会把快照合并成最新一条——结论不能只存在对话框自己的数组里，否则"缓存命中 / 需全量构建 / 缓存损坏"永远显示不出来。
2. **`LoadingDialog`**：已完成的步骤先取 `LoadTask` 按步骤留下的**最新**结论，没有再退回本实例记住的文字（保留"读取提交"的最终计数），最后才是步骤名。顺序不能反：本实例可能只记下了步骤名（P2 中途才弹出），也可能记的是已经被改写的旧结论（命中之后才发现 CSV 损坏）。
3. **`WorkspaceView` 状态栏**：在"提交 N · 显示 M · 作者 K"之后追加缓存状态（`CacheStatus.describe()`），空仓库不显示这一段。

---

## 测试

`./mvnw test`：**Tests run: 346, Failures: 0, Errors: 0, Skipped: 0**。

- `persistence/AnalysisCacheTest`（27 个）：三文件写入与读回、BOM 与 CRLF、逗号/双引号/Emoji/中文路径往返、无 BOM 也能读、时间未知两列皆空、超长截断不切代理对、删行/孤儿行/重复路径/非法 `binary`/非法 `change_type`/篡改汇总列、删 `meta.json`、`schemaVersion` 与 `repoId` 不符、坏 JSON（`read` 必须转成 `CacheCorruptedException` 而不是漏出 `JsonSyntaxException`）、HEAD 变化、写 CSV 期间取消、收尾阶段取消、重写替换、孤儿目录清理、删除单个缓存、写线程关闭后删除、禁用、只读、空仓库拒绝。
- `service/RepositoryCacheTest`（9 个，真跑 git）：二次打开命中且与第一次逐条相同、特殊内容往返、截断重建并写回、删 meta 重建、新提交全量、写缓存期间取消不留痕、空仓库不建缓存、`meta.json` 里的 repoId 被改后不认（`REPO_ID_MISMATCH`）、关闭缓存后首次打开报"未启用缓存"。
- `persistence/PersistenceExecutorTest`（8 个）：含"关闭时排队任务立即失败、且不能再在写线程上跑起来"。
- `ui/LoadTaskTest`（5 个）：含"结论在 300 毫秒后仍留得住"。
- `ui/LoadingDialogTextTest`（4 个）：已完成步骤的取字规则——最新结论优先于对话框自己记的旧文字、无结论时保留最终计数、都没有时退回步骤名。

## 手工检查

### Excel 打开两个 CSV，中文不乱码（AC 要求）

用 `AnalysisCache.write` 生成一份带中文的缓存（提交说明含中文逗号与 Emoji，文件路径为 `文档/说明，第一版.md`），再用本机 Excel（Office 14）打开两个文件只读读取单元格：

| 文件 | 结果 |
| --- | --- |
| `commits.csv` | 表头 `hash` 开头无 BOM 残留；`author_name` 读出"张同学"；`subject` 读出"修复登录页，调整样式 🎉" |
| `file_changes.csv` | `path` 读出"文档/说明，第一版.md"，中文逗号与目录分隔正常 |

结论：BOM + UTF-8 让 Excel 自动识别编码，中文与 Emoji 均不乱码。

> 备注：`author_time` 在 Excel 里显示为 `1.79E+09`，那是列宽引起的科学计数法（该列存的是 Unix 秒数），不是数据丢失；把列拉宽或用"数值"格式即可看到完整秒数。

### 其它手工项的自动化对应

下面这些在 issue 里都属于"手工检查"，本次没有重复点界面，而是由集成测试逐条覆盖（`RepositoryCacheTest` 用真实 git 仓库跑完整的 `load`）：

| 手工项 | 对应断言 |
| --- | --- |
| 首次打开写入缓存，状态栏"已读取全部提交并写入缓存" | `theSecondOpenComesFromTheCacheAndMatchesTheFirstExactly`（`FULL_BUILD`） |
| 再次打开命中，P2"检查缓存"写"缓存命中" | 同上（`HIT` 且 `describe()` 以"已从本地缓存加载（构建于 "开头） |
| 手删一行后提示"缓存损坏，已重新构建"，再打开回到命中 | `aTruncatedCacheIsRebuiltAndReported`（第三次打开必须是 `HIT`） |
| 删 `meta.json` 按"没有缓存"处理 | `aCacheWithoutMetaIsRebuilt` |
| 读写条时取消：不留 `meta.json` 与 `.tmp`，也不写仓库记录 | `cancellingWhileWritingTheCacheLeavesNothingBehind` |
| 关掉缓存后首次打开报"未启用缓存"而不是"还没有缓存" | `aDisabledCacheIsReportedAsDisabledEvenForARepositoryWithoutAnyRecord` |

界面冒烟（`LoadingDialog` 上的步骤文字、状态栏拼接）由 `LoadTaskTest` 与 `LoadingDialog` 的渲染逻辑保证；`javafx:run` 的点界面验证留给合并前的整体验收。

## 第二轮 review 的修正

| 意见 | 原因 | 修法 |
| --- | --- | --- |
| P1：P2 的结论仍可能被旧值遮蔽 | `done` 分支先取本实例的 `concluded`，而它可能只记着步骤名（P2 中途弹出），也可能记着已被改写的"缓存命中"（随后才发现 CSV 损坏） | 改为先取 `LoadTask` 按步骤留下的最新结论；新增 `LoadingDialogTextTest` 锁定四情形 |
| P2：`CacheMeta.parse` 漏捕 `JsonParseException` | `JsonSyntaxException` 不是 `IllegalState`/`IllegalArgument` 的子类，`inspect` 靠宽泛的 `RuntimeException` 掩盖了它，`read` 只捕 `IOException`，坏 JSON 会漏成未受检异常 | 补捕 `JsonParseException`；`AnalysisCacheTest` 增加"坏 JSON 时 `read` 抛 `CacheCorruptedException`"，并实测去掉捕获后该断言确实失败 |
| P2：`close` 先 `shutdownNow` 再清队列 | 正在执行的任务响应中断返回后，`drain()` 会抢在清空之前把本该作废的任务取走跑完 | 新增 `abortQueuedAndShutdown()`：锁内置 `aborted` 并清空队列 → `shutdownNow()` → 作废取出的 future；`takeNext` 见 `aborted` 直接退出；用例断言被放弃的任务确实没跑 |
| 代码异味：`write` 与 `runQueued` 骨架重复 | 两处各写一遍 submit/get/异常映射 | `write` 改用 `runQueued`；中断且取消标志已置位时返回 `CANCELLED` 而不是 `FAILED` |
| 代码异味：UUID 规范判断重复 | `CacheMeta.requireCanonicalUuid` 与 `JsonFieldReader` 各写一份 | 后者改为包级可见，前者复用 |

## 遗留

- 增量构建（`merge-base --is-ancestor` 判定与增量写入）：#14。`CacheMeta.buildMode` 已预留，当前只写 `FULL`。
- P8 的缓存开关、占用统计、"清除全部缓存"：随设置页接入（`AnalysisCache.setEnabled` / `delete` 已就绪）。
