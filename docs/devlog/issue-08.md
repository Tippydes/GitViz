# Issue #8 开发留档：查看一次提交改了哪些文件和具体差异（P5）

- 对应 Issue：`#8`
- 依据文档：`docs/design/system-design.md`（§1.2、§1.3、§2.1、§2.2.4、§2.3.1、§2.3.3、§3.3.3）
- 分支：`issue-8-commit-diff`（从 `main` `c754571` 起按纵向小任务分步推进）

---

## 小任务 1：服务层差异读取、统一差异解析与提交说明正文读取

### 完成内容
1. **差异数据模型（`edu.pbl.gitviz.model`）**
   - 新增不可变记录 [DiffLine.java](../../src/main/java/edu/pbl/gitviz/model/DiffLine.java)：表示统一差异中的行（`HUNK_HEADER` 块头、`CONTEXT` 上下文、`ADDITION` 新增、`DELETION` 删除、`NOTE` 说明行），记录对应的旧/新行号与展示文本。
   - 新增不可变记录 [FileDiff.java](../../src/main/java/edu/pbl/gitviz/model/FileDiff.java)：封装单个文件的解析结果，强制二进制文件不携带文本行（`lines` 恒为空），并为纯重命名、空文件、类型变化等无文本块场景携带中文提示 `emptyNotice`。

2. **统一差异解析（`GitDiffParser`）**
   - 新增 [GitDiffParser.java](../../src/main/java/edu/pbl/gitviz/service/git/GitDiffParser.java)：
     - 解析 `@@ -old,count +new,count @@`（含 Git 省略 `,1` 的简写形式），准确追踪旧/新行号；
     - 正确处理 `\ No newline at end of file`（不递增行号）和 CRLF 行尾；
     - 识别 `Binary files ... differ` 与 `GIT binary patch` 以及 `FileChange.binary()` 标记，永不按文本渲染；
     - 在存在多个 `diff --git` 分段时优先按目标路径精确匹配；对纯重命名、复制无改动、空文件新增/删除、类型变化和仅属性变更给出明确的中文空状态说明。

3. **只读 Git 读取与配置隔离（`GitRunner`、`GitService`）**
   - 在 [GitRunner.java](../../src/main/java/edu/pbl/gitviz/service/git/GitRunner.java) 的 `PINNED_CONFIG` 中补充固定 `diff.noprefix=false`、`diff.mnemonicPrefix=false`、`diff.suppressBlankEmpty=false`、`core.quotePath=false`，防止个人 Git 配置改变统一差异输出格式或转义中文路径。
   - 在 [GitService.java](../../src/main/java/edu/pbl/gitviz/service/git/GitService.java) 新增：
     - `readCommitBody(...)`：通过 `git show -s --no-show-signature --no-color --format=%b <hash> --` 按需读取提交说明正文（不含首行标题，避免在 P5 头部重复）。
     - `readFileDiff(...)`：通过 `git show <hash> --format= --patch --diff-merges=first-parent -M --root --no-textconv --no-ext-diff --no-color --no-show-signature`（`C` 复制时补充 `-C`）读取单文件差异；重命名/复制同时传入旧路径与新路径；路径使用 `:(top,literal)` 防止子目录工作路径与通配符字符干扰，并对非 ASCII 路径在测试环境编码退化时保留按 UTF-8 全补丁匹配回退；二进制文件跳过启动 git 子进程；支持 `CancellationToken` 取消。

4. **按需读取与内存缓存（`DiffService`）**
   - 新增 [DiffService.java](../../src/main/java/edu/pbl/gitviz/service/DiffService.java)：封装按需差异读取与提交说明正文读取，正文使用线程安全、上限 100 条的内存 LRU 缓存（不写盘）；二进制文件直接返回标记不调用 git。

