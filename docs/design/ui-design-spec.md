# GitViz 前端视觉规格（ui-design-spec）

本文是 GitViz 视觉、配色与 CSS 改版的**唯一前端规格**。架构、页面职责、跳转、持久化仍以 `docs/design/system-design.md` 为准（文中 `§x.y` 均指该文档）。

- `docs/design/visual-redesign/`（`gitviz-m3-ui-design-spec.md`、`Gitviz Ui Design.svg`）降级为**视觉参考草稿**；与本文冲突时以本文为准。
- 本文只描述视觉层，不改变 §1.2 设计原则、P1–P10 页面职责与 T01–T25 跳转。
- 实现偏离本文时，在同一个 PR 里修改本文。

---

## 1. 实现边界

| 项 | 规定 |
| :--- | :--- |
| 分层 | 主题与令牌只在 `ui` 层（`gitviz.css`、`Appearance`）；`service`/`persistence` 不感知样式 |
| 只读 | 任何工具栏、菜单、详情页都不出现写 Git 操作入口 |
| 构建方式 | 纯 Java 构建节点 + `src/main/resources/edu/pbl/gitviz/ui/gitviz.css`；不引入 FXML |
| 颜色来源 | 颜色只在 `gitviz.css` 的 `.root` / `.root.dark` 令牌块里出现；Java 代码与其余 CSS 规则只引用令牌，禁止硬编码 `#HEX`。唯一例外是第 4.4 节规定的 `dropshadow` 阴影色 `rgba(...)`，只许原样用在那里 |
| 字号 | 根节点 `-fx-font-size: 14px` 是唯一的 `px` 字号；其余一律用 `em`（相对根字号），新样式不得出现 `px` 字号 |
| 无过渡动画 | JavaFX CSS 没有 `transition`：`:hover`/`:pressed`/`:selected` 的颜色与圆角变化**瞬时完成**。原稿的“弹簧动效 / 形状平滑变形”不做；需要动画时只能用 Java `Transition`，且受下一行“虚拟化列表红线”约束 |
| 虚拟化列表红线 | `TimelineView`、`DiffPane`（及其 `ListCell`）在 `updateItem` 中禁止挂 `-fx-effect` 阴影、禁止启动动画、禁止创建新节点树；行内状态只靠切换样式类 |
| 主题切换 | 只切换根节点样式类（`.dark`），不重建场景图 |
| 依赖 | 不引入外部 Maven 依赖 |

---

## 2. 令牌两层结构

1. **语义层 `-md-sys-color-*`**：按 Material Design 3 颜色角色命名，作为颜色的唯一事实源，在 `.root`（浅色）与 `.root.dark`（深色）中各定义一次。
2. **兼容层 `-gv-*`**：保留现有 `gitviz.css` 的 **26 个全局令牌名**，能对应 M3 角色的写成对语义层的引用（如 `-gv-accent: -md-sys-color-primary;`）；信息、新增、删除、警告这类领域色没有对应的 M3 角色，直接定义色值（见 3.3 表“直接定义”行）。全文现有规则继续引用 `-gv-*`，无需逐个改写。JavaFX 查找色支持令牌引用令牌（现有 `-fx-accent: -gv-accent;` 即此用法），无运行时开销。

不虚构不存在的旧名：原稿中的 `-gv-chip-bg`、`-gv-secondary`、`-gv-tertiary`、`-gv-border-strong`、`-gv-panel`、`-gv-sidebar`、`-gv-error`、`-gv-addition-container` 等在仓库中**不存在**，不得当作兼容别名。需要新角色时直接用 `-md-sys-color-*`。

`-gv-row-bg` **不是全局令牌**：它是 `ListCell` 局部别名（只在 `.diff-lines-list .list-cell` 系列规则内按行状态重新赋值为 `-gv-card` / `-gv-info-bg` / `-gv-add-bg` / `-gv-del-bg` / `-gv-surface`），不进入 `.root` 块，也不计入 26 个。

---

## 3. 默认钴蓝色板

默认种子色 `#2563EB`（钴蓝，取自 `Gitviz Ui Design.svg`）。下列值是默认主题的取值；若后续实现种子色切换（#66），变化的是语义层的值，3.3 表的映射关系不变。例外：`-gv-hover` 的浅色和深色有意引用不同角色，因为深色下悬停底要比卡片亮一级。

