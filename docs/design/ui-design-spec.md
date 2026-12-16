# GitViz 前端视觉规格（令牌 · 样式类 · 断点）

> **状态**：本文件是 GitViz 视觉、配色与 CSS 的唯一规格源，描述本轮视觉改造（#61 起）的**目标态**。落地进度：令牌分层、交互状态层与 `.gv-card` / `.gv-dialog` 骨架已在 #61 落地；工作区外壳与 P1/P2/P9 的 `.gv-*` 类已在 #62 落地；P3/P5 的组件类（筛选栏、时间线、摘要卡、详情头、文件变更、差异行）已在 #63 落地；P4 的组件类已在 #64 迁移；预设色板与 Standard / Expressive 风格类已在 #66 落地（P8 常规组同步接入）；P6 书签页与 P7/P10 两个辅助弹窗已在 #65 迁移；P8 仍是旧类名，随各自 ticket 迁移。核对现状请直接看代码。
> **基线**：`docs/design/visual-redesign/` 下的 `gitviz-m3-ui-design-spec.md` 与 `Gitviz Ui Design.svg`。
> **分工**：架构、页面职责、交互跳转、持久化字段仍以 `docs/design/system-design.md` 为准；本文件不重复、也不修改它。

## 0. 怎么用这份文件

- 改配色、字号、圆角、间距、控件外观、状态效果：只读本文件。
- 改页面结构、跳转、`~/.gitviz` 下的文件字段：只读 `system-design.md` 的对应小节。
- 两者冲突时，**视觉看本文件**，结构看 `system-design.md`。
- `docs/design/visual-redesign/` 的两份原稿**降级为视觉参考草稿**：它们描述的是设计意图与图面效果，其中的类名、断点、行高、Hex 与本仓库实际不符（第 8.4 节逐条列出）。**冲突时一律以本文件为准，不得以原稿为依据改代码。**

本文件面向 AI 编程助手与协作者，力求可逐条核对；每节的约束都能落到具体文件或具体令牌上。

**章节编号只指本文件。** `AGENTS.md` 约定裸写的 `§x.y` 一律指 `system-design.md` 的章节，所以本文件内部引用自己时一律带"本文件"或直接写节号（如"见 5.2"）；引用 `system-design.md` 时必定连文件名一起写。两者不要混用。

## 1. 令牌的两层结构

令牌沿两个维度划分，不要混为一谈：**分层**（语义层 → 兼容层）与**写在哪**（样式表回退值 / 运行时注入）。

**分层**

- **语义层 `-md-sys-color-*`**：唯一事实源。变量名为 `-md-sys-color-` 加 M3 角色名，角色名中的连字符保留，例如 `on-surface-variant` → `-md-sys-color-on-surface-variant`，`surface-container-highest` → `-md-sys-color-surface-container-highest`。
- **兼容层 `-gv-*`**：现有 **26 个**全局令牌名全部保留，值改为对语义层的引用（如 `-gv-accent: -md-sys-color-primary;`）。

保留而不是重命名为 `-md-sys-*`，原因有两条：这 26 个名字已被全文大量引用，重命名等于把每个控件都改一遍，"截图比对、视觉零回归"的验收方式随之失效；而 JavaFX 的查找色允许令牌引用令牌（现有的 `-fx-accent: -gv-accent;` 正是如此），别名不带来运行时开销。

`-gv-row-bg` **不在** 26 个之内：它不是全局令牌，而是差异区单元格内部覆盖 `-gv-card` 的**局部别名**（`gitviz.css` 中只在 `.diff-lines-list .list-cell` 及其 `.diff-line-*` 变体里定义），用于按行类型切换整行底色。

**写在哪**

- **`.root`（浅色）与 `.root.dark`（深色）**：默认钴蓝主题在样式表里的**回退默认值**。即使运行时注入失败（例如配色计算抛错），界面仍按这套值正常渲染，不会出现无颜色或黑块。
- **预设色板块**：三套非默认色板以 `.root.gv-palette-*`（浅色）与 `.root.dark.gv-palette-*`（深色）选择器写在 `gitviz.css` 里，同样位于根令牌块，只覆写 `-md-sys-color-*` 语义令牌，不改 `-gv-*` 别名，也不改领域语义色（见 5.3）。
- **运行时注入**：`Appearance` 目前只把字号写到根节点的内联 `style` 上（配色由根节点样式类选择静态色板块；见 5.3）。

除这两处，任何地方都只引用令牌名，不写色值。本规格生效前遗留的三处例外（`.git-pill.pill-too-old` 的 `#bc4c00`、`.git-pill` 与 `.dialog-icon` 的 `white`）已在 #61 收敛：前者改用 `-gv-warning`，后两者按底色取对应的 `on-*` 角色（`.dialog-icon` 用固定的 `-md-sys-color-on-icon`，刻意不随主题变化）。`transparent` 不算例外——它是"无填充"的关键字，不携带色相。

## 2. 26 个令牌与 M3 角色的映射

Tone 为浅色 / 深色两档。Hex 列是**默认钴蓝种子 `#2563EB` 下的一次采样**，用于评审与截图核对；**规格是角色与 Tone，不是 Hex**——换种子色后 Hex 全部改变，而 Tone 差值保证的对比度不变。"派生档"指某角色的弱化、加深或描边档，由种子色计算得出，不单独固定 Hex。

