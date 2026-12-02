# Issue #12 开发留档：P4 下钻、作者明细与子页记忆

- 对应 Issue：`#12`
- 依据文档：`docs/design/system-design.md`（§2.2.3 ①③⑤⑥、§2.3.1 T03/T07/T11/T20/T21/T22/T25、§2.3.3、§3.4.3、§3.6 ⑦⑧）
- 分支：`issue-12-stats-drilldown-tab-memory`（从 `main` `8294836` 起按纵向小任务分步推进）
- 补充确认的设计约定（开发文档未明确细节的决策留档）：
  1. **⑤ 作者增删行堆叠条形图口径、排序与下钻**：
     - 采用方案 B，与 ③ 作者提交次数柱状图保持一致：按提交数降序展示前 10 名，第 11 名及以后合并为“其他”（按合并总提交数参与降序排列，同分时真实作者排在“其他”之前），重名消歧与排除合并提交/二进制文件口径同 `#11`；
     - 即使某位作者（或“其他”）增删行均为 0（如仅有空提交、二进制文件或合并提交），仍保留一条并标注 `0`；
     - 点击非“其他”的作者条形同样触发 T11 下钻回到 P3 只看该作者，“其他”不可点击。
  2. **⑥ 作者明细表展示与排序规则**：
     - 列出筛选范围内的**全部**作者（不合并为“其他”），默认按提交数降序排列；
     - 无 `.mailmap` 出现重名不同邮箱时，“作者”列跨全部作者自动附邮箱前缀消歧（前缀仍重名时附完整邮箱），并在单元格悬停显示完整邮箱；
     - “最近提交”列统一通过 `TimeDisplay` 格式化（随设置页的时区模式与日期格式变化，未知时间显示 `未知`）；点击“最近提交”表头无论升序或降序排序，时间“未知”的作者固定排在末尾；点击行同样触发 T11 回到 P3。
  3. **① “修改筛选”聚焦目标**：点击 P4 统计范围条右侧“修改筛选”回到 P3 后，把焦点放到 `FilterBar` 的关键词输入框。
  4. **`lastActiveTab` 子页记忆边界**：
     - 空仓库同样遵循 `lastActiveTab`：若上次停留在 P4（空状态）后返回首页、切换仓库或关窗，下次打开直接进入 P4 空状态；
     - 在 `#16`（P6 书签笔记页）落地前，若 `repositories.json` 中记录的 `lastActiveTab` 为 `BOOKMARKS`，当前版本打开时安全回退进入 P3（`HISTORY`），离开或关窗时按当前实际停留的子页（`HISTORY` 或 `STATS`）覆写。

---

## 小任务 1：`StatsService` 作者增删行、全部作者明细与 `TimeDisplay` 时间格式化

### 完成内容
1. **`TimeDisplay` 可选时间格式化（[TimeDisplay.java](../../src/main/java/edu/pbl/gitviz/service/TimeDisplay.java)）**
   - 新增 `toDisplayTime(Optional<AuthorTime>)` 与 `format(Optional<AuthorTime>)`，让 P4 作者明细表的“最近提交”列继续复用全应用唯一的时间显示入口（支持 `COMMIT` / `LOCAL` 时区切换、格式设置与未知时间回退 `"未知"`）。
2. **作者增删行与作者明细聚合（[StatsService.java](../../src/main/java/edu/pbl/gitviz/service/StatsService.java)）**
   - 在 `summarize(...)` 的单遍 O(n) 遍历中同步累计每位作者的非合并、非二进制 `additions` 与 `deletions`：
     - 扩展 `AuthorBar` 携带 `additions`、`deletions` 及 `totalChangedLines()`，供 ⑤ 堆叠条形图直接与 ③ 共用前 10 名与“其他”分组数据；
     - 新增 `AuthorDetail` 记录与 `Report.authorDetails()`：按提交数降序列出全部作者（含 `label`、`displayName`、`email`、`commitCount`、`sharePercent`、`additions`、`deletions`、`latestCommitTime`），跨全部作者执行重名消歧。

