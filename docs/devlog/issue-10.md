# Issue #10 开发留档：P3 提交摘要区与时间线视图

- 对应 Issue：`#10`
- 依据文档：`docs/design/system-design.md`（§2.1、§2.2.2 ④⑤⑥、§2.3.1 T08/T09、§2.3.3、§3.1 表 6）
- 分支：`issue-10-commit-summary-timeline`（从 `origin/main` `7337660` 起）
- 前置：#7（FilterState）、#8（P5 差异与正文读取）均已关闭并合入 main

---

## 小任务 1：时间线按日分组的纯逻辑与测试

### 完成内容
1. **分组服务（`TimelineGroups`）**
   - 新增 `service/TimelineGroups.java`：`group(commits, TimeDisplay)` 用 `TimeDisplay.displayDate` 按显示时区把提交归到日期组，时间未知的提交归到"未知"组（排在最后）；保持输入内的相对顺序。
   - `rows(groups)` 把分组摊平成 `Row` 线性序列（`DateRow` 日期标题 / `CommitRow` 提交节点，后者带 `first`/`last` 组内边界标记），供界面用 ListView 虚拟化渲染。
   - 合并提交不单独处理，由界面用 `CommitRecord.isMerge()` 画空心节点。

### 自动化测试（TDD）
- `TimelineGroupsTest`：7 个用例——按提交者时区分组、按本机时区分组（同一时刻跨日归属变化）、交错日期归并同组、未知时间归最后一组、合并提交保留与组内顺序、空输入、rows 的标题/提交交替与边界标记。全部通过。

---

## 小任务 2：提交摘要区与正文按需读取

### 完成内容
1. **摘要区组件（`CommitSummaryView`）**
   - 新增 `ui/CommitSummaryView.java`：显示提交标题、完整哈希（带"复制"按钮）、作者与邮箱、带时区时间、父提交、变更文件数与增删行、提交说明正文前几行（最多 8 行，超出提示"完整说明请在差异页查看"）。
   - **父提交**：在当前筛选结果中时显示为可点击链接，点击后定位并选中该提交；不在筛选结果中时显示为灰色文字，悬停给出面向初学者的解释，点击在状态栏提示"父提交不在当前筛选结果中，清除筛选后可查看"。根提交显示"无（根提交）"，合并提交显示多个父提交。
   - **正文按需读取**：后台调用 `DiffService.readCommitBody`（与 P5 共用 100 条内存 LRU 缓存，不写盘），切换或清空时取消前序读取并丢弃过期回调；无正文时隐藏正文区；读取失败时内嵌中文提示与默认折叠的"技术详情"。
   - **按钮**："查看差异"进入 P5（与列表双击同入口、同一份筛选快照）；"编辑笔记"为禁用占位按钮，悬停说明"后续版本提供"，位置留给 #15。
2. **正文预览纯函数**：`preview(body, maxLines)` 包级可见供单测。

### 自动化测试（TDD）
- `CommitSummaryViewTest`：3 个用例——行数在限内原样显示、超限截断并加省略提示、单行不变。全部通过。
- 界面交互的手工检查步骤见文末。

---

## 小任务 3-4：视图切换、SplitPane 与响应式布局

### 完成内容
1. **时间线视图（`TimelineView`）**
   - 新增 `ui/TimelineView.java`：用 `ListView` 虚拟化渲染 `TimelineGroups.Row`，日期标题行与提交节点行交替；每个提交行左侧用圆点 + 竖线轨道串联，组内最后一行不画竖线使线自然收尾；合并提交用空心圆点（`.timeline-dot.merge`）区分。
   - 单击提交更新摘要区，双击或 Enter 进入 P5；选中项按哈希索引，筛选变化后仍在结果中则保持选中。