| 令牌 | 对应 M3 角色 | Tone（浅/深） | 默认浅色 | 默认深色 | 用途 |
| --- | --- | :---: | --- | --- | --- |
| `-gv-text` | `on-surface` | 10 / 90 | `#0F172A` | `#F1F5F9` | 标题、正文、代码主文字 |
| `-gv-muted` | `on-surface-variant` | 30 / 80 | `#475569` | `#94A3B8` | 作者名、相对时间、快捷键提示 |
| `-gv-gutter-text` | `on-surface-variant` 弱化档 | 40 / 70 | 派生档 | 派生档 | 差异区行号，比正文浅一档以免抢占注意力 |
| `-gv-border` | `outline-variant` | 80 / 30 | `#E2E8F0` | `#263449` | 卡片细边框、分隔线、表格网格线 |
| `-gv-neutral` | `outline` | 50 / 60 | `#94A3B8` | `#475569` | 加载中胶囊底色、图表"其他"中性柱 |
| `-gv-surface` | `surface` | 98 / 6 | `#F8FAFC` | `#0B1120` | 主内容区画布底色 |
| `-gv-card` | 浅 `surface-container-lowest` / 深 `surface-container` | 100 / 12 | `#FFFFFF` | `#162032` | 卡片、列表行、对话框内容面（深色抬离画布 `#0B1120`，对齐设计稿深色色板） |
| `-gv-hover` | `surface-container-highest` | 90 / 22 | `#DCE4EE` | `#263449` | 悬停底色。独立成令牌，是因为深色下用 `derive()` 会算出接近白或接近黑 |
| `-gv-accent` | `primary` | 40 / 70 | `#2563EB` | `#60A5FA` | 主按钮、选中时间线节点、链接（深色取 `#60A5FA` 贴近设计稿钴蓝且全表面 ≥ 4.95:1） |
| `-gv-on-accent` | `on-primary` | 100 / 10 | `#FFFFFF` | `#0B1120` | 主按钮上的文字与图标 |
| `-gv-accent-soft` | `primary-container` | 95 / 22 | `#EFF6FF` | `#1E3A5F` | 选中的提交行、激活的导航项、筛选方案高亮 |
| `-gv-nav-selected` | `primary-container` + `on-primary-container` | 95 / 22 | 派生档 | 派生档 | 当前导航项。目标态统一为 `primary-container` 填充 + `primary-container-outline` 描边 + `on-primary-container` 文字 + 左侧 4px `primary` 指示条（与 6.2 的 `.gv-nav-item` 一致） |
| `-gv-info` | `primary` 加深档 | 35 / 80 | `#1D4ED8` | `#93C5FD` | 提示性文字的强调色。M3 无"信息"角色，归入 `primary` 家族，不自造非标准角色 |
| `-gv-info-bg` | `primary-container` | 95 / 22 | `#EFF6FF` | `#1E3A5F` | 提示条、教学气泡底色 |
| `-gv-info-border` | `primary-container` 描边档 | 85 / 55 | `#BFDBFE` | `#3B82F6` | 提示条描边、选中态容器描边 |
| `-gv-addition` | 领域语义色 `addition` | 35 / 65 | `#16A34A` | `#4ADE80` | `+142`、新增折线与柱状图、缓存命中绿点 |
| `-gv-add-bg` | `addition-container` | 96 / 22 | `#F0FDF4` | `rgba(6,78,59,0.65)` | 差异 `+` 行底色、`HEAD` 正常态胶囊底色 |
| `-gv-add-border` | `addition-container` 描边档 | 85 / 45 | `#BBF7D0` | `#059669` | 新增徽章描边、`HEAD` 正常态胶囊描边 |
| `-gv-add-gutter-bg` | `addition-container` 加深档 | 92 / 22 | `#DCFCE7` | `#064E3B` | 差异区 `+` 行行号列底色，比代码底色略深以便分隔 |
| `-gv-deletion` | 领域语义色 `deletion` | 40 / 70 | `#DC2626` | `#F87171` | `-28`、删除柱状图、危险按钮文字 |
| `-gv-del-bg` | `deletion-container` | 96 / 18 | `#FEF2F2` | `rgba(69,10,10,0.65)` | 差异 `-` 行底色、错误提示条底色 |
| `-gv-del-border` | `deletion-container` 描边档 | 85 / 45 | `#FECACA` | `#DC2626` | 删除徽章描边 |
| `-gv-del-gutter-bg` | `deletion-container` 加深档 | 92 / 22 | `#FEE2E2` | `#7F1D1D` | 差异区 `-` 行行号列底色 |
| `-gv-warning` | 领域语义色 `warning` | 45 / 75 | `#B45309` | `#FBBF24` | 分离头指针提示、失效书签边框与星标 |
| `-gv-warning-bg` | `warning-container` | 92 / 18 | `#FEF3C7` | `#451A03` | 失效书签卡片（目标态）、路径失效仓库徽章 |
| `-gv-warning-border` | `warning-container` 描边档 | 80 / 45 | `#FCD34D` | `#B45309` | 警告描边 |

**5 级 Surface 容器阶梯**（层级靠色调而非阴影表达，浅色下逐级加深、深色下逐级变亮）：

| 阶梯 | 令牌 | 浅 / 深 Tone | 用途 |
| --- | --- | :---: | --- |
| 第 5 级（最低） | `surface-container-lowest` | 100 / 4 | 卡片、列表行、对话框内容面 |
| 第 4 级 | `surface-container-low` | 96 / 10 | 左侧导航、表头、工具栏次级区 |
| 第 3 级 | `surface-container` | 94 / 12 | 输入框默认填充、元信息分组盒 |
| 第 2 级 | `surface-container-high` | 92 / 17 | 模态对话框、下拉菜单 |
| 第 1 级（最高） | `surface-container-highest` | 90 / 22 | 悬停底色、滚动条滑块 |

`surface` 本身（T98 / T6）是画布底色，不属于容器阶梯；`surface-dim`（87 / 6）留给沉降面（当前无使用处——拖放区最终做成无填充 + 虚线描边，见 6.3），`surface-bright`（100 / 24）用于需要比画布更亮的一层。原稿把 bright 的浅色 Tone 写成 98，与 `surface` 同值、失去"更亮"的语义，这里按角色语义取 100。

**核对方式**：`gitviz.css` 的 `.root` 块中 `-gv-*` 定义条数必须恰好为 26，且与上表逐行同名。多一个或少一个都视为违规。

## 3. 默认钴蓝浅/深色板与领域语义色

### 3.1 默认种子色

默认种子色 **`#2563EB`（钴蓝工坊）**。第 2 节表中未覆盖、但样式可能需要引用的 M3 角色取值如下（同一套钴蓝采样）。这张表是**取值参考**，不是要求全部落地：实施时只把真正用到的角色写进 `.root`，没用到的不要提前定义——过早铺开 17 个角色既没有收益，也会让"`.root` 恰好 26 个 `-gv-*`"的自检口径变模糊。

| M3 角色 | Tone（浅/深） | 默认浅色 | 默认深色 |
| --- | :---: | --- | --- |
| `secondary` | 40 / 70 | `#475569` | `#94A3B8` |
| `on-secondary` | 100 / 10 | `#FFFFFF` | `#0F172A` |
| `secondary-container` | 95 / 17 | `#F1F5F9` | `#1E293B` |
| `on-secondary-container` | 20 / 90 | `#334155` | `#E2E8F0` |
| `tertiary` | 40 / 70 | `#4F46E5` | `#818CF8` |
| `tertiary-container` | 97 / 15 | `#FAF5FF` | `#2E1065` |
| `on-tertiary-container` | 30 / 90 | `#7E22CE` | `#DDD6FE` |
| `on-addition-container` | 25 / 85 | `#166534` | `#86EFAC` |
| `on-deletion-container` | 35 / 80 | `#B91C1C` | `#FCA5A5` |
| `on-warning-container` | 30 / 88 | `#92400E` | `#FDE68A` |
| `error` | 40 / 80 | `#DC2626` | `#FCA5A5` |
| `error-container` | 90 / 30 | `#FEE2E2` | `#7F1D1D` |
| `on-error-container` | 10 / 90 | `#7F1D1D` | `#FEE2E2` |
| `surface-container-low` | 96 / 10 | `#F1F5F9` | `#111827` |
| `surface-container` | 94 / 12 | `#EEF2F6` | `#162032` |
| `surface-container-high` | 92 / 17 | `#E6ECF3` | `#1E293B` |
| `surface-dim` | 87 / 6 | `#E2E8F0` | `#0B1120` |
| `surface-bright` | 100 / 24 | `#FFFFFF` | `#1E293B` |
| `inverse-surface` | 20 / 90 | `#1E293B` | `#E2E8F0` |
| `inverse-on-surface` | 95 / 20 | `#F8FAFC` | `#0F172A` |
| `scrim` | 0（32% / 52%） | `rgba(15,23,42,0.32)` | `rgba(0,0,0,0.52)` |