### 自动化测试（TDD）
- [GitDiffParserTest.java](../../src/test/java/edu/pbl/gitviz/service/git/GitDiffParserTest.java)：5 个用例（块头与行号计算、新增/删除与文件末尾无换行、纯重命名/空文件/复制/类型变化、二进制屏蔽、多段差异按目标路径选取）。
- [GitServiceDiffTest.java](../../src/test/java/edu/pbl/gitviz/service/git/GitServiceDiffTest.java)：8 个用例（基于 `TestRepo` 真实 git 验证多行中文提交说明、无正文提交、非法/不存在哈希、取消与个人配置隔离；验证根提交新增、修改、删除、纯重命名、重命名并修改、二进制、合并提交 `--diff-merges=first-parent`、子目录与多种 `diff.*` 个人配置隔离、差异读取取消）。
- [DiffServiceTest.java](../../src/test/java/edu/pbl/gitviz/service/DiffServiceTest.java)：3 个用例（正文内存 LRU 缓存命中与淘汰、二进制文件零 git 启动跳过、缓存容量校验）。
- 运行 `.\mvnw.cmd test "-Dtest=DiffServiceTest,GitDiffParserTest,GitServiceDiffTest"`：16 个测试全部通过（0 失败）。

---

## 小任务 2：P5 快照导航模型、导航栏与提交信息头

### 完成内容
1. **快照导航模型（`CommitNavigation`）**
   - 新增不可变类 [CommitNavigation.java](../../src/main/java/edu/pbl/gitviz/service/CommitNavigation.java)：
     - 在进入 P5 时捕获列表哈希快照（`List.copyOf`），保证后续筛选变化不影响“上一条 / 下一条”顺序；
     - 提供 `第 X / N 条`、首尾边界判定（`canPrevious` / `canNext`）与不可达边界防御；
     - 经父提交链接跳入不在当前快照中的提交时，位置文本提示 `不在当前筛选中（快照共 N 条）` 并禁用“上一条 / 下一条”，同时记住离开快照前的提交锚点，支持 `returnToSnapshot()`（“回到原快照提交”）。

2. **应用上下文接线（`AppContext`）**
   - 更新 [AppContext.java](../../src/main/java/edu/pbl/gitviz/ui/AppContext.java)：初始化并暴露 `diffService()`（与 `RepositoryLoader` 共用 `GitService`）及后台线程池 `backgroundExecutor()`。

3. **P5 详情页导航栏与信息头（`CommitDetailView`）**
   - 新增 [CommitDetailView.java](../../src/main/java/edu/pbl/gitviz/ui/CommitDetailView.java) 及对应样式 [gitviz.css](../../src/main/resources/edu/pbl/gitviz/ui/gitviz.css)：
     - **导航栏**：`‹ 返回列表`、可点击面包屑 `提交历史 › <短哈希>`、位置提示、跳离快照时动态显示的 `回到原快照提交` 按钮，以及右对齐的 `▲ 上一条` / `▼ 下一条`；
     - **提交信息头**：粗体标题（空说明显示灰色占位）、作者与邮箱、跟随设置更新的带时区时间（`TimeDisplay.formatWithOffset`）、完整哈希与一键复制按钮（短暂显示“已复制”）、文件数与增删行数统计；
     - **父提交与术语解释**：普通提交与合并提交的多个父提交之间以逗号分隔；本地已加载的父提交显示为可点击跳转链接，浅克隆缺失的父提交显示为不可点击的灰色短哈希并附悬停说明；“父提交”与“合并提交”均提供面向初学者的白话悬停解释；
     - **提交说明正文异步加载**：后台调用 `DiffService.readCommitBody` 读取 `%b`，切换或离开页面时取消前序未完成读取；无正文时自动隐藏正文区；读取失败时内嵌中文提示与默认折叠的“技术详情”。

### 自动化测试（TDD）
- [CommitNavigationTest.java](../../src/test/java/edu/pbl/gitviz/service/CommitNavigationTest.java)：4 个用例（上下条移动与首尾禁用、外部列表修改不影响快照、经父提交跳离快照后的位置文本/禁用与“回到原快照提交”锚点记忆、跳回快照内提交后的锚点更新）。
- 运行 `.\mvnw.cmd test -Dtest=CommitNavigationTest`：编译 31 个主类与 15 个测试类无警告，4 个测试全部通过（0 失败）。

---

## 小任务 3：P5 变更文件列表、过滤与异步统一差异区渲染