### 自动化测试（TDD）
- [TimeDisplayTest.java](../../src/test/java/edu/pbl/gitviz/service/TimeDisplayTest.java)：新增 1 例（共 7 例），验证 `Optional<AuthorTime>` 在 `COMMIT` / `LOCAL` 模式及 `empty` 下的格式化。
- [StatsServiceTest.java](../../src/test/java/edu/pbl/gitviz/service/StatsServiceTest.java)：新增 2 例并补充 1 万条用例断言（共 12 例），覆盖合并提交/二进制排除、0 变更作者保留、未知时间 `empty`、前 10 + “其他”增删行汇总与按提交数排序、明细表展示全部作者并跨全部作者重名消歧。
- 运行 `.\mvnw.cmd test -Dtest=TimeDisplayTest,StatsServiceTest`：19 个用例全部通过，编译零警告。

---

## 小任务 2：`StatsChartFormat` 辅助方法与 P4 ⑤堆叠条形图、⑥作者明细表

### 完成内容
1. **文本与排序辅助（[StatsChartFormat.java](../../src/main/java/edu/pbl/gitviz/ui/StatsChartFormat.java)）**
   - 新增 `formatCommitBarTooltip(AuthorBar)` 与 `formatStackedLinesTooltip(AuthorBar)`：展示提交次数 / `+增 −删（合计）`，对真实作者附带“单击 → 查看其提交列表”提示，“其他”显示合并人数。
   - 新增 `formatAuthorDetailTooltip(AuthorDetail)`：悬停作者单元格时显示完整 `显示名 <邮箱>`（无邮箱时仅显示名称）。
   - 新增 `compareAuthorTimeUnknownLast(Optional<AuthorTime>, Optional<AuthorTime>, boolean)`：确保“最近提交”列无论是升序还是降序，时间未知（`empty`）均固定排在末尾。
2. **⑤ 作者增删行堆叠条形图与 ⑥ 作者明细表（[StatsView.java](../../src/main/java/edu/pbl/gitviz/ui/StatsView.java)、[WorkspaceView.java](../../src/main/java/edu/pbl/gitviz/ui/WorkspaceView.java)、[gitviz.css](../../src/main/resources/edu/pbl/gitviz/ui/gitviz.css)）**
   - ⑤ **作者增删行堆叠条形图**：与 ③ 共用前 10 名及合并“其他”分组、按提交数降序展示；绿色为新增行、红色为删除行，末尾标注千分位合计（0 变更作者保留一行并标注 `0`），右上角展示“增加 / 删除”图例；外层包 `ScrollPane` 防止高字号下裁剪。
   - ⑥ **作者明细表**：展示全部作者的“作者（重名已附邮箱前缀消歧，悬停看完整邮箱）、提交、占比、增加、删除、最近提交（统一走 `TimeDisplay`）”；支持点击任意列头排序（数值列按原始数值排序，最近提交列按时间戳排序且未知时间固定置后，三次点击恢复默认提交数降序）。
   - 响应式网格由 1×2 扩展为 2×2（宽度 `< 860px` 时自动堆叠为 4×1，不出现水平滚动条）；[WorkspaceView.java](../../src/main/java/edu/pbl/gitviz/ui/WorkspaceView.java) 刷新统计页时透传当前 `TimeDisplay`。
   - [gitviz.css](../../src/main/resources/edu/pbl/gitviz/ui/gitviz.css) 补充 `.stats-legend-*`、`.stats-stacked-*` 与 `.stats-author-table` 样式，全部沿用 `.root` 颜色变量。

### 自动化测试（TDD）
- [StatsChartFormatTest.java](../../src/test/java/edu/pbl/gitviz/ui/StatsChartFormatTest.java)：新增 2 个用例（共 7 例），覆盖柱状图/堆叠图/明细表悬停提示文案以及 `compareAuthorTimeUnknownLast` 升降序下未知时间始终排在末尾的边界。
- 运行 `.\mvnw.cmd test -Dtest=StatsChartFormatTest,StatsServiceTest`：19 个用例全部通过，91 个主类与 52 个测试类零警告编译通过。

