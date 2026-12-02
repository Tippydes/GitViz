# Issue #11 开发留档：P4 贡献统计（作者柱状图与时间分布折线图）

- 对应 Issue：`#11`
- 依据文档：`docs/design/system-design.md`（§1.2、§1.3、§2.1、§2.2.3 ①②③④⑦、§2.3.1 T07/T22、§2.3.3、§3.1 表 6）
- 分支：`issue-11-contribution-stats`（从 `main` `5178a20` 起按纵向小任务分步推进）
- 补充确认的设计约定：
  1. **日期范围、时间跨度与粒度阈值**：统计时间跨度与折线图起止优先取当前筛选条件指定的起止日期（未限定端回退到实际命中提交的最早 / 最晚显示日期）；天数按含首尾的日历日计算（`ChronoUnit.DAYS.between(start, end) + 1`，单日为 `1 天`），`<= 14` 天按日、`<= 180` 天按周、`> 180` 天按月。
  2. **粒度切换与筛选联动**：界面保持“日 / 周 / 月”三键切换；当筛选日期范围改变或打开新仓库时恢复按跨度自动选择，同一日期条件下手动切换立即生效且 `F5` 刷新保留当前选择。
  3. **“其他”柱排序与重名区分**：作者超过 10 人时，第 11 名及以后合并为“其他”，并按合并后的总提交数参与降序排列（同提交数时真实作者排在“其他”之前）；无 `.mailmap` 导致显示名相同时，标签自动附邮箱前缀消歧（前缀仍重名时回退完整邮箱）。
  4. **合并提交文件变更口径、卡片细节、空状态与 F5 刷新**：勾选“包含合并提交”后仅计入提交数与时间分布，增删行与变更文件数均不计入；第 4 张概览卡片在 `+增 −删` 下方附带“涉及 N 个变更文件（含 M 个二进制）”；空结果保留统计范围条、概览卡片（无提交时数值为 0，设定了日期范围时仍保留筛选跨度）与口径说明，图表区展示空状态提示（筛选为空时附“重置筛选”链接）；在 P4 按 `F5` 刷新后停留在 P4。

---

## 小任务 1：`StatsService` 核心模型与单遍统计聚合

### 完成内容
1. **时间粒度模型（`edu.pbl.gitviz.service.TimeGranularity`）**
   - 新增 [TimeGranularity.java](../../src/main/java/edu/pbl/gitviz/service/TimeGranularity.java)：定义 `DAY`（日）、`WEEK`（周，以周一为起点）、`MONTH`（月，对齐到月初）三种粒度，封装按含首尾日历天数的自动粒度阈值判断（`<= 14` 按日、`<= 180` 按周、`> 180` 按月）以及各粒度的时间桶归属与步进方法。
2. **贡献统计聚合（`edu.pbl.gitviz.service.StatsService`）**
   - 新增 [StatsService.java](../../src/main/java/edu/pbl/gitviz/service/StatsService.java)：
     - 对筛选后的提交列表执行一次 O(n) 遍历，同步计算总提交数、合并提交数、按小写邮箱识别的参与作者数（显示名取时间最晚提交使用的名字，空白名复用 [Authors.java](../../src/main/java/edu/pbl/gitviz/service/Authors.java) 的 `displayNameOf` 规则回退邮箱或“（未知作者）”）、非合并提交的新增/删除行数及变更文件数/二进制文件数、时间跨度起止日与含首尾天数、活跃天数；
     - 柱状图聚合支持最多前 10 位作者，超过 10 人时将第 11 名及以后合并为“其他”并按合并总提交数参与降序排列；同显示名不同邮箱时自动附邮箱前缀（或完整邮箱）消歧，保证类目标签唯一。

