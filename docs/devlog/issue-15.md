# Issue #15 开发留档：书签与笔记（P7）

- 对应 Issue：`#15`
- 依据文档：`docs/design/system-design.md`（§2.2.2、§2.2.5、§2.2.6、§2.3.1 T13/T15、§2.3.3、§3.3.1～§3.3.3、§3.4.1、§3.4.5、§3.6～§3.8）
- 分支：`codex/issue-15-bookmarks`（从 `origin/main` `8294836` 起）
- 前置：#5（JSON 损坏恢复）、#10（P3 摘要区）均已关闭

---

## 小任务 1：书签规则与不可变模型

### 完成内容
1. **`BookmarkRules`**：集中实现标签与笔记约束。标签去掉首尾空白后校验 1～20 字、最多 5 个、不含逗号和换行，并不区分大小写去重；笔记最多 2000 字；快照按上限截断。
2. **`CommitBookmark`**：按 §3.4.5 表 13 建立不可变记录，校验 UUID、40/64 位提交哈希、快照长度、时间先后与标签约束；`edited(...)` 保留主键和提交快照，只替换笔记、标签与更新时间。

### 测试
- `BookmarkRulesTest`：4 例，覆盖第 6 个标签、21 字标签、逗号/换行、大小写去重、2000/2001 字边界和快照截断。
- `CommitBookmarkTest`：3 例，覆盖空笔记规范化、标签不可变、更新时间倒挂和编辑副本。
- 单测命令：`.\mvnw.cmd '-Dtest=BookmarkRulesTest,CommitBookmarkTest' test`，7 例通过。

### 决策与待裁决
- 规则只实现一次，供持久化加载、P7 实时校验和后续 P6 共用。
- **待裁决**：Git 对 1970 年以前的提交可能不提供作者时间，但设计将 `commitTimeSnapshot` 定义为必填。当前模型仍按设计要求非空；建议改为可空并在 P6 显示“提交时间未知”，等待用户确认后同步修改设计文档。

---

## 小任务 2：bookmarks.json 持久化

### 完成内容
1. **`BookmarkStore`**：复用 `JsonDocumentLoader` 的 schemaVersion、损坏隔离、`.bak` 恢复与逐条字段校验；顶层严格校验 `bookmarks` 数组。
2. **联合唯一**：内存中同时维护 `bookmarkId` 索引和 `(repoId, commitHash)` 索引；同一仓库同一提交写入第二条时拒绝，编辑已有书签时按主键原位替换。
3. **孤儿数据**：存储层只按 `repoId` 分组，不依据仓库记录删除数据；属于未知仓库的书签会保留到磁盘，是否显示由服务层结合仓库索引决定。
4. **`DataDirectory`**：新增 `bookmarksFile()`，路径固定为 `~/.gitviz/bookmarks.json`。

### 测试
- `BookmarkStoreTest`：5 例，覆盖含换行笔记、中文标签、空笔记的 JSON 往返，联合唯一，编辑替换，书签不能改挂提交，以及一条合法记录与多条坏记录并存时的隔离恢复。
- 单测命令：`.\mvnw.cmd '-Dtest=BookmarkStoreTest' test`，5 例通过。

### 决策
- 未知字段保留在磁盘原文件中不会造成问题；程序只校验已知字段，加载成功后按当前 schema 整文件重写。
- 坏记录沿用 #5 的“先复制 `.corrupt-<时间戳>` 再跳过”策略，不因单条书签损坏让其他笔记不可用。

---

## 小任务 3：书签服务与仓库分组

### 完成内容
1. **`BookmarkService`**：启动时加载书签，结合 `RepositoryRegistry` 按 `repoId` 分组；找不到仓库的孤儿书签只记录日志，不删除也不返回给界面。
2. **Ctrl+D 语义**：`draftFor(repoId, commit)` 已有书签时返回现有对象，否则创建带标题、作者、提交时间快照的新草稿；同一仓库同一提交的第二次调用保持同一 `bookmarkId`。
3. **标签建议**：汇总当前仓库已有标签，按不区分大小写去重后提供给 P7。
4. **保存与删除**：保存立即走 `BookmarkStore.put`，删除先校验书签属于当前仓库；结果同时返回内存对象与 `persisted`，供 P7 在只读模式保持打开。
5. **未知时间**：按设计现状，作者时间未知的提交调用 `draftFor` 会明确拒绝；此项仍待用户裁决后调整。

### 测试
- `BookmarkServiceTest`：4 例，覆盖快照截断、第二次打开复用书签、标签建议、孤儿保留，以及只读模式下内存可编辑但不写盘。
- 相关 4 个测试类共 16 例通过。