### 完成内容
1. **文件展示与过滤规则（`FileChangeFormat`）**
   - 新增工具类 [FileChangeFormat.java](../../src/main/java/edu/pbl/gitviz/service/FileChangeFormat.java)：
     - 简短路径仅保留最后一级目录与文件名（`lastDir/fileName`），重命名/复制展示为 `旧名 → 新名`；
     - 悬停与差异顶部展示完整路径（含 `oldPath → path`）；
     - 文件过滤按完整路径（含旧路径）做大小写不敏感子串匹配。

2. **P5 变更文件列表与差异区实现（`CommitDetailView`、`gitviz.css`）**
   - 在 [CommitDetailView.java](../../src/main/java/edu/pbl/gitviz/ui/CommitDetailView.java) 用 `SplitPane` 替换占位区：
     - **左侧变更文件列表**：显示 `变更文件 (N)` 标题、名称过滤输入框、`A/M/D/R/C/T` 变更字母徽标、简短路径与完整路径悬停、增删行数或“二进制”标记、底部图例说明；进入提交时默认选中第 1 个文件；空提交展示“该提交没有变更文件”；过滤时若原选中文件仍在结果中则保留选中，若被过滤掉则清空选中但不自动选中第一项，提示用户手动选择或调整过滤条件。
     - **右侧统一差异区**：顶部显示完整路径（重命名含旧路径）；合并提交在顶部以提示条明确标出相对第一父提交的差异；后台线程通过 `DiffService.readFileDiff` 即时读取并在读取期间显示加载动画，快速切换文件、切换提交或离开页面时立即取消前序未完成读取；`ListView` 虚拟化渲染统一差异行，左侧两列为旧/新行号，新增绿底、删除红底、`@@` 块头单独成行、`No newline at end of file` 附中文说明且不递增行号；二进制文件直接显示“二进制文件，不显示文本差异”且绝不按文本渲染；纯重命名/空文件/类型变化等无文本块场景给出对应中文说明；读取失败时内嵌中文提示与默认折叠的“技术详情”。
   - 在 [gitviz.css](../../src/main/resources/edu/pbl/gitviz/ui/gitviz.css) 中补充变更徽标、二进制徽标、合并提示条及差异行红/绿/蓝语义配色（保留选中边框而不遮挡行语义底色）。

### 自动化测试（TDD）
- [FileChangeFormatTest.java](../../src/test/java/edu/pbl/gitviz/service/FileChangeFormatTest.java)：3 个用例（最后一级目录与文件名截取、重命名/复制的旧新路径展示、大小写不敏感子串过滤含旧路径与中文路径）。
- 运行 `.\mvnw.cmd test "-Dtest=FileChangeFormatTest,CommitNavigationTest"`：编译 32 个主类与 16 个测试类无警告，7 个测试全部通过（0 失败）。

---

## 小任务 4：P3 入口、P5 往返状态恢复与快捷键集成

### 完成内容
1. **P3 提交列表入口与滚动位置/选中恢复（`HistoryView`）**
   - 更新 [HistoryView.java](../../src/main/java/edu/pbl/gitviz/ui/HistoryView.java)：
     - 新增三种进入 P5 入口（T08）：双击非空提交行、选中行后按 `Enter`、右键非空行菜单 `查看差异`；进入时传入目标提交与当前表内可见提交的哈希列表快照；
     - 进入 P5 前通过 `VirtualFlow.getPosition()` 保存滚动位置；返回列表（T09）时恢复滚动位置，若最后查看的提交仍在列表中则选中并聚焦列表，若不在（如经父提交链接跳出筛选范围）则仅恢复滚动位置。

2. **工作区外壳替换与状态栏联动（`WorkspaceView`）**
   - 更新 [WorkspaceView.java](../../src/main/java/edu/pbl/gitviz/ui/WorkspaceView.java)：
     - 中央内容区使用 `StackPane` 托管 `HistoryView`（P3）与 `CommitDetailView`（P5），在工作区内原地切换而不销毁列表滚动现场；
     - 在 P5 查看提交时同步更新状态栏为 `提交 <短哈希> · <N> 个文件 · 文本差异按需读取` 与 `Alt+↑ / Alt+↓ 上一条 / 下一条 · Esc 返回列表`；
     - 在 P5 中点击左侧导航 `提交历史` 或按 `Ctrl+1` 时按 T09 返回 P3 并恢复现场；点击 `首页` 时取消 P5 后台读取并清理详情状态；按 `F5` / 点击 `刷新` 在刷新成功后于 `setSession` 取消 P5 后台读取并回到 P3（刷新失败时保留原会话）。