### 自动化测试（TDD）
- 新增 [StatsServiceTest.java](../../src/test/java/edu/pbl/gitviz/service/StatsServiceTest.java)：5 个用例覆盖合并提交勾选前后的提交数/增删行/变更文件数与二进制计数、小写邮箱合并与最新显示名及空白名回退、10 人不合并与 15 人“其他”按总数降序排位、同名不同邮箱/同前缀/真实作者名为“其他”的类目消歧、以及全量/有界/单边自定义/未知时间（1970 以前）的日期跨度边界。
- 运行 `.\mvnw.cmd test -Dtest=StatsServiceTest`：5 个用例全部通过（0 失败，编译无警告）。

---

## 小任务 2：时间分布折线分桶、范围文案格式化与性能验证

### 完成内容
1. **折线图时间分桶（`StatsService.Report.timeline` / `StatsService.TimeBucket`）**
   - 更新 [StatsService.java](../../src/main/java/edu/pbl/gitviz/service/StatsService.java)：将 `StatsService.Report` 收口为不可变类并封装按日计数的内部映射 `countsByDay`，实现 `timeline(TimeGranularity)` 按需在 O(D + B) 时间内生成连续时间序列（无需重扫提交列表）：
     - `DAY`：按自然日连续步进，空档日补 `0`；
     - `WEEK`：统一对齐到每周一（`previousOrSame(MONDAY)`），跨周空档补 `0`；
     - `MONTH`：按自然月（每月 1 日）连续步进，跨年空档补 `0`；
     - 日期归属严格基于 `TimeDisplay.displayDate(commit)`，随提交者时区 / 本机时区自动重算边界。
2. **统计范围说明格式化（`StatsService.describeScope`）**
   - 新增 `describeScope(DateRange, FilterCriteria, List<Authors.Summary>)`，统一生成 P4 顶部“统计范围”一句说明（作者、时间范围、是否含合并提交及可选关键词）。

### 自动化测试（TDD）
- 扩充 [StatsServiceTest.java](../../src/test/java/edu/pbl/gitviz/service/StatsServiceTest.java) 新增 5 个用例（累计 10 个）：
  - 粒度阈值边界：`1` / `14` 天（按日）、`15` / `180` 天（按周）、`181` 天（按月），涵盖直接阈值与真实起止跨度；
  - 空档补 0、周一起点与跨年按月连续桶验证；
  - 跨午夜、跨周边界的 `COMMIT` vs `LOCAL` 时区归日验证；
  - 全量 / 近 30 天 / 单边自定义 / 多作者 / 关键词的范围说明文案验证；
  - 10,000 条提交（含合并提交与文件变更）统计与折线分桶性能测试。
- 运行 `.\mvnw.cmd test -Dtest=StatsServiceTest`：10 个用例全部通过（0 失败，编译无警告）。

---

## 小任务 3：P4 贡献统计页面（`StatsView`、`StatsChartFormat` 与样式）

### 完成内容
1. **图表格式与整数刻度辅助（`StatsChartFormat`）**
   - 新增 [StatsChartFormat.java](../../src/main/java/edu/pbl/gitviz/ui/StatsChartFormat.java)：提供千分位数字格式化、百分比保留 1 位小数、变更文件与二进制统计文案、带柱顶留白（约 15%）的整数 Y 轴自适应刻度（`niceYAxis`，消除 `0.5` 等小数刻度）、日/周/月 X 轴与悬停文案格式化，以及多桶场景 X 轴标签步长稀释（`tickLabelStride`）。
