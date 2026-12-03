# Issue #17 开发留档：筛选方案——保存、应用与默认方案（P10）

- 对应 Issue：`#17`
- 依据文档：`docs/design/system-design.md`（§2.2.2 ③、§2.2.7(b)、§2.3.1 T03/T16/T17、§3.3.2、§3.3.3 第 2/3 步、§3.4.3～§3.4.4、§3.6 ④、§3.7 表 18、§3.8）
- 分支：`issue-17-filter-presets`（从 `origin/main` `69771e8` 起，独立工作树 `C:\work\GitViz-issue-17`）
- 前置：#5（JSON 损坏恢复）、#7（FilterState 与 P3 筛选栏）均已关闭

---

## 需求澄清与补充约定（开工前与用户确认）

1. **P3“自定义”缺一端日期 / 关键词 > 100 字 / 作者 > 50 位**：保持 P3“保存方案…”仅在当前条件为“全部”时禁用；点击后打开 P10 并明确提示具体约束不满足（禁用保存按钮），不静默截断。
2. **同名覆盖与 20 个上限**：
   - 重名时在 P10 名称框下方提示“已存在同名方案”并显示“覆盖已有方案”勾选框（未勾选禁用保存，勾选后按钮文字改为“覆盖保存”）。
   - 达到 20 个上限时，禁止新增其他名称，但允许选择已有同名方案覆盖（覆盖后总数仍为 20）。
   - 同名覆盖保留原 `presetId` 与 `createdAt`，更新条件与 `updatedAt`；若原方案本就是仓库默认方案且覆盖时未勾选“设为该仓库的默认方案”，保持原默认方案不变。
3. **P3 下拉框与“（已修改）”交互**：
   - `(未选择)` 仅作空选占位，不放入下拉列表；点击“重置”后下拉框回到 `(未选择)`。
   - 处于“方案A（已修改）”时再次选中“方案A”，重新应用“方案A”并消掉“（已修改）”；点“保存方案…”时 P10 名称框默认留空。
   - 删除当前正选中的方案后，下拉框回到 `(未选择)` 且连同 `FilterState` 一起重置为“全部”。
   - 默认方案在下拉框中加 `★ ` 星号标识；关键词输入框严格维持 300 ms 防抖延时生效。
4. **只读模式（`!canPersist()`）**：与 P7 一致，在 P10 和删除确认处提示无法写入磁盘并阻止保存/删除。
5. **默认方案自动应用边界**：空仓库跳过自动应用默认方案；应用方案时若部分或全部作者邮箱在当前仓库不存在，忽略不存在的邮箱并正常应用（不标“（已修改）”），同时在状态栏提示哪些作者邮箱不存在。

---

## 小任务 1：筛选方案模型与校验规则

### 完成内容
1. **`RangeType`**：按 §3.4.4 表 12 定义 `ALL`、`LAST_7_DAYS`、`LAST_30_DAYS`、`LAST_90_DAYS`、`CUSTOM`。
2. **`FilterPresetRules`**：集中实现方案名称（去首尾空白后 1～30 字）、作者邮箱（转小写并去重，最多 50 项）、条件必填日期（`CUSTOM` 时 `dateFrom`/`dateTo` 均必填且 `dateTo >= dateFrom`，非 `CUSTOM` 必须均为 `null`）与关键词（空白规范化为 `null`，非空 ≤ 100 字）校验，供持久化层、服务层与 P10 共用。
3. **`FilterPreset`**：不可变记录，包含 `overwritten(...)` 辅助方法以在同名覆盖时保留 `presetId`、`repoId`、`name` 与 `createdAt`。

### 测试
- `FilterPresetRulesTest`（3 例）：名称首尾空白与 30/31 字边界、作者邮箱小写去重与 50/51 项上限、条件必填日期与关键词 100/101 字边界。
- `FilterPresetTest`（3 例）：空白关键词规范化为 `null` 与不可变作者列表、`CUSTOM` 缺日期/日期倒挂/时间倒挂拒绝、`overwritten` 保留主键与创建时间。
- 单测命令：`.\mvnw.cmd -o "-Dtest=FilterPresetRulesTest,FilterPresetTest" test`，6 例通过。

---

## 小任务 2：filter_presets.json 持久化与默认方案修复支撑