### 修正记录
- 初次实现把“有书签分组的 repoId”误当成“存在的仓库”，导致无书签仓库无法新建第一条书签；改为每次通过仓库索引确认 repoId。
- 初次实现直接持有 `Map.copyOf(...)`，保存后刷新分组时不可变异常；改为构造可变的内部副本。

---

## 小任务 4：P7 纯编辑状态

### 完成内容
1. **`BookmarkEditorState`**：保存 P7 对话框内的笔记和标签副本，不依赖 JavaFX；取消时直接丢弃对象。
2. **实时规则**：无效标签不写入草稿；恢复初始笔记后 `isDirty()` 为 false；笔记超过 2000 字时 `canSave()` 为 false。
3. **返回副本**：`editedBookmark(draft, editedAt)` 只在规则通过时生成新 `CommitBookmark`，保留主键与提交快照。

### 测试
- `BookmarkEditorStateTest`：4 例，覆盖 2000/2001 字、非法与重复标签、第 6 个/21 字标签、删除标签后的改动检测。
- 单测命令：`.\mvnw.cmd '-Dtest=BookmarkEditorStateTest' test`，4 例通过。

### 修正记录
- 初次测试先添加再删除同一标签，结果回到初始状态，本就应该视为“无改动”；修正测试为从已有标签开始删除，验证真实 dirty 场景。

---

## 小任务 5：P7 书签编辑对话框

### 完成内容
1. **`BookmarkDialog`**：显示只读短哈希、标题和作者；新建模式无删除按钮，编辑模式显示“删除书签”。
2. **标签**：Enter 添加、× 删除；输入时从本仓库已有标签中筛选建议，点击建议直接添加；第 6 个标签后禁用输入。
3. **笔记**：最多 2000 字，右下角实时显示“当前 / 2000”，超限标红并禁用保存。
4. **保存**：校验通过后调用 `BookmarkService.saveEdits` 立即写盘；只读或写盘不可用时显示警告、保持对话框打开，TextArea 中的内容可继续复制。
5. **取消与删除**：有改动时取消先经 P9 确认；删除书签需 P9 二次确认，成功后返回删除结果。窗口关闭按钮与取消走同一流程。
6. **样式**：在 `gitviz.css` 增加标签 chip、建议列表、字数计数和只读警告样式，颜色继续复用根变量。

### 测试与手工检查
- 编译与 `BookmarkEditorStateTest`、`BookmarkServiceTest` 共 8 例通过。
- 手工检查将在页面入口接通后统一执行：新建/编辑标题、Enter 添加与 × 删除、建议点击、2001 字禁用保存、改后取消确认、删除确认、只读保持打开。

---

## 小任务 6：页面入口、Ctrl+D 与 ★ 即时刷新

### 完成内容
1. **应用接线**：`AppContext` 启动时创建一次 `BookmarkService`，`MainWindow` 将它传给 `WorkspaceView`。
2. **四处入口**：P3 摘要区“编辑笔记”、P3 列表右键“加入书签”、P5 导航“编辑笔记”、全局 Ctrl+D。
3. **上下文分发**：Ctrl+D 在 P3 编辑当前选中提交，在 P5 编辑当前查看提交；统计页忽略；无选中提交时状态栏提示先选择。
4. **★ 刷新**：P7 保存或删除成功后，工作区立即重新读取当前仓库书签哈希并刷新 P3 表格；提交说明为空时显示“★ （无提交说明）”。
5. **自动新建/编辑**：所有入口都调用 `BookmarkService.draftFor`，已有书签时进入编辑模式，否则进入新建模式。

### 测试
- 新增 `HistoryViewTest`：1 例，验证 ★ 前缀与空提交说明组合。
- `HistoryViewTest`、`BookmarkEditorStateTest`、`BookmarkServiceTest` 共 9 例通过。
- 页面入口、右键菜单、Ctrl+D、P5 按钮和 ★ 实际重绘列入统一手工走查。

---

## 小任务 7：未知提交时间、删除测试与手工走查

### 设计缺口与决定
- Git 对 1970 年以前的部分提交不提供作者时间，原设计却把 `commitTimeSnapshot` 定为必填。实现中先向用户说明了缺口并建议改为可空。
- 最终把 `commitTimeSnapshot` 调整为可选：无法取得时间时写 null，不伪造时间；后续 P6 显示“提交时间未知”。`docs/design/system-design.md` §3.4.5 已同步。
- 该调整不改变字段类型或 schemaVersion，旧文件仍可直接读取。

### 完成内容
- `BookmarkService.draftFor` 对未知提交时间不再拒绝，改为生成 null 快照。
- `BookmarkStore` 与 `JsonFieldReader` 支持可选 ISO-8601 时间。
- 补充服务层删除测试：删除后内存与重新加载的 `bookmarks.json` 都为空列表。