svg 色板只给出 8 个令牌的浅 / 深色值（surface、card、accent、addition、deletion、warning、text、muted）。其余容器色和深色领域底，按同色相的 slate / blue / green / red / amber 阶梯补齐，取值以满足 3.4 节对比度为准。

### 3.1 语义层（`-md-sys-color-*`）

| 令牌 | 浅色 | 深色 | 用途 |
| :--- | :---: | :---: | :--- |
| `primary` | `#2563EB` | `#3B82F6` | 主按钮、选中时间线节点、焦点环、链接 |
| `on-primary` | `#FFFFFF` | `#0F172A` | 主按钮文字 |
| `primary-container` | `#DBEAFE` | `#1E3A8A` | 激活导航、选中行底、变更概览条 |
| `on-primary-container` | `#1E3A8A` | `#DBEAFE` | 上述容器内文字 |
| `secondary-container` | `#E2E8F0` | `#263449` | 次级按钮、哈希胶囊、未选胶囊 |
| `on-secondary-container` | `#1E293B` | `#E2E8F0` | 次级容器内文字 |
| `tertiary` | `#6D28D9` | `#DDD6FE` | 书签标签点缀、KPI 点缀 |
| `error` | `#DC2626` | `#FCA5A5` | 校验错误、错误图标 |
| `error-container` | `#FEE2E2` | `#7F1D1D` | 错误提示条底 |
| `surface` | `#F8FAFC` | `#0B1120` | 主画布 |
| `surface-container-lowest` | `#FFFFFF` | `#162032` | 内容卡片 |
| `surface-container-low` | `#F1F5F9` | `#111827` | 左侧导航、表头、悬停底 |
| `surface-container` | `#EEF2F6` | `#1A2537` | 输入框填充、元信息分组盒 |
| `surface-container-high` | `#E6ECF3` | `#1E293B` | 弹窗、下拉菜单 |
| `surface-container-highest` | `#DCE4EE` | `#263449` | 按下态、滚动条滑块 |
| `on-surface` | `#0F172A` | `#F1F5F9` | 正文、标题 |
| `on-surface-variant` | `#64748B` | `#94A3B8` | 作者、时间、次要说明 |
| `outline` | `#94A3B8` | `#64748B` | 输入框边框、行号、中性图形 |
| `outline-variant` | `#E2E8F0` | `#263449` | 卡片细边、分隔线 |

> 深色 `surface-container-lowest`（卡片）取 svg 的 `#162032`，比 `surface` 亮一级：深色靠色调阶梯区分层级，不靠阴影。

### 3.2 领域语义色（语义锁定，不随种子色漂移）

新增=绿、删除=红、警告=琥珀，色相固定，任何种子色、对比度设置下都不得改变色相族。

| 令牌 | 浅色 | 深色 |
| :--- | :---: | :---: |
| `-gv-addition`（直接定义，非别名） | `#16A34A` | `#22C55E` |
| `-gv-deletion` | `#DC2626` | `#F87171` |
| `-gv-warning` | `#B45309` | `#FBBF24` |

> svg 色板里浅色警告标的是 `#D97706`（svg 其他位置也用到 `#B45309`），但 `#D97706`在白底上对比度约 3.2:1，不够正文文字使用（现有 `-gv-warning` 用作文字）。浅色定为 `#B45309`（≈ 5:1）；`#D97706` 只可用于 `-gv-warning-border` 这类图形。

### 3.3 26 个兼容令牌映射表

与 `gitviz.css` `.root` / `.root.dark` 块逐一对应，一个不少、一个不多。