### 完成内容
1. **`DataDirectory.filterPresetsFile()`**：新增 `~/.gitviz/filter_presets.json` 路径入口（§3.4.4）。
2. **`JsonFieldReader.optionalLocalDate()`**：新增可选 `yyyy-MM-dd` 日期解析与格式校验，供 `dateFrom` / `dateTo` 共用。
3. **`FilterPresetStore`**：复用 `JsonDocumentLoader`（`ValidationMode.LIST`）实现损坏隔离、`.bak` 恢复、版本检查与逐条校验；加载时跳过 `CUSTOM` 缺日期、`dateTo < dateFrom`、同仓库同名（去空白后）以及超过每仓库 20 个上限的记录（未知 `rangeType` 枚举回退 `ALL` 并清空日期）；写入时校验全局主键唯一、同仓库名称唯一与 20 个上限（同名覆盖复用原 `presetId` 在上限内允许）。
4. **`RepositoryRecord.withDefaultPresetId()` & `RepositoryStore.replaceInMemory()`**：支持设置/清除默认方案，以及启动加载阶段先在内存中修复悬空 `defaultPresetId` 为 `null`（留待下次保存 `repositories.json` 时写回）。

### 测试
- `FilterPresetStoreTest`（4 例）：相对/自定义方案 JSON 往返、跳过 `CUSTOM` 缺日期/日期倒挂/同名记录与未知枚举回退、`20` 个上限拦截第 21 个与上限处同名覆盖、损坏后从 `.bak` 恢复。
- `RepositoryRecordTest` 新增 `withDefaultPresetId` 校验与不可变性测试。
- 单测命令：`.\mvnw.cmd -o "-Dtest=RepositoryRecordTest,FilterPresetStoreTest,RepositoryStoreTest" test`，31 例通过。

---

## 小任务 3：筛选方案服务、快照与跨文件一致性

### 完成内容
1. **`DateRange` ↔ `RangeType` 映射**：新增 `toRangeType()` 与 `fromRangeType(RangeType)`，保持现有 `DateRange` 界面/服务 API 不变。
2. **`FilterSnapshot` & `FilterState`**：
   - `FilterState.snapshot()` 抓取当前筛选条件不可变副本（T16）；`FilterSnapshot.validationProblem()` 校验 `CUSTOM` 起止日期、作者 ≤ 50 位与关键词 ≤ 100 字。
   - `FilterState.applyPreset(preset, availableAuthorEmails)` 只写入当前仓库存在的作者邮箱，并返回被忽略的不存在邮箱列表；相对时间范围只写 `DateRange` 枚举类型，按当天重算。
3. **`RepositoryRegistry`**：新增 `setDefaultPreset(...)`、`repairDefaultPresetInMemory(...)` 与 `canPersist()`。
4. **`FilterPresetService`**：
   - 启动加载时按 `repoId` 分组，孤儿方案保留在磁盘且仅写日志；校验全部仓库的 `defaultPresetId`，不存在或属于其他仓库时先在内存中修复为 `null`（§3.3.3 第 2、3 步）；
   - `save(SaveRequest)` 支持新建、同名覆盖（保留原 `presetId`/`createdAt`、20 上限内允许覆盖、未勾选设为默认时保留原默认不变）与设为默认；
   - `delete(repoId, presetId)` 严格按“先置 `defaultPresetId = null` 写盘、再删方案”的顺序执行（§3.7）；
   - `apply(preset, repoAuthors, state)` 过滤不存在的作者并返回提示列表。

### 测试
- `FilterPresetServiceTest`（6 例）：`LAST_30_DAYS` 在不同注入“今天”下得出不同起止日期；应用时忽略不存在作者并返回缺失邮箱；第 21 个方案被拒且上限处同名覆盖保持 20 个并保留默认状态；删除默认方案后 `defaultPresetId` 置 `null`；悬空与跨仓库 `defaultPresetId` 启动时修复并在下次写 `repositories.json` 时落盘；孤儿方案不显示不删除。
- `FilterStateTest` 新增 `snapshotCapturesCustomDatesAndRejectsMissingEndInValidation`。
- 单测命令：`.\mvnw.cmd -o "-Dtest=FilterPresetServiceTest,FilterStateTest,RepositoryRegistryTest" test`，31 例通过。

---