### 手工走查
1. 用临时 `user.home` 启动应用并打开 GitViz 仓库。
2. P3 选中一条提交，点击摘要区“编辑笔记”，确认进入“添加书签”对话框，顶部显示短哈希、标题和作者。
3. 输入两行笔记后保存，P3 对应提交立即出现“★”。
4. 再次按 Ctrl+D，确认标题变为“编辑书签”，笔记预填且出现“删除书签”按钮。
5. 检查临时 `~/.gitviz/bookmarks.json`：中文无乱码，换行保存为 `\n`，字段齐全且时间带 `+08:00`。
6. 删除书签的 P9 确认未在自动化走查中实际点下，以避免执行 GUI 删除；服务层删除与磁盘空列表由自动化测试覆盖。

---

## 小任务 8：手工走查发现的 P1 修复

### 问题
1. `Dialog<Result>` 未设置 `resultConverter`。JavaFX 在按钮关闭时会把 `ButtonType` 作为结果返回，`showAndWait().filter(...)` 对其执行类型过滤时抛出 `ClassCastException`。
2. 模态 P7 打开期间，主场景的 Ctrl+D 快捷键仍可能再次触发入口，导致嵌套打开多个书签对话框。

### 修复
- 显式设置 `dialog.setResultConverter(buttonType -> null)`；保存、删除、取消仍由事件过滤器校验后手动 `setResult` 并关闭。
- `WorkspaceView` 增加 `bookmarkEditorOpen` 防重入标记；P7 打开期间忽略摘要按钮、右键和 Ctrl+D 的重复请求。

### 验证
- 重新启动应用，依次新建、保存、再次 Ctrl+D 编辑、取消，确认无 `ClassCastException` 且不会叠加对话框。

---

## 小任务 9：代码审查修正

### 复审范围
- Standards：`AGENTS.md` 的只读 Git、只写 `~/.gitviz`、JSON 无 BOM、原子写入、分层与线程约束。
- Spec：逐条对照 issue #15 的验收标准（数据、P7 对话框、测试三组）。
- 两轴子代理（Antigravity / CC Switch 代理）因 401 不可用，改为主代理手工完成两轴审查。

### 发现与修复
1. **误删其他仓库书签**：`BookmarkService.delete(repoId, bookmarkId)` 只要书签存在就调用 `store.delete`，即使 `bookmarkId` 属于另一个仓库也会删除。改为先按 `repoId` 过滤命中再删除；新增 `doesNotDeleteABookmarkThatBelongsToAnotherRepository` 回归测试。
2. **只读警告占位反了**：`BookmarkDialog` 的 `warningLabel.setManaged(service.canPersist())` 与 `setVisible(!service.canPersist())` 逻辑相反，正常模式会留出不可见空白、只读模式下反而脱离布局。改为按 `readOnly` 同时设置 `managed` 与 `visible`。
3. **字数样式类重复累积**：`updateEditorUi()` 每次调用都 `add("bookmark-note-count")`，逐键累积重复样式类。改为在 `configureNote()` 一次性添加，`updateEditorUi()` 只切换 `over-limit`。
4. **尾随空格**：删除 `BookmarkDialog.java` 删除确认处的行尾空白，`git diff --check` 保持干净。

### 保留项
- 标签只拒绝半角逗号（设计写“不含逗号”，与现有测试一致），未额外扩展为全角逗号。

---

## 小任务 10：主干合并与 PR #41 审查问题整改（Review #6145646827）

### 1. 主干同步与冲突解决（`db349d6`）
- 合入最新 `origin/main`（`d39aaae`，含 PR #40 / `#12`），在独立工作树中解决 3 处冲突：
  1. `HistoryView.java`：保留主干的 `UiSupport.sizedColumn`（删除旧 `sized()`）并保留 `SubjectCell` 的 `★` 渲染；
  2. `WorkspaceView.java`：同时保留 `StatsView` 下钻/聚焦回调、`lastActiveTab` / `result.timeDisplay()` 与 `BookmarkService` / `onEditBookmark` 接线；
  3. `gitviz.css`：同时保留 P4 统计新样式与 P7 书签对话框样式。

### 2. 阻塞项、规范违例与边界问题修复
1. **P7 对话框样式与字数位置（[BookmarkDialog.java](../../src/main/java/edu/pbl/gitviz/ui/BookmarkDialog.java)）**：
   - 在 `configureContent()` 为 `DialogPane` 加载 `gitviz.css`，使 P7 样式、`.root` 色板与 `.dialog-error` 在对话框独立 `Scene` 中生效；
   - 在 `configureNote()` 为 `noteCount` 设置 `setMaxWidth(Double.MAX_VALUE)` 与 `Pos.CENTER_RIGHT`，确保字数计数对齐右下角；
   - 去掉多余的 `RepositoryRecord` 参数，直接从 `draft.repoId()` 获取仓库标识；复用 `UiSupport.commitSubjectText` 显示提交标题。