| # | `-gv-*` 令牌 | 引用的语义角色 / 定义 | 浅色值 | 深色值 |
| :-: | :--- | :--- | :---: | :---: |
| 1 | `-gv-text` | `on-surface` | `#0F172A` | `#F1F5F9` |
| 2 | `-gv-muted` | `on-surface-variant` | `#64748B` | `#94A3B8` |
| 3 | `-gv-gutter-text` | `outline` | `#94A3B8` | `#64748B` |
| 4 | `-gv-border` | `outline-variant` | `#E2E8F0` | `#263449` |
| 5 | `-gv-surface` | `surface` | `#F8FAFC` | `#0B1120` |
| 6 | `-gv-card` | `surface-container-lowest` | `#FFFFFF` | `#162032` |
| 7 | `-gv-accent` | `primary` | `#2563EB` | `#3B82F6` |
| 8 | `-gv-info` | 直接定义（信息文字） | `#1D4ED8` | `#93C5FD` |
| 9 | `-gv-info-bg` | 直接定义（信息底 / Diff 区块头底） | `#EFF6FF` | `#172554` |
| 10 | `-gv-info-border` | 直接定义 | `#BFDBFE` | `#1E40AF` |
| 11 | `-gv-addition` | 领域色 | `#16A34A` | `#22C55E` |
| 12 | `-gv-add-bg` | 直接定义（Diff `+` 行底） | `#DCFCE7` | `#12301F` |
| 13 | `-gv-add-border` | 直接定义 | `#BBF7D0` | `#15803D` |
| 14 | `-gv-add-gutter-bg` | 直接定义（`+` 行号槽） | `#BBF7D0` | `#164A2B` |
| 15 | `-gv-deletion` | 领域色 | `#DC2626` | `#F87171` |
| 16 | `-gv-del-bg` | 直接定义（Diff `-` 行底） | `#FEE2E2` | `#3A1C22` |
| 17 | `-gv-del-border` | 直接定义 | `#FECACA` | `#B91C1C` |
| 18 | `-gv-del-gutter-bg` | 直接定义（`-` 行号槽） | `#FECACA` | `#5A2229` |
| 19 | `-gv-warning` | 领域色 | `#B45309` | `#FBBF24` |
| 20 | `-gv-warning-bg` | 直接定义（失效书签底） | `#FEF3C7` | `#33270F` |
| 21 | `-gv-warning-border` | 直接定义 | `#D97706` | `#B45309` |
| 22 | `-gv-nav-selected` | `on-primary-container` | `#1E3A8A` | `#DBEAFE` |
| 23 | `-gv-neutral` | `outline` | `#94A3B8` | `#64748B` |
| 24 | `-gv-on-accent` | `on-primary` | `#FFFFFF` | `#0F172A` |
| 25 | `-gv-hover` | `surface-container-low`（浅）/ `surface-container-high`（深） | `#F1F5F9` | `#1E293B` |
| 26 | `-gv-accent-soft` | `primary-container` | `#DBEAFE` | `#1E3A8A` |

深色容器底一律用不透明色（不用 `rgba`），保证 `-gv-row-bg` 叠在任何父底上结果一致。

`.root` 中的 JavaFX 内置变量保持映射：`-fx-accent` / `-fx-focus-color` → `-gv-accent`；深色额外映射 `-fx-background` → `-gv-surface`、`-fx-control-inner-background` → `-gv-card`、`-fx-text-background-color` → `-gv-text`。

### 3.4 对比度要求

正文文字 / 背景组合（`-gv-text`、`-gv-muted` 对 `-gv-surface`、`-gv-card`；`-gv-on-accent` 对 `-gv-accent`；`-gv-nav-selected` 对 `-gv-accent-soft`；领域色文字对其 `-bg`）在两套主题下均 ≥ 4.5:1；纯图形（边框、圆点、行号槽）≥ 3:1。

---

## 4. 字体、间距、圆角、海拔

### 4.1 字体

- 无衬线：`"Microsoft YaHei UI", "Microsoft YaHei", "PingFang SC", "Noto Sans CJK SC", "Segoe UI", sans-serif`
- 等宽（哈希 / 路径 / Diff）：`"JetBrains Mono", "Cascadia Code", "Consolas", monospace`

字号档位（根 14px，全部以 `em` 书写）：

| 档位 | em | ≈px | 用途 |
| :--- | :---: | :---: | :--- |
| headline | `1.857em` | 26 | P1 主标题 |
| title-large | `1.286em` | 18 | 弹窗标题、P5 提交标题、P4 KPI 数值 |
| title-medium | `1.143em` | 16 | P3 摘要标题、卡片区块标题 |
| title-small / body | `1em` | 14 | 时间线提交标题、正文 |
| body-small | `0.929em` | 13 | 元信息、说明文字 |
| label | `0.857em` | 12 | 胶囊、标签、状态栏 |
| code | `0.857em` | 12 | Diff 代码行与行号（等宽字体栈） |
| caption | `0.786em` | 11 | 短哈希、徽章、快捷键提示 |

新样式只能选用上表档位，不新增零散 em 值。

### 4.2 间距

