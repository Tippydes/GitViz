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
