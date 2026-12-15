# 交付验收报告

对应 issue：`#21 交付验证：验收走查、大仓库实测、README 与测试说明`  
验证环境：Windows 11（10.0，amd64，24 个逻辑核），JDK 17.0.21（Microsoft），Git 2.55.0，2026-12-15。  
自动化测试：全量 637 个用例全部通过（`./mvnw test`，输出摘要见 [test-summary.log](test-summary.log)）。

本报告记录四类证据：

1. 开题第七章 6 条验收标准的逐条验证结果与截图；
2. 系统设计文档 §2.3.4 四个典型场景的走查结果（可复现脚本 `DeliveryWalkthrough`，40 项全部通过，日志见 [walkthrough.log](walkthrough.log)）；
3. Windows 中文路径 + 中文提交说明仓库的完整走查；
4. 上万次提交公开仓库的关键耗时与缓存体积实测（已写回 [system-design.md](../design/system-design.md) §2.2.2、§2.2.3、§2.2.6、§2.3.4、§3.5、§3.8）。

说明：界面走查通过启动真实 `MainWindow` 的截图工具 `ScreenshotLauncher` 驱动完成，覆盖 P1、P3、P3 筛选生效、P4、P5、P6、带最近记录的 P1、P8、P9；保存到 `docs/screenshots/` 的截图即由该工具在中文路径演示仓库上截取。依赖真实鼠标拖放、多显示器、Excel 客户端的项目不在脚本内，单独列在 [测试说明 §5](../testing.md) 的手工检查清单中。

---

## 1. 开题第七章验收标准逐条结果

| # | 验收标准 | 验证方式与结果 | 证据 |
| :---: | --- | --- | --- |
| 1 | 能够选择有效的本地 Git 仓库并显示提交历史 | **通过**。真实界面打开中文路径仓库（23 条提交、3 位作者、含合并提交），P1 欢迎页 → P3 提交列表渲染正常；服务层走查确认首次打开全量构建、提交与中文说明完整。 | [p1-welcome.png](../screenshots/p1-welcome.png)、[p3-history.png](../screenshots/p3-history.png)、`walkthrough.log` |
| 2 | 能够按作者或时间筛选提交记录 | **通过**。真实界面 P3 筛选栏含作者、时间范围、起止日期、包含合并提交、关键词、筛选方案；截图 [p3-filtered.png](../screenshots/p3-filtered.png) 是筛选生效状态（作者“张明”+ 关键词“筛选”，列表显示 3 / 23 条，“重置”可用）；走查脚本验证按作者 + 关键词命中 2 条、按时间范围（2026-12）命中 6 条且全部落在 2026 年 12 月、点“重置”后恢复全部条件；相对时间范围按注入的“今天”重算（`FilterPresetServiceTest`）。 | [p3-filtered.png](../screenshots/p3-filtered.png)、[p3-history.png](../screenshots/p3-history.png)；`walkthrough.log`；`CommitFilterTest`、`FilterStateTest` |
| 3 | 能够展示至少一种作者贡献统计图表和一种时间分布图表 | **通过**。真实界面 P4 展示作者提交次数柱状图（3 位作者）、时间分布折线图、增删行堆叠条与作者明细；走查脚本确认 `StatsService.summarize` 输出 3 位作者的柱子与 8 个时间桶。 | [p4-stats.png](../screenshots/p4-stats.png)；`walkthrough.log`；`StatsServiceTest` |
| 4 | 能够查看选定提交涉及的文件及文本差异 | **通过**。真实界面 P5 打开提交「补充筛选引擎测试」，左侧显示变更文件清单（含增删行数），右侧显示新增代码的文本差异；走查脚本通过 `DiffService` 读取目标提交的文件清单与文本差异（`diff != null`），中文文件路径 `docs/需求说明.md` 另在缓存 `file_changes.csv` 中核对。 | [p5-diff.png](../screenshots/p5-diff.png)；`walkthrough.log`；`DiffServiceTest` |
| 5 | 面对无效路径、非 Git 目录或 Git 命令失败时，能够显示明确提示而非直接崩溃 | **通过**。`DeliveryWalkthrough` 验证非 Git 目录得到 `NOT_A_REPOSITORY`、不存在路径得到 `PATH_MISSING`，提示标题与说明为中文，失败后不产生仓库记录、不创建 `repositories.json` 与缓存目录；真实界面截图展示 P9“所选文件夹不是 Git 仓库”的标题、原因、路径与“重新选择…”/“关闭”按钮。其余错误类型由 `ErrorInfoTest` / `ErrorTypeTest` 覆盖。 | [p9-error.png](../screenshots/p9-error.png)；`walkthrough.log`；`ErrorInfoTest`、`ErrorTypeTest` |
| 6 | 提交项目源代码、README、开题报告和必要的测试说明 | **通过**。源代码在 `src/`；[README](../README.md) 包含简介、功能截图、运行要求、构建/运行/测试命令与数据目录说明；开题报告在 [proposal.md](../design/proposal.md)；测试说明在 [testing.md](../testing.md)，按 §3.8 逐条映射到测试类并列出需手工检查项。 | 仓库文件本身 |