---

## 小任务 3：T11 下钻回到 P3 与 ①“修改筛选”聚焦

### 完成内容
1. **“只看该作者”口径加固（[FilterState.java](../../src/main/java/edu/pbl/gitviz/service/FilterState.java)）**
   - `onlyAuthor(String)` 保持时间范围、包含合并提交、关键词等其他条件不变，支持无邮箱作者（`""`），并在已仅选中该作者时直接返回，避免无意义的重复重筛。
2. **可点击判断与点击态（[StatsChartFormat.java](../../src/main/java/edu/pbl/gitviz/ui/StatsChartFormat.java)、[StatsView.java](../../src/main/java/edu/pbl/gitviz/ui/StatsView.java)、[gitviz.css](../../src/main/resources/edu/pbl/gitviz/ui/gitviz.css)）**
   - `StatsChartFormat.drilldownEmail(AuthorBar)` 统一判定可下钻作者，“其他”合并项返回 `empty`。
   - ③ 作者提交次数柱状图、⑤ 作者增删行堆叠条形图均对真实作者启用手形光标与单击下钻，“其他”不可点击；⑥ 作者明细表点击任意非空行同样触发下钻。
   - ① 统计范围条右侧新增“修改筛选”按钮，点击后回到 P3 并把焦点放到 `FilterBar` 的关键词输入框。
3. **工作区跳转接线（[WorkspaceView.java](../../src/main/java/edu/pbl/gitviz/ui/WorkspaceView.java)）**
   - `drillDownToAuthor(email)` 先切回 P3（`showHistoryPanel()`）再调用 `filterState.onlyAuthor(email)`，避免在隐藏状态下多余重算统计；
   - `editFiltersFromStats()` 切回 P3 后通过 `Platform.runLater(historyView::focusKeyword)` 将光标置于关键词输入框。

### 自动化测试（TDD）
- [FilterStateTest.java](../../src/test/java/edu/pbl/gitviz/service/FilterStateTest.java)：新增 1 例（共 12 例），验证 `onlyAuthor` 保留自定义起止日期、合并提交与关键词并支持空邮箱作者。
- [StatsChartFormatTest.java](../../src/test/java/edu/pbl/gitviz/ui/StatsChartFormatTest.java)：新增 1 例（共 8 例），验证 `drilldownEmail` 对真实作者、无邮箱作者与“其他”的判定。
- 运行 `.\mvnw.cmd test -Dtest=FilterStateTest,StatsChartFormatTest`：20 个用例全部通过，编译零警告。

---

## 小任务 4：`lastActiveTab` 子页记忆、持久化接入与设计文档同步

### 完成内容
1. **记录模型与注册表持久化（[RepositoryRecord.java](../../src/main/java/edu/pbl/gitviz/model/RepositoryRecord.java)、[RepositoryRegistry.java](../../src/main/java/edu/pbl/gitviz/service/RepositoryRegistry.java)）**
   - `RepositoryRecord` 新增 `withLastActiveTab(ActiveTab)`。
   - `RepositoryRegistry` 新增 `updateLastActiveTab(String repoId, ActiveTab)`：按 `repoId` 查找当前记录，仅在子页真正变化时排队写入 `repositories.json`（只读模式与高版本文件继续由持久化层保护不写盘）。