2. **P4 贡献统计页面（`StatsView`）**
   - 新增 [StatsView.java](../../src/main/java/edu/pbl/gitviz/ui/StatsView.java)：
     - **① 统计范围条**：展示一句当前范围说明与“与提交历史页共享筛选条件”提示；
     - **② 概览卡片**：提交总数（含合并提交时附注合并次数）、参与作者数、时间跨度 / 活跃天数（附起止日期范围）、代码变更行（`+增` / `−删` 与“涉及 N 个变更文件（含 M 个二进制）”）；
     - **③ 作者提交次数柱状图**：按提交数降序展示前 10 名及合并后的“其他”（灰蓝色区分布局），柱顶显示次数，悬停显示次数、占比（“其他”附带合并人数，消歧标签附完整邮箱）；
     - **④ 提交时间分布折线图**：支持“日 / 周 / 月”三键切换与筛选日期范围变更/新开仓库时自动恢复默认粒度，使用 `NumberAxis` 整数索引配合自定义标签格式器实现无裁剪、等步长稀疏日期刻度，悬停数据点显示精确时间段与提交数；
     - **⑦ 口径说明与 `.mailmap` 帮助**：底部展示不代表个人工作量或代码质量及合并提交口径说明，并提供悬停提示与点击弹窗讲解 `.mailmap` 多邮箱合并机制；
     - **响应式与空状态**：外层 `ScrollPane` 禁用水平滚动条，视口宽度低于阈值时概览卡片转为 2×2、图表网格转为上下堆叠；空仓库或筛选结果为空时保留范围条、全 0 概览卡片与口径说明，图表区展示空状态提示及“重置筛选”链接。
3. **样式表（`gitviz.css`）**
   - 在 [gitviz.css](../../src/main/resources/edu/pbl/gitviz/ui/gitviz.css) 中补充 `.stats-*` 卡片、三段粒度按钮组、柱状图（含 `.stats-bar-other`）与折线图样式，沿用 `.root` 色彩变量。

### 自动化测试（TDD）
- 新增 [StatsChartFormatTest.java](../../src/test/java/edu/pbl/gitviz/ui/StatsChartFormatTest.java)：4 个用例覆盖数字与文件变更文案、整数 Y 轴留白刻度、日/周/月轴标签与悬停文案、X 轴标签步长稀释。
- 运行 `.\mvnw.cmd test -Dtest=StatsChartFormatTest`：全部 86 个主类（含 `StatsView`）与 48 个测试类零警告编译通过，4 个用例全部通过。

---

## 小任务 4：工作区导航集成、快捷键、设计文档同步与全量验证

### 完成内容
1. **筛选结果共享与重置入口（`HistoryView`）**
   - 更新 [HistoryView.java](../../src/main/java/edu/pbl/gitviz/ui/HistoryView.java)：新增不可变快照 `FilterResult(criteria, commits)` 与 `filterResultProperty()`，让 P3 与 P4 共用同一次 `CommitFilter.matching(...)` 的结果而无需重复筛选；暴露 `resetFilters()` 供 P4 空状态里的“重置筛选”链接直接复用。
2. **工作区外壳集成与 F5 子页停留（`WorkspaceView`、`MainWindow`）**
   - 更新 [WorkspaceView.java](../../src/main/java/edu/pbl/gitviz/ui/WorkspaceView.java)：
     - 左侧导航新增“贡献统计”按钮（`Ctrl+2`），在工作区 `contentHost` 中实现 P3 / P4 原地切换而不重读仓库（T07）；
     - 在内存中跟踪当前活跃子页 `ActiveTab`：打开新仓库（`resetFilters = true`）时回到 P3 并清除旧的手动粒度选择；按 `F5` 刷新（`resetFilters = false`）时停留在当前子页（P4 刷新仍留 P4）并保留手动粒度；
     - 仅在 P4 可见时刷新图表与计算统计，隐藏期间标记脏状态并在切入 P4 时立即按最新筛选与时区更新；
     - 状态栏在 P4 下显示“共 X 条提交 · 统计范围内 Y 条 · Z 位作者”与“F5 刷新 · Ctrl+1 提交历史 · Ctrl+2 贡献统计”，并在 P4 下屏蔽 `Ctrl+F`（仅 P3 聚焦筛选框）。
   - 更新 [MainWindow.java](../../src/main/java/edu/pbl/gitviz/ui/MainWindow.java)：注册 `Ctrl+2` 全局快捷键切换到贡献统计页。