**`-gv-*` 与 `-md-sys-*` 的取值关系**：现有 `.root` 里的 GitHub 采样值（`#0969da`、`#1f2328`、`#d0d7de` 等）是本规格生效前的历史值。切换到钴蓝种子后，浅色 `primary` 取 T40 得 `#2563EB`，深色取 T80 得 `#93C5FD`，与上表一致；实施时以 Token 计算结果为准，采样值仅用于比对。

### 3.2 领域语义色不可漂移

**绿色表示新增、红色表示删除、琥珀色表示警告，这条不随种子色改变。** 它们是阅读 Diff 的基本约定，若跟着种子色跑到别的色相，用户会读错。

三个语义色族只做两件事：

1. **色相朝种子色微调**，偏移量不超过 15°，避免与冷色/暖色种子割裂。
2. **Tone 锁定不动**，对比度由 Tone 差保证。

其余角色（`primary`、`secondary`、`tertiary`、`neutral`）允许随种子色整体旋转色相。**任何情况下不得**把 `addition` 改成红橙、把 `deletion` 改成绿青。

**仓库提交人区分色（`-md-sys-color-author-*`）**：为在同一仓库内直观区分不同提交人，样式表在 `.root` 与 `.root.dark` 中提供 8 组定性色槽（`blue`、`violet`、`teal`、`amber`、`rose`、`indigo`、`cyan`、`emerald`），每组含主色（圆点 / 柱状图）、容器浅底、细描边与容器文字 4 个语义令牌（文字/底 ≥ 4.5:1，图形/卡片 ≥ 3.0:1）。`AuthorColors` 按仓库作者汇总（提交数降序）依次分配，前 8 位作者零撞色，第 9 位起循环复用；覆盖 P3 提交列表/时间线/摘要、P4 柱状图/堆叠图/作者表、P5 详情头与 P6 书签页，且不改变新增绿/删除红的 Diff 语义色。

### 3.3 对比度等级

由 Tone 差决定，三档：

| 等级 | 关键 Tone 差 | 等效对比度 | 用途 |
| --- | :---: | :---: | --- |
| 标准 | ≥ 40 | ≈ 3:1 | 图形、大字、UI 组件边界（WCAG AA 大文本） |
| 中 | ≥ 50 | ≈ 4.5:1 | 正文与正文级信息（WCAG AA） |
| 高 | ≥ 70 | ≈ 7:1 | 投影演示、弱视用户（WCAG AAA） |

## 4. 字号、间距、圆角与海拔

### 4.1 字号：只用 `em`，`px` 只允许出现在根节点

- 根节点 `.root` 的 `-fx-font-size` **是唯一的 `px` 字号**，取设置里的界面字号（12～20，见 `system-design.md` 表 9）。
- 其余所有字号一律写成 `em` 相对值。当前 `gitviz.css` 中 87 处字号全部是 `em`，这条约定必须保持：改根字号即整窗等比缩放，不需要逐处改样式。
- **新写的样式不得出现 `px` 字号**；审查时用 `grep -n "font-size: *[0-9]*px" gitviz.css`，命中数必须为 1（仅 `.root`）。
- 差异区字号在 `em` 基础上再乘用户选择的差异字号比例，换算规则见 `system-design.md` §2.2.7 ③。

字体栈：

- 界面：`"PingFang SC", "Microsoft YaHei UI", "Microsoft YaHei", "Noto Sans CJK SC", "Segoe UI", sans-serif`
- 哈希 / 路径 / 差异代码：`"JetBrains Mono", "Cascadia Code", "Consolas", "Noto Sans Mono CJK SC", monospace`

### 4.2 间距：4px 基准，用 `px` 不用 `em`

4、8、12、16、20、24 六档。间距不用 `em` 是有意的——间距不需要随字号缩放，用 `em` 会让大字号下的卡片内边距跟着膨胀，把内容挤出可视区。

同一套 `-fx-padding` 里还混着两类不是"间距"的量，不受六档约束：**线宽**（如 `.gv-history-split > .split-pane-divider` 的 `0 2`、分隔条与焦点环的 1～2px）和**行高控制值**（如差异行的 `1 8` 上下 1px，贴着排才读得出块边界）。它们改大会直接改变控件厚薄或每行高度，不是"留白多一点少一点"，因此按实际绘制需要取值，审查时不要按六档判违规。

### 4.3 圆角：六档 + 胶囊

| 档位 | 值 | 用途 |
| --- | :---: | --- |
| 无 | `0` | 工具栏底边、状态栏、分隔线 |
| xs | `4` | 文件状态徽章（`M/A/D`）、代码行选区、行内小标签 |
| sm | `8` | 输入框、下拉框、哈希胶囊、次级按钮 |
| md | `12` | 卡片（时间线行、提交摘要、书签卡、KPI 卡） |
| lg | `16` | 拖放区、大图表卡片 |
| xl | `24` | 模态对话框（P2、P7、P8、P9、P10） |
| 胶囊 | `9999` | 导航激活项、`HEAD` 状态条、筛选标签 |

样式表中原本另有 `2`、`3`、`5`、`6`、`10` 五种散值，属历史遗留；`15` 已随弹窗图标收敛为胶囊，`.dialog-warning` 已在 #62 由 `6` 收敛到 `8`，P3/P5 的 `.view-switch` `5`、`.timeline-dot` `6`、`.merge-diff-notice` / `.diff-status-box` / `.diff-lines-list` / `.diff-encoding-notice` `6`、`.binary-badge` `10` 已在 #63 一并收敛（`.timeline-dot` 圆点改为 `9999`），P4 的 `2` / `3` / `5px` 已在 #64 收敛为 `4`，P6/P7/P10 的 `10` 与 `6` 已在 #65 收敛（`.bookmark-tag`→`8`、`.bookmark-dangling-badge`→`8`、`.bookmark-suggestions`→`8`、`.preset-summary-box`→`8`）。剩余位置按所属页面列在下面，**不在同一处改动里跨页收敛**——视觉改造按页面推进，混在一起会让截图比对失去基准：

| 散值 | 剩余位置 | 归属 |
| :---: | --- | --- |
| `3` | `.invalid-field` | P8，待 P8 视觉迁移 |
| `5` | `.status-dismiss` 的 `padding: 0 5`（#62 遗留） | P2，#67 走查 |

其中 **`6` 与 `10` 已全部收敛（0 处规则、0 条声明）**，样式表中不再出现。剩余散值收敛时逐项向最近档位靠：`2` / `3` → `4`；`5` → `4` 或 `8`；**不得新增六档与胶囊之外的取值。**

### 4.4 海拔：深色主题不用阴影

| 层级 | 浅色 | 深色 |
| --- | --- | --- |
| Level 0 主画布 | `surface`，无阴影 | 同 |
| Level 1 页面内卡片 | `surface-container-lowest` + `1px` `outline-variant` 描边 + 极轻阴影 `dropshadow(gaussian, rgba(15,23,42,0.05), 6, 0, 0, 2)` | **无阴影**，纯靠容器色调阶梯区分 |
| Level 3 模态与弹出菜单 | `surface-container-high` + 遮罩 `scrim` + 较重阴影 `dropshadow(gaussian, rgba(15,23,42,0.18), 24, 0, 0, 8)` | **无阴影**，靠 `1px` `outline-variant` 描边区分 |