2. **工作区与主窗口生命周期接线（[WorkspaceView.java](../../src/main/java/edu/pbl/gitviz/ui/WorkspaceView.java)、[MainWindow.java](../../src/main/java/edu/pbl/gitviz/ui/MainWindow.java)）**
   - **T03 打开恢复**：`WorkspaceView.setSession(..., resetFilters = true)` 按 `session.record().lastActiveTab()` 决定初始子页（空仓库停在 `STATS` 时直接进入 P4 空状态；P6 未落地前 `BOOKMARKS` 通过 `resolveSupportedTab` 安全回退到 `HISTORY`）；`F5` 刷新（`resetFilters = false`）仍保持内存中的当前子页。
   - **T07 / T20 / T21 / T25 写入时机**：切换子页（含 P4 / P3 / 下钻 / 修改筛选）只在内存中更新 `WorkspaceView.activeTab()`；返回首页（T20 及下拉框“打开其他…”）、在工作区成功切换其他仓库（T21，失败或取消不修改记录）以及关闭窗口（T25，`stage.setOnHidden` 中于 `workspaceView.clear()` 之前）将 `lastActiveTab` 写入 `repositories.json`，退出时等待单线程写盘完成（最多 3 秒）。
3. **设计文档同步（[system-design.md](../design/system-design.md)）**
   - 同步更新 §2.2.3 ①⑤⑥ 与 §2.3.1 表 4（T03、T11），补充确认后的口径：⑤ 按前 10 名 + “其他”按提交数降序、0 变更保留、可点击下钻；⑥ 展示全部作者与 `TimeDisplay` 格式化及未知时间固定置后排序；① “修改筛选”聚焦关键词输入框；空仓库与未接入 `#16` 前 `BOOKMARKS` 的恢复规则。

### 自动化测试（TDD）
- [RepositoryRecordTest.java](../../src/test/java/edu/pbl/gitviz/model/RepositoryRecordTest.java)：新增 1 例（共 10 例），验证 `withLastActiveTab` 只变更目标子页且保持其余字段不变。
- [RepositoryRegistryTest.java](../../src/test/java/edu/pbl/gitviz/service/RepositoryRegistryTest.java)：新增 1 例（共 12 例），基于 `@TempDir` + `TestRepo` 模拟关闭重启，验证正常仓库与空仓库停留在 `STATS` 写入后重新打开仍为 `STATS`，以及 `BOOKMARKS` 往返与覆写为 `HISTORY`。
- [WorkspaceTabTest.java](../../src/test/java/edu/pbl/gitviz/ui/WorkspaceTabTest.java)：新增 1 例，验证 `resolveSupportedTab` 对 `HISTORY`、`STATS`、`BOOKMARKS` 与 `null` 的映射。
- 运行 `.\mvnw.cmd test -Dtest=RepositoryRecordTest,RepositoryRegistryTest,WorkspaceTabTest`：23 个用例全部通过，编译零警告。

### 界面手工检查步骤（运行 `.\mvnw.cmd javafx:run` 核对）
1. **⑤ 堆叠条形图**：打开多作者仓库进入 P4，确认 ⑤ 展示前 10 名（超 10 人含“其他”）、按提交数降序排列，绿红分段比例与末尾千分位合计正确，右上角显示图例；打开有纯二进制文件或仅含合并提交的作者，确认保留一条且标注 `0`；悬停提示展示 `+增 / −删（合计）`。
2. **⑥ 作者明细表与排序**：核对 ⑥ 列出全部作者（含第 11 名及以后），默认按提交数降序；验证重名不同邮箱时“作者”列附邮箱前缀消歧、悬停显示完整邮箱；依次点击 6 个列头排序（含“最近提交”列升序/降序下时间“未知”固定排在最后，三次点击恢复默认序）；在设置页切换时区或格式后确认“最近提交”同步更新。
3. **T11 下钻与 ①“修改筛选”**：先在 P3 设定“近 30 天”和关键词（或“包含合并提交”），再切到 P4；分别点击 ③ 柱状图、⑤ 堆叠条形图、⑥ 明细表中的某位作者，确认均回到 P3 且只有作者条件替换为该作者、其余条件不变；确认“其他”在 ③ 与 ⑤ 上不可点击；再切回 P4 点击“修改筛选”，确认回到 P3 且光标聚焦在关键词输入框。
4. **`lastActiveTab` 子页记忆**：停留在 P4 时分别执行（a）点“首页”后再打开该仓库、（b）下拉框切换到另一仓库再切回、（c）关闭窗口后重启程序再打开该仓库、（d）工作区按 `Ctrl+O` 重新打开当前仓库或其子目录，确认均保持/回到 P4；切回 P3 再返回首页/关窗后重开确认回到 P3；在空仓库停留在 P4 后重开确认直接进入 P4 空状态；在工作区切库失败或取消后确认原记录未被修改。