## 2. §2.3.4 四个典型场景走查

走查脚本 `DeliveryWalkthrough` 用真实 Git 仓库与独立的持久化数据目录（通过 `PersistenceService.open` 指向 `target/验收演示/完整走查/用户数据/.gitviz`，与真实的 `~/.gitviz` 同构，不触碰用户目录）执行，覆盖服务层与持久化层的完整调用链；界面截图用于核对页面呈现。日志：[walkthrough.log](walkthrough.log)。

服务层走查仓库 `target/验收演示/完整走查/repo` 有 15 条提交（场景二新增 2 条后为 17 条），界面截图使用另一个 23 条提交的演示仓库 `target/验收演示/第9组-记账本/repo`；两者都是中文路径、中文提交说明的仓库，场景走查按服务层仓库计数，截图只用于核对页面呈现。

### 场景一：首次使用，分析小组的课程项目仓库

| 步骤 | 预期 | 实际结果 |
| --- | --- | --- |
| 启动程序进入 P1 | 显示欢迎页、Git 版本状态与最近仓库列表 | 真实窗口截图通过（[p1-welcome.png](../screenshots/p1-welcome.png)）；首次数据目录为空，最近列表为空 |
| 打开仓库 | P2 校验并全量构建，进入 P3 看到按时间倒序的提交 | 全量构建成功，获得 15 条提交（含 1 条合并提交）、中文提交说明原样保留；真实窗口 P3 显示 23 条演示仓库提交（[p3-history.png](../screenshots/p3-history.png)） |
| 筛选 | 按作者、时间、关键词等条件筛选后列表即时更新 | 作者 + 关键词命中 2 条；时间范围 2026-12 命中 6 条且全部落在该月；点“重置”后恢复全部条件；均符合预期 |
| 查看统计 | P4 显示同一范围内的作者柱状图与时间分布 | 3 位作者柱状图、8 个时间桶（[p4-stats.png](../screenshots/p4-stats.png)） |
| 查看差异 | 进入 P5 看到文件清单与文本差异 | 文件清单与新增代码差异正常（[p5-diff.png](../screenshots/p5-diff.png)） |
| 添加书签与笔记 | 保存后立即写入 `bookmarks.json` | `saveEdits` 成功并排队写盘，`bookmarks.json` 持久化包含该笔记 |
| 返回并保存筛选方案 | Esc 返回、重置恢复全部；保存方案并设默认 | 方案“张明近 30 天”保存成功并成为默认方案，`defaultPresetId` 写入仓库记录 |
| 关闭窗口 | 保存窗口状态与当前子页后退出 | 设置写入窗口位置/尺寸（120, 80, 1100×700，分隔 0.6）与 `lastActiveTab = STATS`；重启后恢复 |

### 场景二：一周后再次打开同一仓库