`scrim` 只对**自绘遮罩**的容器有意义：JavaFX 的 `Dialog` 是独立顶层窗口，无法在 owner 上铺一层半透明遮罩，本仓库四个弹窗都用 `Dialog`，因此不铺遮罩（见 6.3）。

层级靠 **Surface 5 级色调阶梯**表达，不靠重阴影：JavaFX 桌面端大量阴影会明显拖慢渲染，且深色下阴影几乎不可见。

**颜色来源**：颜色只在 `gitviz.css` 的根令牌块（`.root`、`.root.dark` 与 `.root.gv-palette-*` / `.root.dark.gv-palette-*` 预设色板块）里出现；Java 代码与其余 CSS 规则只引用令牌，禁止硬编码 `#HEX` 或 `rgba(...)`。唯一例外是上表两组 `dropshadow` 的阴影色，只许原样用在对应层级的规则里。

### 4.5 状态层

叠加在当前容器底色之上，用透明度而非固定色：

| 状态 | 叠加 | 备注 |
| --- | :---: | --- |
| Hover | `8%` | 前景色或 `primary` 叠加 |
| Focus（键盘 Tab） | `10%` + `2px` 焦点环 | 焦点环用 `primary`，必须可见，供键盘用户定位 |
| Pressed | `10%` | 与 Hover 同档，靠形变（若实现）区分 |
| Disabled | 容器 `12%`、文字 `38%` | 不得只改文字色而不改容器，否则看起来仍可点 |

## 5. JavaFX 实现边界

这一节写的是**平台限制**，不是取舍偏好。实施时按此设计，不要照抄网页端的动效写法。

### 5.1 CSS 没有 `transition`

JavaFX CSS 不支持 `transition`，因此 `:hover` / `:pressed` / `:selected` 引起的颜色、圆角变化是**瞬时**的，不会自动补间。需要平滑过渡的地方必须在 Java 里用 `Timeline` + 自定义 `Interpolator` 驱动。

由此产生一个必然后果：设计稿里"按压时胶囊收缩为圆角"这类**形状变形只能瞬时跳变**，做不出连续 morph。因此标准 / 高表现力两档的差别体现在**档位与形态**上（圆角大小、是否用胶囊形），而不是过渡是否顺滑。**任何验收项都不能要求"形状平滑变形"。**

### 5.2 虚拟化列表红线

仓库里带 `cellFactory` / `rowFactory` 的列表控件共 **7 个**，全部走虚拟化与单元格复用，三条红线对它们一视同仁：

| 控件 | 类型 | 行高模型 |
| --- | :---: | --- |
| `HistoryView.table` | `TableView` | **固定** `ROW_HEIGHT`（`HistoryView.java:591` 的 `setFixedCellSize`） |
| `StatsView.authorTable` | `TableView` | **固定** `28`（`StatsView.java:530`） |
| `TimelineView.list` | `ListView` | 可变，由单元格内容与内边距决定 |
| `DiffPane.diffListView` | `ListView` | 可变（开启自动换行时长行会折行） |
| `CommitDetailView.fileListView` | `ListView` | 可变 |
| `BookmarksView.list` | `ListView` | 可变 |
| `RecentReposView.list` | `ListView` | 可变 |

另有 `BookmarkDialog.suggestions`（`ListView<String>`，未设 `cellFactory`）与 `FilterBar.presetBox` 的下拉弹层——它们同样复用单元格，只是当前单元格很轻，保持现状即可，改它们时按同样的红线办。

**注意容器与控件的区分**：表中涉及的六个外层类（`TimelineView`、`DiffPane`、`HistoryView`、`CommitDetailView`、`BookmarksView`、`RecentReposView`）**全部 `extends VBox`**，没有一个是列表控件；虚拟化发生在它们内部的列表字段上，约束要落到那个字段，不要落到外层容器。

1. **不得**在 `updateItem`（或 `ListCell` / `TableRow` 的重用回调）里挂阴影、创建 `Timeline` 或每帧重算配色。
2. **不得**让滚动触发动画：单元格滚动时只允许**即时换色**。
3. 行高由**单一来源**决定，上表两种模型不能混用。固定行高的两个列表由 `setFixedCellSize` 的实参决定（`HistoryView` 用 `ROW_HEIGHT` 常量，作者表写死 `28`）；其余 `ListView` 没有调用 `setFixedCellSize`，行高由单元格内容与 `.diff-line-*` 之类的内边距共同决定。
   - **不得**在样式表里对用 `setFixedCellSize` 的列表写 `-fx-pref-height`：虚拟化按固定行高算滚动位置，样式与常量不一致会出现跳动和空白行。
   - **不得**把差异区改成固定行高：那会让自动换行失效，长行被截断。
   - 视觉改造可以调整行高**常量**，但只改一处，且改完要在 `1280×800` 与 `960×640` 下确认没有空白行或半行。

### 5.3 换肤方式

`Appearance` 在 `MainWindow` 根 `StackPane` 上切换样式类（`dark`、`.gv-m3-standard` / `.gv-m3-expressive`、`.gv-palette-*`），配色相关的类只允许出现在根节点，不得散落到子控件。就地换肤，不重建场景图、不重载样式表，因此不闪烁。

现状（#66 已落地）与后续方向：

- 明暗：由 `Appearance` 给根节点加 `dark` 类（`Appearance.DARK_CLASS`），CSS 用 `.root.dark` 选择器；本规格若改用 `.gv-dark`，必须同步改选择器，**不能两套并存**。
- 风格模式：根节点挂 `.gv-m3-standard` / `.gv-m3-expressive`，`gitviz.css` 末尾的 `.root.gv-m3-expressive` 规则放大圆角并把主按钮与筛选 / 状态胶囊改为全圆角，代码区不参与。
- 预设色板：按 #66 的工程取舍采用**预计算静态色板类**（钴蓝工坊 / 青松代码 / 紫罗兰探索 / 琥珀暖阳），由根节点 `.gv-palette-*` 类选择 `gitviz.css` 中对应的根令牌块，不引入 CAM16/HCT 运行时引擎；语义色 `addition` / `deletion` / `warning` 在四套色板下保持不变。琥珀暖阳的种子 `#B45309` 与 `warning` 同值，主色因此取同色系更深的 `#92400E`（深色 `#FDBA74`，加深档 `#78350F`），避免主操作与警告徽章撞色。
- 运行时变量注入（若将来引入动态种子色）：算出的变量声明必须与字号**合并写入根节点 `style` 同一串**，避免两次 `setStyle` 互相覆盖；当前只写 `-fx-font-size`，不与样式表色板块冲突。

### 5.4 不动的东西