---

## 代码审查与整改（`/code-review` 双轴并行审查）

- 审查基准：`main`（`8294836`）`...HEAD`（涵盖小任务 1～4）。
- **Standards 轴结论**：无违反 `AGENTS.md`、`docs/agents/domain.md` 或 `docs/design/system-design.md` 的硬性违例；提出 3 项可清理的重复逻辑（`StatsView` 点击下钻与提示绑定重复、`StatsView.sizedTableColumn` 与 `HistoryView.sized` 重复、`StatsView.bindStackedWidths` 重复绑定及布尔参数）与 1 项扁平数据记录权衡说明（`AuthorBar`/`AuthorDetail` 保持扁平以利调用可读性）。
- **Spec 轴结论**：无范围蔓延，全部变更均对应 Issue `#12` 与补充确认约定；发现 2 项真实边界缺陷：
  1. [StatsView.java](../../src/main/java/edu/pbl/gitviz/ui/StatsView.java)：`AuthorDetail` 不含 `TimeDisplay`，当仅切换时区或时间格式且命中集合不变时，`authorTable.getItems().setAll(...)` 会因条目 `equals` 相同而跳过重绘“最近提交”列；
  2. [MainWindow.java](../../src/main/java/edu/pbl/gitviz/ui/MainWindow.java)：在工作区停留于 `STATS` 时按 `Ctrl+O` 重新打开当前仓库（含子目录）会因 `repoId` 相同跳过保存，被旧盘面记录重置回 `HISTORY`。
- **整改提交内容**：
  1. 在 [StatsView.java](../../src/main/java/edu/pbl/gitviz/ui/StatsView.java) 的 `renderAuthorTable()` 末尾补充 `authorTable.refresh()`，同时提取 `attachAuthorDrilldown`、`isPrimarySingleClick`、`installChartTooltip` 与 `SegmentWidths` / `computeSegmentWidths`（用单个 `ObjectBinding` 替代布尔选择与双份绑定）。
  2. 在 [UiSupport.java](../../src/main/java/edu/pbl/gitviz/ui/UiSupport.java) 提取 `sizedColumn(...)`，统一替换 [HistoryView.java](../../src/main/java/edu/pbl/gitviz/ui/HistoryView.java) 与 [StatsView.java](../../src/main/java/edu/pbl/gitviz/ui/StatsView.java) 的重复列宽配置。
  3. 在 [RepositorySession.java](../../src/main/java/edu/pbl/gitviz/service/RepositorySession.java) 新增 `withLastActiveTab(ActiveTab)` 并在 [MainWindow.java](../../src/main/java/edu/pbl/gitviz/ui/MainWindow.java) 的加载成功回调中于 `countsAsOpen && sameRepoId` 时保留当前 `workspaceView.activeTab()`；在 [RepositorySessionTest.java](../../src/test/java/edu/pbl/gitviz/service/RepositorySessionTest.java) 补充 1 例验证。
- **PR #40 合并前细节收口（Review #6144527651）**：移除未使用的 `stats-stacked-row-other`、`AuthorDetail.totalChangedLines()` 与 `AuthorBar` 7 参兼容重载，抽离 `StatsChartFormat.formatAuthorWithEmail` 消除邮箱拼接重复，并清理文末多余空行。
- **最终全量验证**：整改后运行 `.\mvnw.cmd test`（`-Dfile.encoding=GBK`，`-Xlint:all`），91 个主类与 53 个测试类零警告编译通过，**372 个测试全部通过（0 失败、0 错误、0 跳过）**。