3. **主窗口全局快捷键（`MainWindow`）与回调扩展（`CommitDetailView`）**
   - 更新 [CommitDetailView.java](../../src/main/java/edu/pbl/gitviz/ui/CommitDetailView.java) 增加 `onCommitShown` 回调，在上下条与父提交跳转时实时刷新状态栏摘要。
   - 更新 [MainWindow.java](../../src/main/java/edu/pbl/gitviz/ui/MainWindow.java)：当 P5 处于显示状态时绑定 `Esc`（返回列表）、`Alt+↑`（上一条）、`Alt+↓`（下一条）。

### 测试与验证
- 新增用例：在 [CommitNavigationTest.java](../../src/test/java/edu/pbl/gitviz/service/CommitNavigationTest.java) 补充单提交快照首尾按钮同时禁用的边界测试。
- 全量测试：运行 `.\mvnw.cmd test`，共 129 个测试全部通过（0 失败，0 跳过）。
- 界面手工走查要点（供运行 `.\mvnw.cmd javafx:run` 时核对）：
  1. 在 P3 列表双击、`Enter`、右键“查看差异”进入 P5；
  2. 验证顶部“返回列表”、面包屑“提交历史 › <短哈希>”、`Esc` 返回后滚动位置与选中行不变；
  3. 验证 `Alt+↑ / Alt+↓` 及“上一条 / 下一条”在首尾处禁用，点父提交链接与“回到原快照提交”正常切换，浅克隆缺失父提交呈不可点击灰色提示；
  4. 验证左栏过滤框按名称大小写不敏感匹配且不自动选中过滤后第一项；
  5. 验证切换文件取消前序读取、红绿底色与双列行号、`@@` 块头行、合并提交顶部注明及二进制文件提示；
  6. 验证空提交（无变更文件）进入 P5 时显示“该提交没有变更文件”与“该提交没有修改任何文件”。

---

## 代码审查与整改（`/code-review` 双轴并行审查）

- 审查基准：`c754571...HEAD`（涵盖任务 1～4 提交）。
- **Spec 轴结论**：Issue #8 与设计文档（§1.2、§1.3、§2.1、§2.2.4、§2.3.1 T08～T10、§2.3.3、§2.3.5、§3.3.3）及会话确认细节全部覆盖，无缺失、无实现错误；复制完整哈希按钮与变更类型图例为界面友好增强项。
- **Standards 轴发现与整改**：
  1. **线程安全（硬约束）**：[CommitDetailView.java](../../src/main/java/edu/pbl/gitviz/ui/CommitDetailView.java) 的 `loadDiffFor` 与 `loadCommitBodyAsync` 原在后台 `Task.call()` 中访问可变字段 `session`，已改为在 JavaFX 应用线程预先捕获不可变的 `Path repoRoot`，避免与 `clear()` 并发竞争。
  2. **非 Git 异常的初学者提示与技术详情（硬约束）**：复用 [ErrorDialogs.java](../../src/main/java/edu/pbl/gitviz/ui/ErrorDialogs.java) 的 `createTechnicalDetailsArea` 与 `technicalDetailsText`，为内嵌非 `GitException` 错误补充中文原因、下一步操作建议及默认折叠的“技术详情（可复制）”。
  3. **样式表变量化与去重**：将 [gitviz.css](../../src/main/resources/edu/pbl/gitviz/ui/gitviz.css) 新增颜色全部收敛到 `.root` 变量定义中，并以 `-gv-row-bg` 合并 5 组重复的 `.diff-line-*:filled:selected` 选中边框样式。
  4. **结构与坏味道清理**：
     - 从 `CommitDetailView` 拆出独立的 [ChangedFileCell.java](../../src/main/java/edu/pbl/gitviz/ui/ChangedFileCell.java) 与 [DiffLineCell.java](../../src/main/java/edu/pbl/gitviz/ui/DiffLineCell.java)，抽取 `LoadSlot<T>`、`setShown`、`clearDiffSelection` 与信息头分段方法，消除异步读取与筛选清空分支的重复代码；
     - 在 [GitService.java](../../src/main/java/edu/pbl/gitviz/service/git/GitService.java) 抽取 `buildDiffArgs` 消除差异命令参数拼装重复；
     - 在 [WorkspaceView.java](../../src/main/java/edu/pbl/gitviz/ui/WorkspaceView.java) 抽取 `showPanel`，并消除与 [MainWindow.java](../../src/main/java/edu/pbl/gitviz/ui/MainWindow.java) 之间重复的可见性判断；关闭主窗口时同步调用 `workspaceView.clear()` 立即取消在途后台任务。