- 不引入 FXML / SceneBuilder，不破坏 `MainWindow`、`WorkspaceView extends BorderPane` 的现有继承关系。
- 不拆分多窗口，不改左侧三页签结构，不破坏 P5 原地替换 P3 并保留滚动位置的行为。
- 不改 `ui -> service -> persistence` 单向依赖；`service` 层不得出现 `javafx.scene.Node`，`ui` 层不得直接读写 `~/.gitviz`。
- 不在 Java 代码里写内联色值（`setStyle` 里出现 `#` 开头的色值即为违规）。

## 6. 组件样式类契约

### 6.1 类名规则

组件使用 **`.gv-*`** 前缀的语义类名。下表"现有类名"列是迁移前的实际类名，供实施时定位；**迁移时先加新类、再删旧类，一次只动一个页面**，避免整表重命名导致截图比对失效。一个 ticket 覆盖多个页面时按 ticket 一起迁（#63 一次迁完 P3 与 P5），代价只是截图比对失去基准，换取的是同一 ticket 内不留半套旧类名。标"新增"的表示当前无对应类。

状态变体用 `.is-*`：`.is-detached`（分离头指针）、`.is-active`（拖放悬停）、`.is-invalidated`（失效书签、路径已失效的最近仓库行）、`.is-add` / `.is-del` / `.is-hunk` / `.is-context` / `.is-note`（差异行）、`.is-add` / `.is-modify` / `.is-del` / `.is-info`（文件状态徽章）、`.is-merge`（时间线空心节点）。

### 6.2 工作区外壳

| 目标类 | 现有类名 | 要点 |
| --- | --- | --- |
| `.gv-toolbar` | `.workspace-toolbar` | 含首页、仓库下拉、`HEAD` 胶囊、只读徽章、刷新、设置；统一 `54px` 高、底边一条分隔线 |
| `.gv-readonly-badge` | 新增 | 工具栏常驻"只读"徽章，悬停说明"不会执行任何写操作" |
| `.gv-head-pill` / `.is-detached` | `.head-label` | 正常态用 `addition-container` + 绿点；分离头指针切 `.is-detached` 用 `warning-container`，并配初学者可读的悬浮说明。胶囊限宽 `320px`、超长分支名按 `ELLIPSIS` 截断，因此**两种状态都要挂悬浮提示**：正常态提示即胶囊全文，分离态提示为初学者解释（已含分支名与短哈希），否则截断后无法看全名 |
| `.gv-nav-rail` | `.workspace-nav` | **宽 170px**（不是设计稿的 200px）。底色由 `-gv-surface` 改为 `surface-container-low`，与画布拉开层次 |
| `.gv-nav-item` | `.workspace-nav .toggle-button` | 选中态：容器色填充 + 左侧 4px `primary` 指示条 + 快捷键提示右对齐（`Ctrl+1/2/3`） |
| `.gv-status-bar` | `.status-bar` | 左：提交总数与筛选后条数；中：缓存状态点；右：快捷键提示。三段之间用两端**等权**的弹性空隙分隔，圆点才落在中部而不是紧贴计数；空间不足时两个空隙先各自压到 0，截断顺序与单空隙时一致 |
| `.gv-cache-dot` / `.is-hit` `.is-build` `.is-rebuild` | 新增 | 缓存语义色圆点：`.is-hit` 绿=缓存命中；`.is-build` 蓝=全量构建**或增量更新**（两者都实际读了 Git）；`.is-rebuild` 琥珀=缓存损坏后重建**或写盘失败**（写失败该用警告色）。无缓存语义（空仓库、缓存关闭、只读跳过）时不画圆点、只留文字——颜色不是唯一信息来源 |
| `.gv-view-switch` | `.view-switch` | 列表 / 时间线切换，属 P3 视图内控件，不影响导航 |

工具栏与状态栏**不设断点**。两者横跨整窗，而最小窗口是 `960px`，按内容区算的 `860 / 760` 阈值在这两个控件上永远触发不到；写了也只是永不执行的死分支。布局改由三个可伸缩点承担：仓库下拉 `120–260px` 之间压缩、`HEAD` 胶囊超长时文字截断、空白区吸收剩余宽度，因此除超长分支名按 `320px` 限宽截断（有悬浮提示可看全名）外，`960×640` 下不出现文字截断或控件重叠，也满足 7.3 的"不新增第三套阈值"。

issue 原文要求的"`< 1200px` 收缩次要标签"同样**不落成断点**，而是由上面这套弹性布局替代。`1200` 在 `960–1200` 之间确实会触发，但一旦下拉可压、胶囊可截断、空白可吸收，再折叠文字只会在中间档凭空少一处信息，还多出一套与 `860 / 760` 并列的口径；7.3 明确不允许新增第三套阈值，因此这里只保留弹性伸缩一种机制。

### 6.3 P1 欢迎页 / P2 加载 / P9 消息

| 目标类 | 现有类名 | 要点 |
| --- | --- | --- |
| `.gv-welcome-view` | `.welcome-view` | 居中，内容区最大宽度约 760px |
| `.gv-welcome-title` | `.welcome-title` | 品牌标题，配一句"全程只读"的定位说明 |
| `.gv-drop-zone` / `.is-active` | `.drop-zone` / `.drop-zone-active` | 无填充 + `2px` 虚线描边（`-gv-neutral`），拖入时切 `.is-active` 用 `primary-container` 填充与 `primary` 描边高亮 |
| `.gv-recent-list` / `.gv-recent-item` | `.recent-list` / `.recent-row` | 每条含名称、路径、根哈希胶囊、最近打开时间。容器仍是 `.recent-panel`（Level 1 卡片），`.gv-recent-item` 挂在列表单元格里的行容器上（原 `.recent-row`），**行间距 `8` 与左对齐写在它自己的规则里**，Java 只负责组装"左侧信息 / 空隙 / 右侧信息"三段。路径失效的那一行由单元格挂 `.is-invalidated`（不再用旧名 `.recent-missing`）**且不显示最近打开时间与提交数**：右侧改挂徽章与"重新定位…"，徽章文案加长后若再并排时间与计数，名称会被挤到只剩几个字 |
| `.gv-pin-mark` | 新增 | 置顶星标。**独立节点，不往名称里拼 `★ `**：拼进文字会跟着名称一起被省略号截断，也没法单独控色。用 `-gv-warning`（§2 把星标归在 `warning` 族），仅置顶的那条显示 |
| `.gv-recent-name-row` | 新增 | 星标与名称同行容器。`HBox` 默认 `TOP_LEFT` 会让 `0.929em` 的星标与加粗名称基线错位，故显式 `center-left`；对齐只写这条规则里，Java 只组装节点 |
| `.gv-badge-invalid` | `.recent-warning` | 路径失效时显示琥珀徽章"路径失效 · 可重定位"，不得静默隐藏该条；路径文字保持原样，不再往括号里追加"位置已失效" |
| `.gv-dialog` | `.loading-dialog` / `.message-dialog` / `.bookmark-dialog` / `.preset-dialog` | 四个弹窗各自有外壳类，需补一个共同基类 `.gv-dialog` 统一内边距、底色与描边。`Dialog` 是带装饰的原生窗口，圆角 `24` 会让四角露出场景底色，因此挂到 `DialogPane` 上时圆角归零（`.dialog-pane.gv-dialog`）——**背景与描边两处必须一起归零**，只归零背景会让 `1px` 描边仍按 `24` 画，四角露出一道内弯弧线。层级靠 `surface-container-high` + 描边 + 浅色阴影表达；`scrim` 只对自绘遮罩的容器有意义，本仓库四个弹窗都用 `Dialog`，不铺遮罩 |
| `.gv-step-list` / `.gv-step-active` | `.loading-step-*` / `.step-active` | 加载步骤清单：`.gv-step-list` 容器（行间距 `8`）、`.gv-step` 每行（标记与文字的间距 `8`、左对齐，均写在这两条规则里）、`.gv-step-marker` + `.gv-step-done` / `.gv-step-active` / `.gv-step-pending` 标记、`.gv-step-text`（`.is-active` 时为当前步加粗） |
| `.gv-technical-details` | `.technical-details` | 面向初学者的默认折叠区，git 原始输出只放这里 |