| 步骤 | 预期 | 实际结果 |
| --- | --- | --- |
| 重新启动 | 窗口状态、上次子页、默认方案、书签都还在 | 窗口位置尺寸恢复；默认方案恢复；`lastActiveTab = STATS`；书签 1 条仍有效 |
| 无新提交时打开 | 缓存直接命中，直接进入 P3/P4 | `已从本地缓存加载`（HIT），统计直接就绪，15 条提交与首次完全一致 |
| 默认方案自动应用 | 自动按方案条件筛选 | 自动应用后作者集合为 1 位（近 30 天） |
| 组员新增提交后打开 | 判断旧 head 为新 HEAD 祖先，只读新增提交并增量更新 | 新增 2 条提交后打开：`已增量更新 2 条`，提交数变为 17；与全新数据目录的全量构建逐条一致 |
| 改写历史（amend） | 转为全量构建；对应书签标为“已失效”并保留快照 | `已读取全部提交并写入缓存`（全量），最新提交变为“改写后的提交说明”；该书签 `valid() == false`，笔记与快照标题“补充金额区间筛选说明”保留 |

小仓库实测（23 条提交）缓存命中打开中位数 236 ms，未出现 P2；一万条提交的仓库实测约 0.3–0.4 秒（见第 4 节），会短暂出现 P2 后关闭。原设计“预计不到 300 毫秒”已按实测结果在 `system-design.md` §2.2.6、§2.3.4 修正。

### 场景三：选错了目录

| 步骤 | 预期 | 实际结果 |
| --- | --- | --- |
| 选择普通文档文件夹 | 校验失败，弹出 P9 说明该目录及上级目录中没有 `.git` | 抛出 `OpenFailure(NOT_A_REPOSITORY)`，标题“所选文件夹不是 Git 仓库”，说明中文可读；真实界面截图见 [p9-error.png](../screenshots/p9-error.png) |
| 不留痕迹 | 不写任何文件，不留下无效最近记录 | `repositories.json` 未创建、最近列表为空、无缓存目录 |
| 点“重新选择…” | 回到目录选择并成功打开正确仓库 | 后续用正确仓库路径打开成功（场景一） |

### 场景四：维护最近仓库列表

| 步骤 | 预期 | 实际结果 |
| --- | --- | --- |
| 移除前统计 | P9 说明将影响的书签、方案与缓存大小 | 统计为书签 2、方案 1、缓存 4,856 字节 |
| 选择“保留书签与方案” | 记录归档、缓存删除、书签与方案保留 | 记录 `archived = true` 且不再出现在最近列表；缓存目录删除；书签 2 条、方案 1 个保留 |
| 再次打开该仓库 | 书签与方案自动恢复 | 重新打开后记录取消归档，书签 2 条、方案 1 个仍在 |
| 选择“一并删除” | 按书签 → 方案 → 记录 → 缓存的顺序删除且无孤儿 | 书签 2、方案 1、记录、缓存全部删除；内存与文件中无孤儿数据（跨步骤崩溃顺序由 `RepositoryRemovalServiceTest#aCrashAfterAnyStepLeavesNoOrphanedUserData` 覆盖） |

最近列表本身的界面呈现见 [p1-welcome-recent.png](../screenshots/p1-welcome-recent.png)（打开过仓库后回到 P1，列表显示该仓库、提交数与最后打开时间）；移除与归档的右键菜单交互属手工检查项，见 [测试说明 §5](../testing.md)。

## 3. Windows 中文路径与中文提交说明走查

| 检查项 | 结果 |
| --- | --- |
| 仓库位于中文路径 | 走查与截图使用 `target/验收演示/第9组-记账本/repo`、`target/验收演示/完整走查/repo`，路径含中文与汉字目录名，打开正常 |
| 中文提交说明 | 15 条/23 条提交说明均为中文，P3 列表、提交摘要与差异页显示正常；`commits.csv` 内容含中文且可读 |
| 中文文件名与路径 | 变更文件含 `docs/需求说明.md`，走查脚本核对缓存 `file_changes.csv` 原样保留 |
| 缓存编码 | `commits.csv`、`file_changes.csv` 以 UTF-8 BOM 开头、CRLF 换行，可被中文 Windows Excel 识别；自动化断言见 `AnalysisCacheTest` 与 `DeliveryWalkthrough` |
| 含中文的界面截图 | [p1-welcome.png](../screenshots/p1-welcome.png)、[p3-history.png](../screenshots/p3-history.png)、[p4-stats.png](../screenshots/p4-stats.png)、[p5-diff.png](../screenshots/p5-diff.png)、[p6-bookmarks.png](../screenshots/p6-bookmarks.png) |

