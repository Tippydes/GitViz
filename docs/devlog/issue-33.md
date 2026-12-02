# Issue #33 开发留档：从 CommitDetailView 拆分差异子面板

- 对应 Issue：`#33`
- 依据文档：`docs/design/system-design.md`（§1.3 表 1、§2.2.4 ④⑤、§3.4.2）
- 分支：`issue-33-diff-pane`（从 `origin/main` `d39aaae` 起，期间合入 `6fcf900`（#18 设置））
- 性质：纯内部结构重构，不改变用户可见行为，不影响设计与验收的一致性

---

## 完成内容

### 1. 新增差异子面板（`ui/DiffPane`）

新增包内类 `DiffPane extends VBox`，完整接管原 `CommitDetailView` 右侧差异区：

- **控件**：路径栏 `diffPathLabel`、选项栏 `ignoreWhitespaceCheck` / `contextLinesLabel` / `contextLinesBox`、合并提交横幅 `mergeDiffBanner`、非 UTF-8 提示条 `encodingBanner`、差异内容区 `diffContentStack` / `diffListView` / `diffStatusBox`。
- **状态**：`diffOptions`、`largeDiffThreshold`、`syncingDiffOptions`、`currentDiff`，以及 `diffLoadSlot` 异步读取槽。
- **异步渲染**：加载动画、二进制提示、空差异提示、超过阈值折叠与点击展开、错误内联展示与技术详情折叠，逻辑原样搬迁。
- **统一复位**：`resetDiffArea(pathText, message)` 收口编码提示与 `currentDiff` 的失效；`clear()` 收口离页时的取消读取、选项复位与状态清空。

所有 CSS 类名、文案、控件层级与工具提示逐字保留，没有新增样式类，也没有改动 `gitviz.css`。

### 2. CommitDetailView 收敛为协调者

`CommitDetailView` 从 745 行减到 516 行，只保留：

- 顶部导航栏与提交快照导航（`CommitNavigation`）；
- 提交信息头与说明正文异步读取（`bodyLoadSlot`）；
- 左侧变更文件列表、过滤框与选中协调。

与差异子面板只通过少量包内方法协调：`loadDiffFor(session, hash, change)`、`cancelLoad()`、`resetDiffArea(pathText, message)`、`showMergeBanner(firstParentShort)`、`hideMergeBanner()`、`clear()`，以及 #19 的 `applyDiffSettings(...)`；选项改动通过构造时注入的 `onOptionsChangedRequest` 回调回到父视图用列表选中项重读，不引入跨层依赖（§1.3 表 1）。

### 3. 为 #19 预留注入点

`CommitDetailView.applyDiffSettings(options, threshold, fontSize)` 是唯一透传入口，内部转发给 `DiffPane` 的三个注入方法：

- `setDefaultOptions(DiffOptions)`：只记录设置页的默认值，`clear()` 时回到它而不是硬编码的 `DiffOptions.DEFAULTS`。当前没有在浏览提交时（例如刚启动、设置页改完还没打开差异），同时把控件与当前选项同步成新默认值；正在浏览某次提交时只更新默认值、不动当前选项，否则工具栏显示的选项会与已经渲染出来的差异内容不一致。
- `setLargeDiffThreshold(int)`：校验 1000～50000（§3.4.2），只影响之后读取的差异。
- `setDiffFontSize(int)`：校验 10～24（§3.4.2）。**未调用时不写任何内联字号**，差异行完全交给 `gitviz.css` 的 `0.929em` / `0.857em`，跟随界面字号（#18，`Appearance` 写在 `.root` 上的 `-fx-font-size`）一起缩放；显式注入后才由 `DiffLineCell` 把字号写到行标签的内联样式上（样式表对子节点的字号规则优先级高于从列表继承的字号，只能走内联），行号列宽度按 `字号/13` 等比缩放。这样 #18 的界面字号缩放与 §3.4.2 的差异字号设置不会互相覆盖。

#19 之后只需从外部调用这一个透传方法，不必再改 `CommitDetailView` 主体。本 ticket 不实现设置页，也不改持久化；三个注入方法目前没有界面入口，因此无法纳入人工走查，只能靠代码路径确认。

### 4. 保持的行为不变量

- 选项改动只影响本次浏览，离开 P5（`clear()`）复位为默认值，不改写设置（§2.2.4 ⑤）。
- 无变更文件、过滤筛掉已选文件这两条不经过 `loadDiffFor` 的路径，仍由 `resetDiffArea` 统一清空编码提示与 `currentDiff`（PR #29 的回归点）。
- 合并提交横幅由 `renderChangedFiles` 按 `commit.isMerge()` 显式显示或收起。

---

## 自动化测试

`./mvnw.cmd test`：**468 个用例全部通过，零失败、零回归**（含合入 main 的 #18 之后新增的用例）。测试 JVM 默认字符集仍为 GBK。本次为纯 UI 内部结构重构，服务层与模型层接口和行为未变，因此没有新增用例；按项目约定 JavaFX 界面不写无头测试。

## 需要人工走查（沿用 docs/devlog/issue-09.md 的 6 条清单）

1. 打开任一提交的 P5，差异区右上角出现“忽略空白”与“上下文 3”；切到只改缩进的文件，勾选后差异变为“忽略空白后没有文本内容差异”。
2. 把上下文改成 0 与 10，块头 `@@` 前后的上下文行数随之变化；返回列表再进入 P5，选项回到默认（不忽略空白、3 行）。
3. 打开一个 GBK 编码的文件，差异区上方出现黄色提示，文本仍尽量显示；换成 UTF-8 文件后提示消失。
4. 打开改动超过 5000 行的文件，差异区显示“差异较大（共 N 行），点击展开”，点击后展开且滚动流畅。
5. 快速在两个文件之间来回切换，第二次切换不再出现加载动画（命中内存缓存）。
6. 打开一个 GBK 文件让黄色提示出现，然后 `Alt+↑/↓` 切到“没有变更文件”的提交，或在文件过滤框里输入一段匹配不到的内容：黄色提示必须随差异区一起消失，不能残留。

上述 6 条需在带界面的环境中手工确认；本次提交只完成了自动化测试部分。

## 设计文档

实现与设计一致，无需修改 `docs/design/system-design.md`。
