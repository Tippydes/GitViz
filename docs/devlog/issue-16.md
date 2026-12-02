# Issue #16 开发留档：书签笔记页（P6）与失效书签

- 对应 Issue：`#16`
- 依据文档：`docs/design/system-design.md`（§2.2.5 ①②、§2.3.1 T07/T12/T14/T23、§3.3.2、§3.3.3 第 7 步、§3.7 表 18、§3.8）
- 分支：`issue-16-bookmark-page`（从 `origin/main` `9ee3ecb` 起，含 #15 / PR #41）
- 前置：#15（书签与笔记）已关闭

---

## 小任务 1：服务层的书签匹配与查询

### 完成内容

1. **`BookmarkEntry`**：一条书签与本次打开提交表的匹配结果，`commit == null` 即失效。`subject()`
   与 `author()` 在有效时取当前提交、失效时回退到创建时的快照，卡片与搜索共用同一套取值。
2. **`BookmarkService.entries(repoId, session)`**：遍历本仓库书签，用 `session.findCommit(hash)`
   匹配（§3.3.3 第 7 步）。用的是会话内存里的提交表，所以关闭分析缓存、提交直接来自 `git log` 时
   判断同样正确；结果只存在于内存，不写回 `bookmarks.json`。会话与 `repoId` 不属于同一仓库时直接拒绝。
3. **`BookmarkQuery`**：P6 的三个条件做成纯函数——关键词同时匹配笔记与提交说明（不区分大小写）、
   标签不区分大小写匹配、三种排序（最近更新 / 提交时间 / 创建时间）。提交时间未知的排在最后。
4. **`TimeDisplay.formatSnapshot(OffsetDateTime)`**：书签快照里的提交时间与笔记更新时间复用统一的时间
   格式与"时间显示方式"设置；`null` 显示"未知"。

### 测试

- `BookmarkQueryTest`（6 例）：搜索同时命中笔记与提交说明、忽略大小写、标签筛选忽略大小写与空白、
  三种排序（含未知时间排最后）、失效书签用快照参与搜索。
- `BookmarkServiceTest` 新增 1 例：`entries` 区分有效 / 失效、失效后仍显示快照、拒绝别的仓库的会话。
- `TimeDisplayTest` 新增 1 例：`formatSnapshot` 在提交者 / 本机时区下的结果与 `null`。

---

## 小任务 2：P6 书签笔记页

### 完成内容

1. **`BookmarksView`**：搜索框 + 排序下拉框 + 标签栏 + 卡片列表 + 底部汇总。
   - 标签栏用单选 ToggleButton 列出本仓库书签用到的全部标签（不区分大小写去重），另有"全部"；
     再次点击当前标签不会取消选中。
   - 卡片：短哈希、提交标题、标签、笔记第一行（超过 100 字截断加省略号）、作者、提交时间、笔记更新时间。
   - 失效卡片：灰色虚线边框 + "已失效"徽标，标题用快照显示，悬停徽标说明原因。
   - 底部"共 N 条书签（M 条失效）"按全部书签统计；标题旁另显示"显示 x / y 条"反映当前筛选。
2. **交互**：双击有效书签进 P5（T12），双击失效书签弹出 P9 说明（T23）；Enter 打开 P7（T14）；
   右键菜单提供"查看该提交"（失效项灰掉不可点）与"编辑…"。双击空白处（含卡片下方的空单元格）
   不会误触发卡片动作。
3. **样式**：`gitviz.css` 新增 P6 段，卡片 / 虚线失效框 / 标签筛选 / 选中态全部引用根色板变量，
   没有引入硬编码颜色。

### 取舍

- 列表用虚拟化的 `ListView` + 自定义 `ListCell`，卡片作为 graphic 撑满单元格；书签数量通常只有几十条，
  但这样与 P3 的列表保持同一套滚动与键盘行为。
- 搜索不做 300 毫秒防抖：书签规模小，逐键过滤即时反馈更直接；P3 的防抖是为了避免反复筛选上万条提交。
- 空状态分两种：仓库一条书签都没有时给"去提交历史里加一条"的引导；有书签但当前条件筛不出结果时
  显示"没有符合条件的书签 / 换个关键词，或点标签栏的'全部'"。两个占位节点在构造时各建一次，
  切换关键词不重建（否则每敲一个字都要造一遍 Label）。

---

## 小任务 3：工作区接线与跳转

### 完成内容

1. **导航与快捷键**：左侧新增"书签笔记"，`Ctrl+3` 切换（T07）；状态栏快捷键提示同步更新。
   `resolveSupportedTab` 不再把 `BOOKMARKS` 回退到 P3，打开仓库时按记录直接进入 P6。
2. **T12**：`HistoryView` 新增 `containsVisible(hash)` 与 `visibleHashes()`。双击书签时若该提交不在当前
   筛选结果中，先 `filterState.reset()` 再进入 P5，并在 P5 状态栏提示"该提交原先不在筛选结果中，
   已清空筛选并定位到它"；提示 4 秒后恢复详情页摘要。
3. **T14 / T15**：`BookmarkDialog.show` 改为只接收 `CommitBookmark` 草稿，标题与作者取自快照，
   因此失效书签也能编辑笔记。P6 的 Enter / 右键"编辑…"直接传入现有书签；保存或删除后同时刷新
   P3 的 ★ 与 P6 的卡片。