## 4. 大仓库实测

### 4.1 方法与可复现命令

- 被测仓库：公开仓库 `apache/commons-lang`（master @ `59ab5996`），**10,336 次提交、29,542 条文件变更、357 位作者**，`.git` 约 37 MB。
- 脚本：`src/test/java/edu/pbl/gitviz/service/DeliveryBenchmark.java`，模拟界面打开仓库的调用顺序：
  1. 首次全量打开：`loadStage1`（首屏可见，仅元数据）→ `completeFullStats`（补全文件变更统计）→ `writeCacheForSession`（写缓存）；
  2. 缓存命中打开：同一数据目录再次 `loadStage1`，取 5 次中位数（首次运行含 JIT 预热，不计入）；
  3. 增量打开：在仓库新增 5 条提交后，用同一数据目录 `loadStage1`；
  4. 一次筛选：`CommitFilter.matching` 在内存中遍历全部提交，取 50 次中位数（先预热 10 次）；
  5. 一次统计：`StatsService.summarize` 对全量提交取 30 次中位数。
- 原始输出：[benchmark-commons-lang-open.log](benchmark-commons-lang-open.log)、[benchmark-commons-lang-incremental.log](benchmark-commons-lang-incremental.log)、[benchmark-demo-small.log](benchmark-demo-small.log)。

### 4.2 实测结果与设计估算对比

| 指标 | 设计估算 | 实测 | 对比结论 |
| --- | --- | --- | --- |
| 首次全量打开（大型仓库） | 未量化 | 首屏（阶段一）**588 ms**；阶段二统计 **7,206 ms**；写缓存 **421 ms**；合计 **8,287 ms** | 首屏不到 1 秒；全量统计与写缓存在后台完成 |
| 首次全量打开（小仓库 23 条） | — | 首屏 422 ms；阶段二 136 ms；写缓存 97 ms；合计 715 ms | — |
| 缓存命中打开（大型仓库） | 不到 300 ms | 10,336 条：中位数 **386 ms**（308–463 ms）；10,341 条：中位数 **295 ms**（256–375 ms） | 与 300 ms 估算接近；万条规模可能超过 300 ms，已更新设计文档中“P2 不出现”的表述 |
| 缓存命中打开（小仓库 23 条） | 不到 300 ms | 中位数 **236 ms**（216–276 ms） | 符合 |
| 增量打开（大型仓库，新增 5 条） | 数秒内 | **968 ms**，状态“已增量更新 5 条” | 符合 |
| 一次筛选（大型仓库） | 数毫秒 | 仅作者（命中 3,491 条）：中位数 **0.40–2.01 ms**、P95 0.48–3.48 ms；作者 + 近 90 天 + 关键词（命中 38 条）：中位数 **0.91–1.33 ms**、P95 1.23–3.52 ms | 优于估算 |
| 一次统计（大型仓库） | 几十毫秒 | 全量 10,336 条：中位数 **7.67 ms**；全量 10,341 条：中位数 **2.90 ms**；筛选后 38 条：**< 0.1 ms**；全量 P95 4.63–10.32 ms、筛选后 P95 0.15–0.63 ms | 优于估算 |
| 缓存体积（大型仓库） | 约 6 MB（1 万提交、4 万变更） | **5.14 MB** = 5,384,785 字节：`commits.csv` 2,060,801 B、`file_changes.csv` 3,323,663 B、`meta.json` 321 B | 与估算一致；每提交行约 199 B、每文件变更行约 112 B |