## 小任务 4：P10 保存筛选方案对话框

### 完成内容
1. **`SavePresetState`**：P10 纯状态与实时校验，支持名称 1～30 字与重复名检测（改名后自动复位覆盖勾选）、20 个上限拦截新增但放行覆盖、自定义缺日期/关键词超限/作者超限校验、`describeConditions`（相对时间标注“（相对时间）”）、只读/不可写提示。
2. **`SavePresetDialog`**：模态对话框，按原型图展示名称输入、重名时显示“已存在同名方案 + 覆盖已有方案”勾选框（勾选后保存按钮变为“覆盖保存”）、“将保存以下条件”摘要框、“设为该仓库的默认方案”选项、只读/错误提示。
3. **样式（`gitviz.css`）**：新增 `.preset-dialog`、`.preset-summary-box`、`.preset-duplicate-hint`、`.preset-default-hint`，全部使用 `.root` 色板变量与 `em` 字号。

### 测试
- `SavePresetStateTest`（4 例）：重名覆盖与改名复位、20 个上限拦截新增与放行覆盖、自定义缺日期与只读模式拦截、相对时间标注摘要生成。
- 单测命令：`.\mvnw.cmd -o "-Dtest=SavePresetStateTest" test`，4 例通过。

---

## 小任务 5：P3 筛选栏、工作区接线与自动应用默认方案

### 完成内容
1. **`AppContext` & `MainWindow`**：启动时创建 `FilterPresetService` 并传入 `WorkspaceView`。
2. **`PresetDropdownState`**：维护筛选方案下拉框选中态、默认方案 `★` 星号前缀、“（已修改）”状态流转与缺失作者邮箱状态栏提示文案。
3. **`FilterBar`**：
   - 按原型图（图 3）改为两行布局：第一行放作者、时间范围、起止日期、包含合并提交；第二行放关键词、重置与右侧“筛选方案”下拉框 + “保存方案…”按钮；
   - “保存方案…”绑定 `state.isDefault(today)`，在条件为“全部”（含关键词 300 ms 防抖未到期前）时保持禁用（T16）；
   - 下拉框每项右侧提供 `×` 删除按钮（拦截鼠标事件，不误选中方案），处于“方案A（已修改）”时再次选中同一方案会重新应用并消除“（已修改）”；点击“重置”回到 `(未选择)`。
4. **`HistoryView` & `WorkspaceView`**：
   - 打开非空仓库时（`resetFilters == true && session.hasCommits()`）自动应用默认方案（T03），空仓库跳过；F5 刷新保留当前筛选条件与方案状态（T22）；
   - P10 保存/覆盖后选中新方案并刷新下拉列表（T17）；
   - 下拉框删除方案经 P9 确认（只读模式提示并阻止），删除当前激活方案时连同 `FilterState` 重置为“全部”；
   - 应用方案若存在仓库中已没有的作者邮箱，忽略该作者并在状态栏提示。
5. **样式（`gitviz.css`）**：补充 `.filter-label`、`.preset-row`、`.preset-delete-button` 样式。

### 测试
- `PresetDropdownStateTest`（3 例）：`(未选择)` / 默认 `★` / `（已修改）` / 再次选中消除 / 重置状态流转、`syncPresets` 仅在激活方案被删时清空、缺失作者邮箱状态栏提示拼接。
- 单测命令：`.\mvnw.cmd -o "-Dtest=PresetDropdownStateTest,SavePresetStateTest,HistoryViewTest" test`，8 例通过。

---

## 小任务 6：双轴代码审查整改、文档同步与全量回归

### 双轴审查与整改
1. **300 ms 关键词防抖残留（Spec）**：在 `FilterBar.applySelectedPreset` 开头调用 `discardPendingKeyword()`，防止关键词本为 `""` 且用户输入尚未满 300 ms 时选择方案，300 ms 后计时器到期覆写方案条件并误标“（已修改）”。
2. **加载时去空白前提前拦截名称/关键词长度（Standards & Spec）**：`FilterPresetStore.decodePreset` 放开 JSON 字符串读入长度上限，统一由 `FilterPreset` / `FilterPresetRules` 在去首尾空白后执行 1～30 字与 ≤ 100 字校验；`FilterPresetStoreTest` 补充首尾带空白的 30 字名称与 100 字关键词加载回归用例。
3. **代码重复与冗余清理（Standards）**：
   - `FilterPresetRules` 抽出 `collectNormalizedEmails` 供 `authorEmailsProblem` 与 `normalizeAuthorEmails` 共用；`normalizeKeyword` 复用 `keywordProblem`；
   - `FilterBar.resetFilters()` 改为直接复用 `clearPresetSelection()`；
   - 移除无调用方的 `SavePresetState.name()`、`SavePresetState.isAtLimit()` 与 `PresetDropdownState.defaultPresetId()`。