4. **T23**：`MessageDialog.chooseForDanglingBookmark` 说明失效原因（rebase / reset / amend、尚未拉取的分支），
   提供"保留"（默认、Esc）与"删除书签"。只读模式下删除按钮禁用并说明原因；删除成功后刷新两处视图。
5. **Ctrl+F**：在 P6 聚焦书签搜索框，在 P3 仍是筛选关键词。

### 测试

- `WorkspaceTabTest` 改为验证 `BOOKMARKS` 原样恢复（原断言是 P6 接入前的回退行为）。
- `BookmarksViewTest`（3 例）：笔记预览只取第一行、`\r\n`、截断与边界、空白笔记。
- `BookmarkDanglingTest`（4 例）：在 `@TempDir` 里造真实仓库并改写历史——
  `git commit --amend` 后书签失效、快照标题与作者不变、笔记与标签保留、主键不变；
  `git reset --hard` 后同样失效且缓存按新 HEAD 全量重建、`bookmarks.json` 一个字节不变；
  删除失效书签后该条从文件中消失；关闭缓存（直读 `git log`）时有效与失效的匹配同样正确。

---

## 验证

- 全量 `./mvnw test`：**458 例通过**（`Tests run: 458, Failures: 0, Errors: 0, Skipped: 0`）。
- JavaFX 布局探针（临时类，未提交）：构造 `BookmarksView`，放入 3 条书签（有效 / 失效 / 无提交时间），
  在 980×640 的场景中完成 `applyCss` + `layout`，无绑定或布局异常；卡片宽度 956，与列表宽度一致，
  确认卡片撑满单元格而不是只有一半宽。
- 合并前建议按以下步骤真机走查（`.\mvnw.cmd javafx:run`）：
  1. 打开一个有书签的仓库，按 Ctrl+3 进入 P6，确认卡片、标签、汇总与状态栏文案；
  2. Ctrl+F 聚焦搜索框，输入只出现在笔记里的词与只出现在提交说明里的词，各应命中；
  3. 单击标签筛选，再点"全部"恢复；切换三种排序，确认顺序与选中项；
  4. 双击有效书签进入 P5；先在 P3 用关键词把该提交筛掉，再回 P6 双击，确认筛选被清空且状态栏有提示；
  5. 选中书签按 Enter 打开 P7，改笔记保存，确认卡片与 P3 的 ★ 同步刷新；
  6. 在命令行 `git commit --amend` 改写某条已加书签的提交，回程序按 F5，确认卡片变灰虚线、标"已失效"；
     双击它，选"删除书签"，确认 `bookmarks.json` 中该条已移除。

---

## 复审修正（PR #45）

| 意见 | 原因 | 修法 |
| --- | --- | --- |
| 硬性：P6 样式用 `derive()` 算悬停色 | 主干 #43 约定"悬停底色与强调淡底按主题各自定义"，`derive(-gv-surface, -4%)` 在深色下会让底色反而更黑 | `.bookmark-tag-filter:hover` 改用 `-gv-hover`，并给 `.bookmark-tag-filter` 补 `-fx-text-fill: -gv-text`（默认文字色在深色下不跟随） |
| 硬性：P6 段 8 处字号仍写 `px` | #43 已把全站字号换成 `em`，让 P8 的界面字号（12～20）整体缩放；写死 `px` 的卡片与标签不会跟着变 | `11px → 0.786em`、`12px → 0.857em`、`13px → 0.929em`、`14px → 1em`（基准 14px，与原值等价） |
| T12 清空筛选没停掉关键词防抖 | `openCommitFromBookmark` 直接调 `filterState.reset()`；关键词框里有未满 300 ms 的输入时，状态里本来就是空串，`reset()` 不触发变化、计时器不停，300 ms 后旧文字回写又把列表筛空 | 改调 `historyView.resetFilters()`，它先 `discardPendingKeyword()` 再重置状态 |
| 双击列表空白处误触卡片 | `ListView` 的空白区域也是一格 `isEmpty()` 为 true 的 `ListCell`，只判断 `instanceof ListCell` 会把空白算成卡片 | `isOnCard` 改为 `cell.isEmpty()` 时返回 false |
| 失效书签的"查看该提交"可点但无反应 | 右键菜单按单元格复用，没跟 `valid()` 走 | 菜单项 `disableProperty` 绑定到 `itemProperty()`，失效项灰掉 |
| 筛选无结果却显示"这个仓库还没有书签" | `applyQuery` 每次都无条件挂"仓库没有书签"的占位 | 分两个常驻占位节点：`entries.isEmpty()` 用引导文案，否则用"没有符合条件的书签" |
| 重复代码 | `allTags()` 与 `BookmarkService.existingTags()` 各写一遍去重排序；三处 ToggleGroup 防取消监听；空说明回退手写 | 新增 `BookmarkRules.distinctSortedTags`、`UiSupport.keepOneSelected`，标题回退复用 `UiSupport.commitSubjectText` |
| 类注释未同步 | `WorkspaceView` 注释还停在 P3/P4 与 Ctrl+1/2 | 补 P6、Ctrl+3 与 P7/P9 的位置说明 |

合并：`origin/main`（`6fcf900`，已含 #43）merge 进分支，冲突两处——`README.md` 的代码结构段两边都新增了类，
`WorkspaceView` 构造器一边加 `bookmarksView`、一边加 `onOpenSettings`/`historySplit`，两边都保留。

测试：`./mvnw -o test` → **484 例通过**（合入 main 后的基准 480 例，本轮的 `BookmarkDanglingTest` 3 例与
`BookmarkRulesTest` 1 例是新增）。