说明：缓存命中与增量耗时包含检查路径、Git 环境、读取 HEAD、校验缓存与解析 CSV；筛选/统计只度量内存计算，不含界面渲染与关键词 300 ms 防抖。两次独立进程运行（全量打开后、增量更新后）的结果分别列入，差异主要来自系统文件缓存与 JIT 状态。

设计文档同步位置：`system-design.md` §2.2.2（筛选）、§2.2.3（统计）、§2.2.6(a)（P2 300 ms）、§2.3.4 场景二（缓存命中/增量）、§3.5（缓存体积）、§3.8 末尾新增「实测结果（2026-12-15）」。

## 5. 走查中观察到的差异与处理

| 观察 | 处理 |
| --- | --- |
| 万条提交仓库缓存命中实测 295–386 ms，超过设计估算“不到 300 毫秒”，按 300 ms 阈值 P2 在该规模下会短暂出现 | 已把实测结果写回 `system-design.md` §2.2.6、§2.3.4 与 §3.8；小仓库 236 ms 仍满足 300 ms。属设计估算修正，不属功能缺陷，不单开 issue。P2 是否真的弹出与关闭属真机行为，列入 [测试说明 §5](../testing.md) 第 6 项人工复核 |
| P1 路径输入框下方的提示文字在默认窗口宽度下以省略号截断（“也可以选择其中的任…”） | 属视觉规格红线（无文字截断）范围，已由 #67「双主题 × 双分辨率全页视觉走查与红线验收」跟踪；为避免重复不另开 issue，建议在 #67 一并处理 |
| P3 提交列表的“提交时间”与“哈希”列在默认窗口宽度下同样以省略号截断（`2026-12-14 15…`、`d7cd2…`），见 [p3-history.png](../screenshots/p3-history.png) 与 [p3-filtered.png](../screenshots/p3-filtered.png) | 同属视觉规格红线（无文字截断）范围，一并交由 #67 跟踪，不另开 issue |
| 其余四场景与设计文档 §2.3.4 行为一致：增量=全量、历史改写书签失效、失败不留记录、归档恢复、一并删除无孤儿 | 未发现需要新开 issue 的功能差异 |

## 6. 自动化测试与交付物核对

- 全量测试命令：`.\mvnw.cmd test`（本机使用 `JAVA_HOME=$HOME/.jdks/ms-17.0.21.0.2 ./mvnw test`），结果 **Tests run: 637, Failures: 0, Errors: 0, Skipped: 0**（2026-12-15，已同步 main 上 #77 的测试）。
- 新增/更新的交付物：
  - `README.md`：功能、截图、运行要求、构建/运行/测试命令、`~/.gitviz` 每个文件的说明与可删除性；
  - `docs/testing.md`：测试情况说明、§3.8 映射、手工检查清单；
  - `docs/delivery/acceptance-report.md`：本报告；同目录保存走查日志与实测日志（`walkthrough.log`、`benchmark-*.log`）及测试摘要 `test-summary.log`；
  - `docs/design/system-design.md`：实测结果与估算修正；
  - `docs/screenshots/*.png`：当前界面功能截图（P1、P3、P3 筛选生效、P4、P5、P6、带最近记录的 P1、P8、P9 共 9 张）；
  - `src/test/java/edu/pbl/gitviz/service/DeliveryBenchmark.java`、`src/test/java/edu/pbl/gitviz/delivery/DeliveryWalkthrough.java`、`ScreenshotApp.java` / `ScreenshotLauncher.java`：可复现的实测、走查与截图脚本（非 JUnit，不改变 637 个自动化用例的数量）。
- 未在本报告脚本内覆盖、仍列入手工检查清单的项目：用 Excel 实际打开 CSV、多显示器窗口位置恢复、真实鼠标拖放/系统目录选择器、场景三的“重新选择…”（T05）与场景四的右键移除菜单、打开后界面确实停在 P4 的确认、P2 进度与取消操作、P7/P10 对话框交互、全视觉矩阵检查（#67）。走查脚本覆盖的是服务层与持久化层的完整调用链，界面呈现由截图核对。