以 `4px` 为基准：`4`（徽章内）/ `8`（同行控件间距）/ `12`（卡片内区块）/ `16`（卡片内边距）/ `20`（工作区外边距、弹窗内边距）/ `24`（P1 大区块）。

### 4.3 圆角档位

| 档位 | 值 | 用途 |
| :--- | :---: | :--- |
| xs | `4` | 文件状态徽章 `A/M/D/R`、代码行选区 |
| sm | `8` | 输入框、下拉框、次级按钮、哈希胶囊 |
| md | `12` | 内容卡片（时间线、摘要、书签卡、KPI） |
| lg | `16` | P1 拖放区、图表卡片 |
| xl | `20` | 模态弹窗 |
| full | `999` | HEAD 胶囊、筛选标签、导航激活胶囊 |

### 4.4 海拔

- Level 0：`surface` 画布，无阴影。
- Level 1：卡片 = `-gv-card` + `1px -gv-border`；浅色可加 `dropshadow(gaussian, rgba(15,23,42,0.05), 6, 0, 0, 2)`；**深色无阴影**。
- Level 3：弹窗 / 下拉菜单 = `surface-container-high`；浅色 `dropshadow(gaussian, rgba(15,23,42,0.18), 24, 0, 0, 8)`；深色无阴影，靠 `1px outline-variant` 描边。
- 阴影只能挂在卡片 / 弹窗容器上，禁止挂在虚拟化列表的单元格上。

---

## 5. 状态层

瞬时切换（见第 1 节）：

| 状态 | 规则 |
| :--- | :--- |
| hover | 底色换为 `-gv-hover` |
| pressed | 底色换为 `surface-container-highest` |
| selected | 底色 `-gv-accent-soft`，文字 `-gv-nav-selected`；导航项再加左侧 `4px` `-gv-accent` 竖条 |
| focused（键盘） | `-fx-focus-color: -gv-accent` 焦点环，不加额外阴影 |
| disabled | `-fx-opacity: 0.38` |

---

## 6. 组件样式类契约（P1–P10）

现有样式类保留（已被测试与代码引用）；新增类统一用 `gv-` 前缀叠加在现有类上，不改名、不删除旧类。

本节只约定样式类名和视觉要点。表中涉及的交互，包括快捷键提示、缓存状态圆点、复制完整哈希、第 7 节的 `.gv-compact` 断点切换，都不在本文范围内，由后续 ticket（#62–#64、#66）按 `system-design.md` 实现或另行确认；`gv-` 新类也在对应 ticket 落地时才加。