### 6.4 P3 提交历史

| 目标类 | 现有类名 | 要点 |
| --- | --- | --- |
| `.gv-filter-bar` | `.filter-bar` | 搜索框、作者/时间/方案下拉、保存方案、重置。**匹配计数不在这里**——它属于"筛选结果"，跟着列表标题走（见下一行，`system-design.md` §2.2.2 ⑤） |
| `.gv-commit-list` | `.commit-table` | 虚拟化 `TableView`，遵循 5.2 红线；标题行 `.gv-list-head` 里的匹配计数用 `.gv-count`，选中行底色为 `primary-container`（`-gv-accent-soft`）而非 `primary` 实底（实底下增删数字与 `muted` 都要翻成白字才可读） |
| `.gv-timeline-view` | `.timeline-view` / `.timeline-list` | 按日期分组：`.gv-timeline-line` 竖线、`.gv-timeline-dot` 圆点（合并提交加 `.is-merge`，空心；圆角 `9999` 恒为正圆）、`.gv-timeline-spacer` 占位；内层 `ListView` 挂 `.gv-timeline-list` |
| `.gv-commit-cell` | `.timeline-subject` / `.timeline-hash` / `.timeline-author` / `.timeline-stats` | 主行标题 `.gv-commit-cell`（空说明加 `.muted`），副位 `.gv-commit-hash` 等宽短哈希、`.gv-commit-author` 作者、`.gv-commit-time` 相对时间（"3 分钟前"，由 `TimeDisplay.relative` 按当前时刻重算，提交时间未知时整段不显示）、`.gv-commit-stats` 右侧 `+N/-M` 与书签星标。分支/标签胶囊需要 `git for-each-ref`，不在只读白名单内，本页不含 |
| `.gv-summary-card` | `.commit-summary-view` / `.summary-body-box` | 完整哈希可复制、作者/时间/父提交、变更概览条 `.gv-summary-overview`（`primary-container` 浅底，文字用 `-gv-info`）、文件列表、底部主次按钮 |
| `.gv-chip` | `.git-pill` | 分支 / 标签胶囊，圆角 `9999`，`label` 级字号 |

### 6.5 P4 贡献统计

页面顺序固定为：范围条 → 4 张 KPI 卡 → 图表网格 → 作者明细表。作者明细表**整宽独占网格下方一行**，不与堆叠条并排——6 列数字半宽排不下。所有卡片挂 `.gv-card`（Level 1 骨架），P4 只补内边距。

| 目标类 | 现有类名（迁移前） | 要点 |
| --- | --- | --- |
| `.gv-stats-view` / `.gv-stats-scroll` | `.stats-view` / `.stats-scroll` | 页面骨架（VBox）与滚动容器（ScrollPane）；内边距 16，卡片统一挂 `.gv-card` |
| `.gv-scope-bar` / `.gv-scope-badge` / `.gv-scope-text` / `.gv-scope-hint` / `.gv-scope-action` | `.stats-scope-card` / `.stats-scope-badge` / `.stats-scope-text` / `.stats-scope-hint` / `.stats-edit-filters` | **显示 P3 当前筛选条件**，不提供独立的固定三档（见 8.1）。徽章是胶囊（`9999` + `primary-container`）；"修改筛选 / 重置筛选"都只写 P3 的 `FilterState` |
| `.gv-kpi-card` / `.gv-kpi-title` / `.gv-kpi-value` / `.gv-kpi-sub` | `.stats-overview-card` / `.stats-card` / `.stats-card-title` / `.stats-card-value` / `.stats-card-sub` | 数值用强调色区分增删；副标题写口径而非形容词 |
| `.gv-btn-group` + 内层 `.toggle-button` | `.stats-granularity-bar` / `.stats-granularity-button` | 粒度切换（按日/周/月），属分段控件；**不是**统计范围切换 |
| `.gv-chart`（另配 `.gv-bar-chart` / `.gv-line-chart`）、`.gv-chart-subtitle`、`.gv-bar-value`、`.gv-bar-other` | `.stats-bar-chart` / `.stats-line-chart` / `.stats-chart-subtitle` / `.stats-bar-value` / `.stats-bar-other` | 图表共用 `.gv-chart`：绘图区透明、纵向网格线去掉、横向虚线用 `outline-variant`。柱状图 `primary`、"其他"用 `neutral`；折线 `primary` 描边 + 数据点，**不叠面积渐变**（见 8.5） |
| `.gv-legend-swatch`（`.is-add` / `.is-del`）、`.gv-legend-label` | `.stats-legend-swatch` / `.stats-legend-add` / `.stats-legend-del` / `.stats-legend-label` | 图例必须同时有色块与文字 |
| `.gv-stacked-scroll` / `.gv-stacked-list` / `.gv-stacked-row` / `.gv-stacked-author` / `.gv-stacked-add` / `.gv-stacked-del` / `.gv-stacked-left` / `.gv-stacked-right` / `.gv-stacked-solo` / `.gv-stacked-total` | `.stats-stacked-*` | 堆叠条用 `addition` / `deletion`；行悬停用 `-gv-hover` 状态层 |
| `.gv-author-table` / `.gv-num` | `.stats-author-table` / `.stats-table-num` | 数字列等宽右对齐，便于纵向比对；选中行 `-gv-accent-soft`（增删数字保留语义色，不翻白字） |
| `.gv-empty-card` / `.gv-stats-footer` / `.gv-disclaimer` / `.gv-help-button` / `.gv-clickable` | `.stats-empty-card` / `.stats-footer` / `.stats-disclaimer` / `.stats-help-button` / `.stats-clickable-bar` / `.stats-stacked-clickable` | 空状态、口径说明与柱状图/堆叠条/表格行的下钻光标（`.gv-clickable` 是这三处共用的钩子） |

### 6.6 P5 提交详情与差异