2. **HistoryView 集成**
   - 列表与时间线放在 `StackPane` 中切换，共用同一份 `FilterState` 筛选结果与选中项；"列表 / 时间线"ToggleButton 切换时保持选中。
   - 用 `SplitPane` 把视图区与摘要区分栏，默认比例 0.65（比例持久化归 #18）；窗口宽度小于 860px 时改为上下排列，摘要区 `min-width: 0` 且放在 `ScrollPane` 中避免水平滚动条。
   - 列表右键新增"复制完整哈希"（§2.2.2 ⑤）。
   - 单击表行/时间线行即更新摘要，双击/Enter/右键"查看差异"仍按 T08 传入筛选快照进入 P5；从 P5 返回按 T09 恢复选中与滚动位置。

3. **接线与状态栏**
   - `WorkspaceView` 传入 `DiffService` 与后台线程池给摘要区；摘要区的临时提示（如父提交不在筛选结果中）显示在状态栏。
   - `gitviz.css` 补充摘要区、视图切换、时间线与 SplitPane 的样式，颜色全部复用 `.root` 变量（延续 P5 的约定）。

### 测试与验证
- `mvnw test` 全量通过（含上述新增测试）。
- 界面手工走查要点（运行 `mvnw javafx:run` 时核对）：
  1. 单击列表/时间线的一条提交，右侧摘要区显示标题、完整哈希、作者邮箱、带时区时间、父提交、文件数与增删行、正文前几行；正文在后台加载完成前显示"正在读取提交说明…"。
  2. 点摘要区"复制"按钮剪贴板得到完整哈希；右键列表行"复制完整哈希"同样有效。
  3. 点摘要区可点击的父提交链接，列表/时间线跳到并选中该提交；父提交被筛掉时显示灰字，悬停有解释、点击在状态栏提示。
  4. "编辑笔记"为灰色禁用按钮，悬停提示后续版本提供。
  5. "列表 / 时间线"来回切换，当前选中提交保持；时间线按日期分组，竖线圆点串联，勾选"包含合并提交"后合并提交以空心圆点显示。
  6. 时间线中单击更新摘要、双击或 Enter 进入 P5；从 P5 返回（Esc）后选中项与滚动位置恢复。
  7. 拖动窗口宽度到较窄（< 860px，主窗口最小 960px 时即会触发），摘要区移到列表下方，不出现水平滚动条；拖回宽窗口恢复左右分栏，分隔条仍可拖动。

---

## PR #37 复审意见修复

Tippydes 的 `CHANGES_REQUESTED` 复审（review `6132396880`）列出 6 项必改，全部处理：

1. **窄窗口布局**：`SIDE_BY_SIDE_MIN_WIDTH` 从 720 调到 860（主窗口最小 960px 减去 170px 导航后约 790px，原阈值不可达）；列表 5 列最小宽度从 600px 降到 424px；摘要区包裹 `ScrollPane`（fitToWidth、无横向滚动条），完整哈希独占一行并换行，无正文时隐藏正文框。
2. **跨时区日期归组**：`TimelineGroups.group` 改用 `LinkedHashMap` 聚合同日提交，未知时间统一置后；补 `mergesInterleavedDatesIntoOneGroup` 与未知时间交错用例。
3. **单击不再滚动**：`selectCommit` 默认 `reveal=false`，只有父提交定位、切换视图、从 P5 返回才 `scrollTo`，避免双击第二下点到别的行。
4. **T09 时间线支持**：`TimelineView` 暴露滚动位置/恢复/聚焦；`HistoryView` 按当前可见视图保存与恢复，焦点留在可见控件。
5. **筛选/时区同步**：摘要区监听 `timeDisplay`；`applyFilter` 重建可见哈希集合、刷新摘要并恢复表格选中；状态栏临时提示 4 秒后由定时器恢复统计。
6. **时间线视觉**：轨道改为"上段 + 圆点 + 下段"，用透明占位保持圆点垂直居中、首尾行正确收尾，去掉 cell padding 造成的断线；日期标题不再被选中；两种视图共用含"重置筛选"链接的空状态。