2. **只读删除与错误区分（[BookmarkDialog.java](../../src/main/java/edu/pbl/gitviz/ui/BookmarkDialog.java)）**：
   - 提取 `ensureWritable(...)`，区分保存/删除只读提示文案；`attemptDelete()` 先校验可写性再弹出 P9 确认框，并将 `!deleted.removed()` 与 `!deleted.persisted()` 分开提示。
3. **标签交互与未提交输入（[BookmarkDialog.java](../../src/main/java/edu/pbl/gitviz/ui/BookmarkDialog.java)）**：
   - 改用 `addEventFilter(KeyEvent.KEY_PRESSED, ...)` 在捕获阶段拦截 `tagField` 的 `Enter`，防止误触发默认按钮“保存”；
   - 输入改动、空白 `Enter` 与删标签时清除旧错误并刷新建议列表；失焦（且未悬停建议列表）时收起 `suggestions`；
   - 新增 `commitPendingTag(...)`：点击“保存”时校验并收口 `tagField` 中尚未按 `Enter` 的输入，不合法时阻止保存并定位输入框；取消关闭时一并检查未提交标签输入。
4. **P3 时间线视图 ★ 与右键菜单（[UiSupport.java](../../src/main/java/edu/pbl/gitviz/ui/UiSupport.java)、[TimelineView.java](../../src/main/java/edu/pbl/gitviz/ui/TimelineView.java)、[HistoryView.java](../../src/main/java/edu/pbl/gitviz/ui/HistoryView.java)、[gitviz.css](../../src/main/resources/edu/pbl/gitviz/ui/gitviz.css)）**：
   - 提取 `UiSupport.commitSubjectText(...)` 与 `UiSupport.commitContextMenu(...)`，由 `HistoryView` 与 `TimelineView` 共用，消除重复菜单构建；
   - `TimelineView` 补齐 `setBookmarkedHashes(...)`、`★` 前缀、空说明 `.timeline-subject.muted` 样式与提交行右键菜单（`DateRow` 与空行不显示菜单）；`HistoryView.setBookmarkedHashes` 同步刷新表格与时间线。
5. **时钟回拨保护与冗余清理（[BookmarkService.java](../../src/main/java/edu/pbl/gitviz/service/BookmarkService.java)、[BookmarkEditorState.java](../../src/main/java/edu/pbl/gitviz/ui/BookmarkEditorState.java)、[CommitDetailView.java](../../src/main/java/edu/pbl/gitviz/ui/CommitDetailView.java)）**：
   - `BookmarkService.saveEdits` 将 `updatedAt` 下限夹紧至 `draft.createdAt()`；
   - 移除无调用方的 `BookmarkService.recentForRepository` 与 `BookmarkEditorState.editedBookmark`；清理 `CommitDetailView.currentCommit()` 冗余全限定名。

### 3. 测试与手工检查
- 新增回归测试：
  - `BookmarkServiceTest.saveEditsClampsUpdatedAtWhenClockMovesBackwards`
  - `BookmarkEditorStateTest.pendingTagHelperHandlesBlankValidAndInvalidInputs`、`unchangedEditDoesNotRewriteButNewEmptyBookmarkStillSaves`
  - `BookmarkRulesTest` 增加首尾换行标签（`"bug\n"`、`"\rbug"`）拒绝断言
  - `HistoryViewTest` / `TimelineViewTest` 直接验证 `UiSupport.commitSubjectText` 的 `★` 前缀、空说明及 `gitviz.css` 规则（`.timeline-subject.muted`、`.bookmark-dialog .dialog-title`）
- 复审细节收口（Review #6146022150）：
  - `BookmarkRules.normalizeTags` 先检查换行再 `strip()`，拒绝首尾带换行的标签；
  - `BookmarkDialog.attemptSave` 补齐 `shouldPersistOnSave(editing, state)`：编辑且未改动时跳过写盘与 `updatedAt` 刷新（新建空笔记书签仍正常保存）；
  - `BookmarkStore` 导入 `BookmarkRules`（移除全限定名）并用私有 `RepoCommitKey` 替代 `\0` 拼接键；
  - `addPendingTag` 下沉到 `BookmarkEditorState`，移除 `HistoryView` / `TimelineView` 的 `subjectText` 透传方法，直接复用 `UiSupport.commitSubjectText`；
  - 同步合入最新 `origin/main`（`ead8b86`，PR #38 / `#13`）。
- 界面手工走查补充建议（`.\mvnw.cmd javafx:run`）：核对 P7 对话框样式与右下角字数显示、2001 字红字禁用保存、未按 Enter 直接点保存、时间线视图 ★ 与右键“加入书签”。