| 目标类 | 现有类名 | 要点 |
| --- | --- | --- |
| `.gv-commit-detail` | `.commit-detail-view` | 面包屑返回 + 标题 + 折叠的技术详情 + 紧凑元信息条 |
| `.gv-file-list` / `.gv-change-badge` | `.changed-files-list` + `.change-type-*` | 列表本体挂 `.gv-file-list`，文件行用 `.gv-file-list .list-cell`（不为行另设类名），状态徽章 `.gv-change-badge` 加状态类：`A` → `.is-add`（`addition` 族）、`M` → `.is-modify`（`warning` 族）、`D` → `.is-del`（`deletion` 族）、`R`/`C`/`T` → `.is-info`（`info` 族）。文件状态图例（`.gv-file-legend`）是**纯文字、不含色块**，不承诺任何颜色，因此分色后无需改图例文案，也不存在"列表说修改、图例说新增"的矛盾。路径等宽（`mono`），超长时由 `OverrunStyle.CENTER_ELLIPSIS` 省略中段、保留首尾——目录层级与扩展名比中段更有辨识度；完整路径见悬停提示。右侧增删行数 |
| `.gv-diff-line` + `.is-add` / `.is-del` / `.is-hunk` / `.is-context` | `.diff-line-add` / `.diff-line-del` / `.diff-line-hunk` / `.diff-line-context` | 行底色严格用 `-gv-add-bg` / `-gv-del-bg` / `-gv-info-bg`；禁止自造色值。行类型是 `.gv-diff-line` 上的状态类（另有 `.is-note` 表示"文件末尾没有换行符"这类说明行） |
| `.gv-diff-gutter` | `.diff-gutter` | 旧/新双列行号右对齐，用 `-gv-gutter-text`，`+` 行用 `-gv-add-gutter-bg`；代码文本 `.gv-diff-code` |
| `.gv-diff-note` | `.diff-line-note` / `.merge-diff-notice` | 二进制文件、合并提交等无法逐行比对时的说明，不用红色错误样式 |

### 6.7 P6 / P7 / P8 / P10

| 目标类 | 现有类名 | 要点 |
| --- | --- | --- |
| `.gv-bookmarks-view` | `.bookmarks-view` | 搜索 + 排序 + 标签筛选胶囊行（`.bookmark-tag-filter` 圆角按 §4.3 收 `9999`、padding `4 12`）+ 行右侧"仅看有效书签"胶囊开关（`.gv-only-valid-toggle`，圆角 `9999`，选中/悬停与同排筛选标签一致）（#65 已迁移；页面间距收敛到 `8`）。开关是**视图层过滤**：只决定列不列出，关掉即回到全量，不删除书签、不改 `BookmarkQuery` / `BookmarkService` 的检索与持久化语义；开关打开导致筛空时，空状态文案提示先关闭它 |
| `.gv-bookmark-card` / `.is-invalidated` | `.bookmark-card` / `.dangling` / `.bookmark-dangling-badge` | 失效书签（历史被 rebase/reset 重写）。失效卡用警告容器底 `-gv-warning-bg` + 警告色虚线描边 `-gv-warning-border`，与有效卡片刻意区分（`system-design.md` §2.2.5 ②）；卡片圆角按 §4.3 卡片级取 `12`。选中/悬停失效卡时仍保留警告底色与警告描边，不被正常卡的悬停/选中态覆盖。"已失效"徽章（`.bookmark-dangling-badge`）用 `warning` 文字 + `warning-bg` 底 + `warning-border` 描边，圆角 `10`→`8`、padding `1 8`→`4 8` 按 §4.2 收到 4px 网格。要求**保留快照入口**，不得自动删除书签 |
| `.gv-tag` | `.bookmark-tag` | 标签胶囊 + 可移除的叉号，`label` 级字号；圆角由 `10` 收敛到 `8`、padding `2 4 2 8`→`4 8`（#65，按 §4.3 小控件档与 §4.2 4px 网格；`12` 留给卡片级控件） |
| `.gv-bookmark-dialog` | `.bookmark-dialog` | 关联提交只读摘要 + 标签输入 + 多行笔记 + 右下角取消/保存；DialogPane 同时挂 `.gv-dialog`（#65）；标签建议区 `.bookmark-suggestions` 圆角 `6`→`8` |
| `.gv-settings-dialog` | 新增（现仅 `.settings-scroll`） | 四个分组：常规、Git 环境、差异显示、缓存与数据；分组标题与说明用 `body` 级字号。**P8，本单不迁移，留待 #66** |
| `.gv-form-hint` / `.is-error` | `.form-hint` / `.form-hint-error` | 校验失败时同时标红边框与说明文字，不能只变色不给原因（初学者文案要求见 `AGENTS.md`）。**仅 P8 `SettingsDialog` 使用，随 P8 留待 #66** |
| `.gv-preset-dialog` | `.preset-dialog` | 方案名输入 + 当前条件只读回显 + "设为仓库默认方案"复选，并说明相对时间每日重算；DialogPane 同时挂 `.gv-dialog`，条件回显盒圆角 `6`→`8`、padding `10 12`→`12`（#65） |

## 7. 响应式断点

断点按**内容区宽度**判断，不是窗口宽度——左侧导航固定 170px 会吃掉一截，按窗口算会差出 170px。窗口本身最小 `960 × 640`，默认 `1280 × 800`。

还有两个容易踩的点：

1. **P3 与 P4 的基准不是同一个宽度**。P3 判 `HistoryView` 自身宽度（`widthProperty`），P4 判滚动视口宽度（`viewportBounds`）**再扣掉页面左右内边距（16×2）**。所以同为"内容区 790px"，P3 看到 790、P4 看到 758 左右。阈值因此不能合并成一个常量。
2. **规格原稿按窗口写"宽屏 ≥1200 / 紧凑 960–1199"，实际落成三档**（见下表）。原稿的窗口阈值换算到内容区后无法同时满足 P3 与 P4，照抄会与 `HistoryView`、`StatsView` 里的常量冲突。

### 7.1 三档行为

| 档位 | 内容区宽度 | P3 | P4 |
| --- | :---: | --- | --- |
| 宽屏 | ≥ 860 | 左侧列表 + 右侧摘要并排，分隔比例取设置里的 `window.historySplit` | 图表两列，KPI 卡片 4 列 |
| 中间档 | 760 – 859 | 摘要区下沉到列表下方，分隔条恢复默认比例 | 图表改单列堆叠，KPI 仍 4 列 |
| 最紧凑 | < 760 | 同中间档 | 图表单列 + KPI 卡片 2×2 |

### 7.2 阈值与判定位置

| 阈值 | 判定位置 | 行为 |
| --- | :---: | --- |
| 内容区 `< 860px` | `HistoryView.SIDE_BY_SIDE_MIN_WIDTH` | P3 摘要区改到列表下方，上下排列 |
| 视口扣掉页面内边距后 `< 860px` | `StatsLayout.CHARTS_WIDE_MIN_WIDTH` | P4 图表网格从两列改单列堆叠 |
| 视口扣掉页面内边距后 `< 760px` | `StatsLayout.CARDS_WIDE_MIN_WIDTH` | P4 的 KPI 卡片从 4 列改 2×2 |

### 7.3 规则