同时完成非阻塞清理：抽取 `UiSupport`（提示气泡、作者文字、短哈希、剪贴板、错误节点）供 P3/P5 复用，清理未用 import/字段/方法，共享选中态改为 `ViewSelection`。

### 复审后测试与验证
- `mvnw test` 全量通过（0 失败、0 错误、0 跳过）。合并最新 main（PR #35/#36）后为 346 例。
- 新增 `TimelineGroupsTest`（7 例）、`ViewSelectionTest`（3 例，覆盖切换视图保持选中）、`TimelineViewTest`（2 例，覆盖合并提交空心节点的样式类与 CSS 契约）、`CommitSummaryViewTest`（3 例）。
- 手工补充走查：最小窗口下上下排列与无水平滚动条；单击不滚动且双击仍能进 P5；时间线模式 Esc 返回保持滚动与焦点；空仓库/筛空在时间线模式显示正确空状态；时区切换后摘要时间更新；父提交灰字提示 4 秒后状态栏恢复统计。

---

## PR #37 二轮复审修复

Tippydes 的二轮复审（review `6133421262`）确认首轮 6 项必改与 2 项缺测已全部落实、无硬违规，唯一阻塞合入项是最新 main（PR #36）的合并冲突；另列 3 项建议顺手收口，全部处理：

1. **合并冲突**：最新 main 的 PR #36 从 `FilterState.criteriaBinding` 移除了 `extraDependencies` 参数、移除了 `HistoryView.sessionGeneration`。按该方案移除字段、改用单参数 `criteriaBinding(LocalDate::now)`，并在 `applyingSession` 保护块内调用 `criteria.invalidate()`，让换会话/跨午夜 F5 仍能重算相对日期范围。合并后 `mvnw clean test` 全量 346 例通过，CI 4 组合全绿。
2. **copy 按钮文案**：`copy` 提为成员字段 `copyButton`，`show()`/`clear()` 停计时器时一并复位为"复制"，避免 1.5s 内切提交后卡在"已复制"。
3. **日期标题点击失步**：`TimelineView` 选中监听遇到 `DateRow` 时恢复到先前选中行（`rowsByHash.get(selectedHash)`）而非清空选中，保证高亮与 Enter 进 P5 一致。
4. **时区切换双次 show**：移除 `CommitSummaryView` 内的 `timeDisplay` 监听，统一由 `HistoryView.applyFilter()` 刷新摘要，避免先 `show()` 再取消的重复调度与加载闪烁；同步修正 PR 正文与本留档的测试数。

同时采纳 review 明确点名的代码卫生：删除无调用方的 `TimelineView.selectByHash(String)` 重载、去掉 `TimelineCell` 的 `tooltipFactory` 注入（直接调用 `UiSupport.tooltip`）、视图切换提示统一走 `UiSupport.tooltip`、时间线行间距 2px → 6px。

> 未采纳的判断建议及理由：`TimelineView.selectedHash` 与外层 `ViewSelection` 不是冗余双份状态——前者是视图内部渲染所需的选中态（`setCommits` 后据此恢复行），后者是跨视图共享的单一真相源，职责不同；`.virtual-flow` 滚动读写按各自控件封装在 `HistoryView`/`TimelineView`，抽到 `UiSupport` 会让纯工具方法反向依赖具体控件；父提交帮助与正文兜底文案语义不同，留在各自视图更内聚；测试辅助各自构造提交（一个需 `parentCount` 生成合并提交），跨包复用 `TestCommits`（当前为 package-private）收益不抵可见性扩大。

---

## 设计一致性
- 实现与 §2.2.2 ④⑤⑥、§2.1（窄窗口上下排列）、§2.3.1 T08/T09、§3.1 表 6（正文按需读取、内存缓存不写盘）一致，**无需修改设计文档**。
- 时间线分组与行摊平放在服务层纯逻辑中，界面层只负责渲染；分层与线程约定（界面属性只在 JavaFX 线程读写、后台只传不可变对象）保持不变。