- **整改后复验**：运行 `.\mvnw.cmd test` 编译 34 个主类与 16 个测试类无警告，129 个测试全部通过（0 失败，0 跳过）。

---

## PR #25 审查整改与补充测试

针对 PR #25（`35c435a`）双轴 `/code-review` 反馈完成整改：

- **Standards 轴整改**：
  - 在 [FakeGit.java](../../src/test/java/edu/pbl/gitviz/testutil/FakeGit.java) 新增 `countingOutput`，Windows 脚本改用 `%~dp0` 相对路径并在 [DiffServiceTest.java](../../src/test/java/edu/pbl/gitviz/service/DiffServiceTest.java) 补充非 ASCII 目录测试，消除 Windows 中文用户名 `@TempDir` 下 `US_ASCII` 写盘失败风险；
  - 消除 [WorkspaceView.java](../../src/main/java/edu/pbl/gitviz/ui/WorkspaceView.java) 与 [CommitDetailView.java](../../src/main/java/edu/pbl/gitviz/ui/CommitDetailView.java) 间的 `goBack` 绕圈委托，并在 [ErrorDialogs.java](../../src/main/java/edu/pbl/gitviz/ui/ErrorDialogs.java) 的 `showLoadFailure` 中复用 `technicalDetailsText`、在 `CommitDetailView` 中抽取 `shortHash`；
  - 将 [FileChangeFormat.java](../../src/main/java/edu/pbl/gitviz/service/FileChangeFormat.java) 的 `fullTooltip` 重命名为与 `shortDisplay` 对偶的 `fullDisplay`；
  - 将 `LoadSlot` 抽离为独立的 [LoadSlot.java](../../src/main/java/edu/pbl/gitviz/ui/LoadSlot.java)，并区分文件差异与提交正文读取失败的兜底提示文案。
- **Spec 轴整改**：
  - 修正 [GitDiffParser.java](../../src/main/java/edu/pbl/gitviz/service/git/GitDiffParser.java)（移除单段跳过校验的分支，改为多段收集与严格头部匹配以完整保留 `ChangeType.T` 的删除与新增两段差异）与 [GitService.java](../../src/main/java/edu/pbl/gitviz/service/git/GitService.java)（通过 `hasTargetSection` 校验非 ASCII 路径命中情况，修复 Linux GBK 环境下 ASCII ↔ 非 ASCII 互为重命名时回退不触发的问题）；
  - 在 [GitDiffParserTest.java](../../src/test/java/edu/pbl/gitviz/service/git/GitDiffParserTest.java) 与 [GitServiceDiffTest.java](../../src/test/java/edu/pbl/gitviz/service/git/GitServiceDiffTest.java) 补充类型变化多段、非 ASCII 双向重命名、以及空提交（`commitEmpty`）测试；
  - 保留 PR 正文已确认的“回到原快照提交”按钮与完整哈希“复制”按钮，并纠偏本留档中的分支名与 `F5` 刷新清理描述。
- **最终复验**：运行 `.\mvnw.cmd test` 编译 35 个主类与 16 个测试类无警告，134 个测试全部通过（0 失败，0 跳过）。