- **不出现水平滚动条**是硬要求（`system-design.md` §2.1）。任何宽度下内容必须完整可读，允许纵向滚动。
- 断点切换只改布局方向与网格列数，**不改内容与文案**；不得在窄屏隐藏关键信息（如筛选结果计数、缓存状态）。
- 三个阈值是常量，改之前先确认 `system-design.md` §2.1 的描述仍成立，并同步更新本节与 8.4 节。
- P4 的两个阈值放在 `StatsLayout`（纯 Java，不依赖 JavaFX）里判定：`StatsView` 继承 `ScrollPane`（即 `Control`），静态方法挂在它上面会让断点逻辑在无图形环境里无法单测。960×640 下视口约 776，扣掉内边距得 744，正好落在 760 之下——**不要为了方便把判据改回裸视口宽度**，那样 4 列 KPI 会挤在 744 的网格里。
- 新增页面或弹窗若也要断点行为，按 **内容区宽度**（不是窗口宽度）判断，阈值复用 860 / 760，不新增第三套数值。

## 8. 明确不做

### 8.1 P4 不引入固定"近 30 天 / 近 90 天 / 全部历史"三档按钮

设计稿画了这组分段控件，但 P4 现有的统计范围条显示的是 **P3 当前的筛选条件**，粒度则默认按时间跨度自动选择按日 / 周 / 月（用户可手动覆盖；日期筛选条件一变，手动选择即被清除、重新回到自动）。改成固定三档范围会与 P3 筛选脱钩，出现"范围条说 90 天、列表筛的是 30 天"的二义，违反 `system-design.md` §1.2 的"统计口径透明"。

若将来确需快捷范围，应做成**写入 P3 筛选条件**的快捷入口，而不是在 P4 另立一套范围。

### 8.2 不新增任何写 Git 的操作入口

视觉改版不改变只读原则。工具栏、右键菜单、详情页都不得因配色或布局调整而加入 `commit`、`push`、`checkout`、`rebase` 之类入口。白名单子命令清单见 `AGENTS.md` 的硬约束一节。

### 8.3 不引入外部依赖，不改持久化字段

- 本规格不要求引入 `material-color-utilities` 等第三方配色库；HCT 转换如需实现，写在 `edu.pbl.gitviz.ui.theme` 下的纯 JDK 数学代码里。
- 本文件**不定义** `settings.json` 的新字段，也不改 `schemaVersion`。需要说清的是：设计稿提到的四项外观设置（风格模式、种子色、对比度、减弱动效）**目前在 `system-design.md` 表 9 里还没有对应字段**，表 9 只登记了 `theme`、`uiFontSize` 等既有项。这四项的字段名、类型、默认值与版本升级，必须由实施它们的那次改动在同一个 PR 里一并写入 `system-design.md` 表 9 和 §3.5 的迁移说明；在此之前，本文件只描述它们的**视觉语义**，不描述持久化格式。
- 不在仓库目录写入任何文件，不引入数据库。

### 8.4 不照抄设计稿的图面细节

`docs/design/visual-redesign/` 的两份原稿在以下四处与仓库实际不符，**实施时以下表为准**：

| 原稿写法 | 实际情况 | 以谁为准 |
| --- | --- | --- |
| 左侧导航 200px | 170px（`.workspace-nav` 的 `-fx-pref-width`） | 本文件 |
| 时间线固定行高 74px（SVG 内为 72） | 时间线 `TimelineView.list` 是**可变行高**的 `ListView`，没有行高常量；`30` 是提交列表 `HistoryView.table` 的 `ROW_HEIGHT`，两者不是同一个控件 | 本文件 5.2：行高由单一来源决定，样式表不写死 |
| 窗口 `≥1200px` 双栏 / `960–1199px` 紧凑 | 按内容区 `860` / `760` 判断，落成宽屏 / 中间档 / 最紧凑三档 | 本文件 7.1–7.2 |
| 组件类 `.gv-toolbar` 等已存在 | 现有类名无前缀，见第 6 节迁移表 | 本文件第 6 节 |

原稿中对"弹簧物理动效、形状平滑 morph"的描述同样按 5.1 处理：JavaFX CSS 不支持过渡，只能瞬时切换或用 `Timeline` 显式驱动。

### 8.5 P4 折线图不叠面积渐变

设计稿在折线下方画了 `primary` 渐变面积。JavaFX `LineChart` 没有面积填充：要么自绘一层 `Path` / `Area` 叠在绘图区上，并且跟着数据刷新、粒度切换、窗口缩放同步重算几何，错位风险明显高于它带来的信息量。P4 因此落地为 `primary` 描边 + 数据点（本文件 §6.5）。若将来要做，应与图表重建逻辑一起设计，不在视觉 ticket 里顺手加。

## 9. 自检清单

改完视觉相关代码，逐条核对：

- [ ] `gitviz.css` 的 `.root` 块内 `-gv-*` 定义恰好 26 条，与第 2 节同名同集合（第 2 节按语义分组排列，不要求与 `.root` 的物理顺序一致），无新增无遗漏；预设色板块只覆写 `-md-sys-color-*`，不重复定义 `-gv-*`。
- [ ] 除根令牌块（`.root`、`.root.dark` 与四套 `.root.gv-palette-*` / `.root.dark.gv-palette-*`）外，样式表里没有 HEX 字面量，也没有 `white` / `black` 这类命名色，也没有 `rgba(`。唯一例外是 4.4 节的两组 `dropshadow` 阴影色，只许原样用在对应层级的规则里；`transparent` 不算色值。原先的三处遗留已在 #61 收敛。
- [ ] `grep -c "font-size: *[0-9]*px" src/main/resources/edu/pbl/gitviz/ui/gitviz.css` 结果为 1（仅 `.root`）。
- [ ] 组件圆角只出现在 `0 / 4 / 8 / 12 / 16 / 24 / 9999` 中。`2 / 3 / 5 / 6 / 10 / 15` 按 4.3 节逐项收敛：P1、工作区外壳、P3/P5、P4 已收敛完毕，`15` 与 `.dialog-warning` 已在本轮及 #62 收敛，P6/P7/P10 的四处（`.bookmark-tag` / `.bookmark-dangling-badge` / `.bookmark-suggestions` / `.preset-summary-box`）已在 #65 收敛；剩余 P8 的 `.invalid-field`、P2 的 `.status-dismiss` padding 按 4.3 节的表随所属页面处理，不在同一 PR 里跨页改。焦点环规则沿用了 modena 的多层 `-fx-background-radius`（含 `1` / `2`），属几何构造，不参与收敛。
- [ ] 5.2 表里那 7 个列表控件的重用回调里没有阴影、动画或配色计算；两个固定行高的列表没有在样式表里被写 `-fx-pref-height`。
- [ ] 窗口缩到 `960 × 640` 时，P1 欢迎页与工作区外壳（工具栏 / 导航 / 状态栏）无水平溢出、无控件重叠，P3、P4、P5、P6 无水平滚动条、无文字截断；P3 摘要已下沉、P4 图表已单列（视口扣掉页面内边距后不足 760 时 KPI 转 2×2）。
- [ ] 浅色与深色两套下，`addition` / `deletion` / `warning` 仍分别是绿 / 红 / 琥珀。
- [ ] 没有新增写 Git 的入口，`ui -> service -> persistence` 依赖方向未变。
- [ ] `./mvnw test`（Windows：`.\mvnw.cmd test`）全部通过。