| 页面 / 组件 | 实现类 | 现有类（保留） | 新增类 | 要点 |
| :--- | :--- | :--- | :--- | :--- |
| 工具栏 | `WorkspaceView` 顶部 | `.workspace-toolbar`、`.git-pill` | `.gv-toolbar`、`.gv-head-pill`（+`.is-detached`）、`.gv-readonly-badge` | 底色 `-gv-card`，底边 `1px -gv-border`；HEAD 正常用 `-gv-add-bg`，分离头指针用 `-gv-warning-bg` |
| 左侧导航 | `WorkspaceView` 左侧 | `.workspace-nav`、`.view-switch` | `.gv-nav-rail`、`.gv-nav-item` | 宽 200；激活项按第 5 节 selected；右侧快捷键 `Ctrl+1/2/3` 用 caption 档 |
| 状态栏 | `WorkspaceView` 底部 | `.status-bar`、`.status-link`、`.status-dismiss` | `.gv-status-bar`、`.gv-cache-dot`（+`.is-hit` / `.is-building` / `.is-rebuild`） | 高约 32；缓存圆点：命中绿、构建蓝、重建琥珀 |
| P1 欢迎页 | `WelcomeView`、`RecentReposView` | `.welcome-*`、`.recent-list` | `.gv-drop-zone`（+`.is-drag-over`）、`.gv-recent-card` | 内容最大宽 760 居中；拖放区虚线描边，拖入时 `-gv-accent-soft`；失效路径徽章用警告色 |
| P2 加载进度 | `LoadingDialog` | `.step-pending/active/done` | `.gv-dialog` | 弹窗规则见第 4.4 节；保留“取消”次级按钮 |
| P3 筛选栏 | `FilterBar` | `.filter-bar` | `.gv-filter-bar` | 卡片化，右侧匹配计数 |
| P3 时间线 | `TimelineView` | `.timeline-*` | `.gv-commit-cell` | 固定行高；左侧轨道与圆点；`+N/-M` 用领域色；单元格不挂阴影 |
| P3 摘要 | `CommitSummaryView` | `.summary-*` | `.gv-summary-card`、`.gv-change-overview` | 完整哈希可复制；概览条 `-gv-accent-soft`；底部主按钮“查看完整差异”、次按钮“编辑书签” |
| P5 详情 | `CommitDetailView` | `.commit-detail-split`、`.technical-details` | `.gv-breadcrumb`、`.gv-meta-strip` | “← 返回提交历史”；技术详情默认折叠 |
| P5 文件列表 | `ChangedFileCell` | `.changed-files-list` | `.gv-file-cell`、`.gv-file-badge`（+`.is-add/.is-mod/.is-del/.is-ren`） | 徽章 A 绿 / M 琥珀 / D 红 / R 蓝 |
| P5 差异 | `DiffPane`、`DiffLineCell` | `.diff-lines-list`（行底经局部变量 `-gv-row-bg`） | `.gv-diff-line`（+`.is-add/.is-del/.is-hunk`） | 行底只用 `-gv-add-bg`/`-gv-del-bg`/`-gv-info-bg`；双列行号 + 分隔线 + 等宽代码 |
| P4 统计 | `StatsView` | `.stats-*` | `.gv-kpi-card`、`.gv-chart-card` | 范围条显示 P3 当前筛选（见第 8 节）；折线 `-gv-accent`，堆叠条 `-gv-addition`/`-gv-deletion`；明细表数字列右对齐等宽 |
| P6 书签 | `BookmarksView` | `.bookmark-*`、`.bookmarks-toolbar` | `.gv-bookmark-card`（+`.is-invalidated`）、`.gv-tag-chip` | 失效书签：`-gv-warning-bg` 底 + `-gv-warning-border` 边 + “已失效 · 历史已重写”徽章，保留快照入口 |
| P7 书签编辑 | `BookmarkDialog` | `.bookmark-tag-remove` | `.gv-dialog` | 关联提交只读摘要卡 + 标签输入 + 笔记框；按钮右对齐“取消 / 保存书签” |
| P8 设置 | `SettingsDialog` | `.settings-scroll` | `.gv-dialog`、`.gv-settings-group` | 分组卡片 |
| P9 消息 | `MessageDialog`、`StepDetails` | `.message-dialog` | `.gv-dialog`、`.gv-message-icon`（+`.is-info/.is-warning/.is-error`） | 原因 + 下一步操作；技术详情默认折叠 |
| P10 保存方案 | `SavePresetDialog` | `.preset-summary-box` | `.gv-dialog` | 条件只读回显胶囊 |
| 通用按钮 | — | — | `.gv-btn-primary`、`.gv-btn-secondary` | 主按钮 `-gv-accent` 底 `-gv-on-accent` 字；次按钮 `secondary-container` |

---

## 7. 响应式断点

在现有 `MainWindow`（默认 1280×800，最小 960×640）与 `WorkspaceView` 结构内实现，通过监听宽度切换根节点样式类 `.gv-compact`：

| 模式 | 宽度 | 行为 |
| :--- | :--- | :--- |
| 宽屏 | `≥ 1200px` | P3 时间线 / 摘要左右分栏约 60% / 40%；P4 图表 2 列；KPI 4 列；导航完整文字 |
| 紧凑 | `960px ≤ 宽 < 1200px` | P3 摘要移到下方上下排列；P4 图表单列、KPI 2×2；工具栏“只读浏览”文字收为图标 + Tooltip |

切换断点只改布局容器的方向 / 列数与样式类，不重建列表，不丢失 P3 滚动位置与选中项。

---

## 8. 明确不做

1. **P4 不做固定的“近 30 天 / 近 90 天 / 全部历史”三档按钮**：P4 范围条继续显示并跟随 P3 当前筛选条件（§1.2 统计口径透明），粒度仍按跨度自动切换日 / 周 / 月。
2. 不新增任何写 Git 操作入口；不破坏 `ui -> service -> persistence` 单向依赖。
3. 不做 CSS 过渡动画、弹簧动效、形状平滑变形（JavaFX CSS 不支持，见第 1 节）。
4. 本文不新增 `settings.json` 字段；若主题切换（#66）需要持久化，在该 ticket 里同步改 `system-design.md` §3.4.2。
5. 不引入外部 Maven 依赖。