4. **文档同步（Spec）**：
   - 更新 `docs/design/system-design.md`（§1.3 表 1 补 `FilterPresetService`/`SavePresetDialog` 并将 `PresetStore` 统一为 `FilterPresetStore`；§2.2.2 ③、§2.2.7(b)、§2.3.1 T03、§3.4.4 补充空仓库跳过默认方案、覆盖保留默认、删除当前方案重置筛选与缺失作者状态栏提示等已确认细节）；
   - 更新 `README.md` 功能概述与代码结构清单。
5. **复审边界收口（第 2 轮 Standards / Spec）**：
   - `WorkspaceView.openSavePresetDialog` 在抓取 `filterState.snapshot()` 前先调用 `historyView.discardPendingKeyword()`，防止 P10 打开期间 300 ms 关键词防抖到期覆盖状态；
   - `SavePresetDialog` 对相对时间范围补充“提示：相对时间范围每次应用时都会以当天为基准重新计算。”；`SavePresetState.describeConditions` 复用 `DateRange.label()` / `isRelative()` 消除 `RangeType` 分支；
   - `FilterPresetService.save` 在 `filter_presets.json` 不可写时不向 `repositories.json` 写入未落盘方案的 `defaultPresetId`。
6. **合入最新 `origin/main` 与全部非阻塞项清理（PR #49 合并前）**：
   - 合入最新 `origin/main`（`049d2c7`，含 PR #47 / `#19` P8 差异显示、缓存与数据）；
   - 提取包级 `ModelUuids.requireUuid`，消除 `FilterPresetRules` 与 `RepositoryRecord` 的 UUID 校验重复；
   - `FilterBar` 抽出 `updatePresetDropdown(...)` 共用 `setPresets` 与 `selectSavedPreset`；
   - `HistoryView` 将 `discardPendingKeyword` / `activePreset` 收口为 `snapshotForPreset()` 与 `afterPresetDeleted(...)`，`setSession` 直接复用 `filterBar.resetFilters()`；
   - `FilterPresetService.findById` / `findByName` 改走 `FilterPresetStore` 索引查询，并为混合只读保护补齐 `FilterPresetServiceTest` 回归测试。

### 全量验证与手工检查清单
- 合入最新 `origin/main`（`049d2c7`）并清理全部非阻塞项后全量测试命令：`.\mvnw.cmd -o test` → **540 例全部通过**（`Tests run: 540, Failures: 0, Errors: 0, Skipped: 0`）。
- 合并前建议按以下步骤在 GUI 中走查（`.\mvnw.cmd javafx:run`）：
  1. 打开一个非空仓库，确认条件为“全部”时 P3“保存方案…”禁用，下拉框显示 `(未选择)`。
  2. 选作者、选“近 30 天”，点“保存方案…”打开 P10，确认“将保存以下条件”标注“（相对时间）”且名称留空；保存后下拉框选中新方案。
  3. 手动修改任一条件（或右键“只看该作者的提交”），确认下拉框显示 `方案名（已修改）`；再次在下拉框选中该方案，确认恢复该方案条件并消除“（已修改）”。
  4. 新建同名方案时确认下方提示“已存在同名方案”与“覆盖已有方案”勾选框，勾选后按钮变为“覆盖保存”；设为默认方案后关闭或回首页重开仓库，确认自动应用且下拉框以 `★` 标出；打开空仓库时确认不自动应用。
  5. 点下拉框某项右侧 `×`，确认弹出 P9 确认框且不会顺带切换筛选；删除当前激活方案后确认回到 `(未选择)` 且筛选条件重置为“全部”；检查 `~/.gitviz/filter_presets.json` 为无 BOM UTF-8 且 `defaultPresetId` 同步置为 `null`。