3. **设计文档同步（`system-design.md`）**
   - 更新 [system-design.md](../design/system-design.md) §2.2.3 与 §2.3.1 表 4 T22，补齐已确认的时间跨度口径（优先筛选起止、含首尾日历日）、“其他”按总数参与降序及同名消歧、粒度切换自动恢复规则、合并提交排除文件变更、空状态表现与 `F5` 子页停留规则。

### 全量测试与验证
- 运行 `.\mvnw.cmd test`（`-Dfile.encoding=GBK`、`-Xlint:all`）：86 个主类与 48 个测试类零警告编译通过，**342 个测试全部通过（0 失败，0 错误，0 跳过）**。
- 需要人工走查（JavaFX 界面按项目约定不写无头测试）：
  1. 打开仓库后点击左侧“贡献统计”或按 `Ctrl+2` 进入 P4（再按 `Ctrl+1` 返回 P3），确认不重新读取仓库；
  2. 在 P3 修改作者、时间范围、关键词或勾选“包含合并提交”，切到 P4 核对①统计范围、②概览卡片数字与“涉及 N 个变更文件”和 P3 一致；
  3. 在 P4 验证③柱状图按提交数降序、悬停显示次数和占比；打开超 10 位作者的仓库确认合并为“其他”并按合计提交数排位；检查重名不同邮箱的标签消歧；
  4. 在 P4 验证④折线图自动粒度（14 天内按日、180 天内按周、更长按月）、手动切换“日 / 周 / 月”生效、空档补 0，以及修改筛选日期范围后自动恢复默认粒度；
  5. 在 P4 按 `F5` 刷新确认仍停留在 P4 且手动粒度保留；把窗口缩小到最小尺寸（960×640）确认概览卡片与图表网格转为上下排列、无水平滚动条；
  6. 确认空仓库与筛选为空时保留范围条、全 0 卡片与口径说明，图表区显示空状态提示及“重置筛选”链接；悬停或点击“作者口径说明 (?)”检查 `.mailmap` 说明。

---

## 代码审查与整改（`/code-review` 双轴并行审查）

- 审查基准：`main`（`5178a20`）`...HEAD`（涵盖小任务 1～4 提交）。
- **Standards 轴结论**：无违反 `AGENTS.md` / `docs/agents/domain.md` / `system-design.md` 的硬性违例；提出 `gitviz.css` 两处十六进制字面量未收敛进 `.root`、`StatsView` 三处代码重复（整数刻度格式器、响应式网格布局、节点就绪绑定）、`pendingStatsReset` 冗余标志、`(DateRange, FilterCriteria)` 参数团以及 `StatsService` 键字符串拼接。
- **Spec 轴结论**：Issue #11 全部验收标准与补充约定均已覆盖，未提前引入 #12 范围功能；发现两处需对齐点：（1）在 P4 手动选粒度后切到 P3 修改日期范围又切回原范围再进 P4 时，隐藏态下跳过 `update` 会保留旧手动粒度；（2）有界日期筛选空结果时跨度天数为筛选跨度（如 `31 天 / 0 天`），`system-design.md` 空状态措辞应与真实行为及 A1 口径对齐（并标明仅筛选为空时显示“重置筛选”）。
- **整改提交内容**：
  1. 在 [WorkspaceView.java](../../src/main/java/edu/pbl/gitviz/ui/WorkspaceView.java) 监听 `filterState` 的 `dateRange`、`startDate`、`endDate` 变动立即调用 `statsView.clearManualGranularity()`，彻底消除 P3 来回切换日期后回到 P4 残留旧手动粒度的问题；移除冗余 `pendingStatsReset` 状态。
  2. 将 `DateRange` 合入 [HistoryView.java](../../src/main/java/edu/pbl/gitviz/ui/HistoryView.java) 的 `FilterResult(dateRange, criteria, commits)` 快照，消除 `(DateRange, FilterCriteria)` 参数团。
  3. 在 [StatsView.java](../../src/main/java/edu/pbl/gitviz/ui/StatsView.java) 提取 `integerTickFormatter`、`applyGrid` 与 `onNodeReady`，消除三处重复代码。
  4. 在 [StatsService.java](../../src/main/java/edu/pbl/gitviz/service/StatsService.java) 用 `NamePrefixKey` record 替代 `"\0"` 拼接键。
  5. 在 [gitviz.css](../../src/main/resources/edu/pbl/gitviz/ui/gitviz.css) 的 `.root` 中新增 `-gv-nav-selected` 与 `-gv-neutral` 统一引用。
  6. 更新 [system-design.md](../design/system-design.md) §2.2.3，明确空状态概览卡片的跨度保留与仅筛选为空时显示“重置筛选”。
- **最终全量验证**：整改完成后再次运行 `.\mvnw.cmd test`（`-Dfile.encoding=GBK`、`-Xlint:all`），**342 个测试全部通过（0 失败，0 错误，0 跳过）**。

---

## PR #39 二次审查整改与主干（#37）合并同步

- **主干同步**：合入最新 `origin/main`（`0a7b191`，含 PR #37 / `#10` 的 P3 摘要区与时间线视图），解决 [HistoryView.java](../../src/main/java/edu/pbl/gitviz/ui/HistoryView.java) 与 [WorkspaceView.java](../../src/main/java/edu/pbl/gitviz/ui/WorkspaceView.java) 合并冲突，并在 P4 切入与 `showStatusHint` 中隔离 P3 状态栏临时提示定时器。
- **审查收口（#39 review `6143047507`）**：
  1. [StatsService.java](../../src/main/java/edu/pbl/gitviz/service/StatsService.java)：在 `summarize()` 内直接校验 `if (commit.isMerge() && !criteria.includeMerges()) continue;`，即使未预先过 `CommitFilter` 也严格遵守合并提交口径；`disambiguateLabels()` 补充真名 `"其他"` 且空邮箱（以及多同名兜底）的唯一性保护；[StatsServiceTest.java](../../src/test/java/edu/pbl/gitviz/service/StatsServiceTest.java) 补全直接排除合并提交与 `"其他 (无邮箱)"` 断言。
  2. [StatsView.java](../../src/main/java/edu/pbl/gitviz/ui/StatsView.java) 与 [StatsChartFormat.java](../../src/main/java/edu/pbl/gitviz/ui/StatsChartFormat.java)：在 `renderTimelineChart()` 空桶分支与 `clear()` 中重置 `lineXAxis` 刻度格式器避免旧日期残留；`> 120` 桶时跳过无效节点监听并提示已隐藏数据点标记；跨度超 10 年（`3650` 天）时禁用“日”按钮并附提示防止 FX 线程生成海量节点；提取 `chartCard` 与 `setNodeVisible` 消除重复；`DateScope` 替代对 `HistoryView.FilterResult` 的耦合；为固定控件补充 `USE_PREF_SIZE` 防窄窗截断；修正底部声明去除“默认”二字。
  3. [HistoryView.java](../../src/main/java/edu/pbl/gitviz/ui/HistoryView.java) 与 [WorkspaceView.java](../../src/main/java/edu/pbl/gitviz/ui/WorkspaceView.java)：`FilterResult` 携带 `TimeDisplay` 并导入 `ReadOnlyObjectProperty` 替代全限定名；`WorkspaceView` 移除重复的 `timeDisplay` 监听器并改用 `showPanel(ToggleButton, Node)`。
  4. [gitviz.css](../../src/main/resources/edu/pbl/gitviz/ui/gitviz.css) 与 [system-design.md](../design/system-design.md)：收敛 `-gv-on-accent` / `-gv-card` 色彩变量，并同步 §2.2.3 ⑦ 口径声明措辞。
- **全量验证**：`.\mvnw.cmd test`（`-Dfile.encoding=GBK`，`-Xlint:all`）91 个主类与 52 个测试类 0 警告编译通过，**360 个测试全部通过（0 失败，0 错误，0 跳过）**。
