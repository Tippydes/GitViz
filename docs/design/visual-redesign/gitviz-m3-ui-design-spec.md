# GitViz UI 设计规范与 Material Design 3（含 M3 Expressive）令牌手册

> **适用仓库**：`Tippydes/GitViz`（Java 17+ / JavaFX 22.0.2 / Maven Wrapper）\
> **目标读者**：AI 编程助手（Claude Code / Codex / Cursor / Gemini）与项目维护者\
> **设计基线**：基于 `gitviz_ui_design.svg` 视觉定稿，完整兼容现有 `AGENTS.md` 与 `docs/design/system-design.md`\
> **建议落盘路径**：`docs/design/ui-design-spec.md`

---

## 1. AI 开发硬性架构约束（Non-Negotiable Guardrails）

在执行任何 UI 改造或样式重构前，AI 开发代理必须严格遵守以下不可违背的仓库边界：

| 约束维度 | 硬性要求 | 禁止行为（Anti-Patterns） |
| :--- | :--- | :--- |
| **三层单向架构** | 严格维持 `ui -> service -> persistence` 单向依赖；HCT 配色计算与主题配置属于 `ui` 或无界面依赖的纯 Java 工具类 | 禁止 `service` 层引入 `javafx.scene.Node`；禁止 `ui` 层直接读写 `~/.gitviz` 文件 |
| **只读 Git 原则** | GitViz 为纯只读可视化学习工具，仅展示由 `GitService -> GitRunner` 白名单获取的数据 | 禁止在任何工具栏、右键菜单或详情页添加 `commit` / `push` / `checkout` / `rebase` 等写操作入口 |
| **纯 Java + CSS 构建** | 维持现有纯 Java 节点构建方式与 `src/main/resources/edu/pbl/gitviz/ui/gitviz.css` 样式驱动 | 禁止引入 FXML、SceneBuilder 模板或破坏 `MainWindow` / `WorkspaceView` 现有类继承关系 |
| **窗口与页面拓扑** | 保持单窗口 `MainWindow`（默认 `1280×800`，最小 `960×640`，根为 `StackPane`）与 `WorkspaceView extends BorderPane`，保持 P1–P10 页面职责不变 | 禁止拆分多窗口、更改左侧 3 页签结构（P3/P4/P6）或破坏 P5 原地替换 P3 并保留滚动位置的行为 |
| **样式令牌单一事实源** | 所有颜色、圆角、字号、间距必须通过根节点 CSS Lookup 变量（`-md-sys-*` 与 `-gv-*`）引用 | 禁止在 Java 代码中硬编码 `#HEX` 颜色值（如 `setStyle("-fx-text-fill: #333;")`） |
| **线程安全与性能** | 虚拟化列表（`TimelineView`、`DiffPane`）行高与渲染保持轻量；动态主题切换仅更新根节点 style 属性，不重建场景图 | 禁止在 `ListCell.updateItem` 中绑定复杂阴影或每帧触发 HCT 重算 |
| **本地持久化** | 主题偏好（明暗模式、风格模式 `STANDARD`/`EXPRESSIVE`、种子色、对比度、字号）随设置写入 `~/.gitviz` JSON，经由 `PersistenceExecutor` 原子写入 | 禁止引入 SQLite/H2 或在仓库目录写入任何文件 |

---

## 2. 基于 HCT 的动态配色引擎规范（HCT Dynamic Color）

GitViz 采用 Google Material Design 3 的 **HCT（Hue 色相、Chroma 彩度、Tone 明度）** 感知均匀色彩空间生成全套主题色板，确保无论用户选择何种品牌/种子色，文本与容器之间始终满足 WCAG 无障碍对比度要求。

### 2.1 HCT 参数定义与 5 大色阶调色板

* **Hue（H, `0°–360°`）**：决定色相（如 GitViz 默认钴蓝 `#2563EB` 对应 `H ≈ 258°`）。
* **Chroma（C, `0–150+`）**：决定鲜艳度；中性色（Neutral）采用低彩度以保证代码阅读时的视觉平静。
* **Tone（T, `0–100`）**：感知亮度（`0` 为纯黑，`100` 为纯白）。**核心对比度定律**：
  * `|Tone_A - Tone_B| >= 40` → 对比度 `>= 3.0:1`（满足 WCAG AA 大文本与 UI 图形组件）。
  * `|Tone_A - Tone_B| >= 50` → 对比度 `>= 4.5:1`（满足 WCAG AA 正文文本）。
  * `|Tone_A - Tone_B| >= 70` → 对比度 `>= 7.0:1`（满足 WCAG AAA 高对比度）。

从任意一个 **Seed Color（种子色）** 出发，配色引擎派生以下调色板（Tonal Palettes）：

| 调色板名称 | M3 Standard（`TonalSpot`）派生规则 | M3 Expressive（`Expressive`）派生规则 | 主要用途 |
| :--- | :--- | :--- | :--- |
| **Primary** | `H = seed.H`，`C = max(36, seed.C)` | `H = seed.H + 240°`（或锁定品牌主色 `seed.H` 并将 `C` 提升至 `>= 48`） | 主按钮、选中态指示条、焦点框、链接 |
| **Secondary** | `H = seed.H`，`C = 16` | `H = rotateHue(seed.H, +45°)`，`C = 24` | 导航选中容器、次级筛选胶囊、辅助图标 |
| **Tertiary** | `H = seed.H + 60°`，`C = 24` | `H = rotateHue(seed.H, +120°)`，`C = 32` | 书签高亮、特殊标签、引导提示徽章 |
| **Neutral** | `H = seed.H`，`C = 4` | `H = seed.H + 15°`，`C = 8`（更具温度的微染色中性面） | 页面底色、`surface-container` 5 级容器、正文 |
| **Neutral Variant** | `H = seed.H`，`C = 8` | `H = seed.H + 15°`，`C = 12` | 边框（`outline`）、次要文字（`on-surface-variant`） |
| **Error** | 固定 `H = 25°`，`C = 84` | 固定 `H = 25°`，`C = 84` | 错误弹窗、表单校验、严重故障提示 |

> **GitViz 风格实现说明**：为避免初学者切换种子色后产生“主色完全跑偏”的困惑，GitViz 的 **Expressive 模式**默认保持 `Primary` 锚定在用户所选种子色相（`C >= 48` 高活力），而对 `Secondary`、`Tertiary` 与 `Neutral` 应用 M3 Expressive 的跨色相旋转与高彩度微染色，并配合更具表现力的形状（Shape）与弹簧动效（Motion）。

### 2.2 GitViz 领域语义色的 HCT 调和（Color Harmonization）

Git 可视化中的 **新增（绿）**、**删除（红）**、**警告/失效书签/分离头指针（琥珀黄）** 属于强语义色，不能随种子色变成完全不同的色相，但直接硬编码会导致与冷/暖种子色割裂。

* **调和算法**：对基础语义色执行 HCT 色相微调（最大旋转角度不超过 `15°`，朝向 `seed.H` 靠拢），同时严格锁定 Tone 值：
  * `Addition` 基础色 `#16A34A`（`H ≈ 145°`）→ 调和后派生 `addition`、`on-addition`、`addition-container`、`on-addition-container`
  * `Deletion` 基础色 `#DC2626`（`H ≈ 27°`）→ 调和后派生 `deletion`、`on-deletion`、`deletion-container`、`on-deletion-container`
  * `Warning` 基础色 `#D97706`（`H ≈ 65°`）→ 调和后派生 `warning`、`on-warning`、`warning-container`、`on-warning-container`

### 2.3 内置预设种子色（面向初学者开箱即用）

| 预设名称 | 种子色 Hex | 适用场景与气质 |
| :--- | :--- | :--- |
| **钴蓝工坊（默认）** | `#2563EB` | 对应 `gitviz_ui_design.svg` 主视觉，冷静清晰、专业开发工具感 |
| **青松代码** | `#0F766E` | 低视觉疲劳，适合长时间阅读大仓库 Diff |
| **紫罗兰探索** | `#6D28D9` | 强表现力，搭配 M3 Expressive 视觉识别度高 |
| **琥珀暖阳** | `#B45309` | 温暖护眼，适合夜间弱光环境与笔记复盘 |
| **自定义取色** | 用户输入 Hex | `SettingsDialog`（P8）内支持自定义种子色并实时预览 |

### 2.4 JavaFX 运行时实现方案（零外部重依赖）

1. **算法来源**：优先引入轻量纯 Java 依赖 `material-color-utilities`（若受 Maven 离线/课程依赖限制，可在 `edu.pbl.gitviz.ui.theme` 下实现约 250 行的精简 CAM16/HCT 转换与 TonalPalette 生成器，纯 JDK 17 数学计算，无外部依赖）。
2. **注入方式**：`Appearance` 根据 `(ThemeMode, StyleVariant, seedHex, ContrastLevel)` 生成完整 CSS 变量声明块，一次性写入 `MainWindow` 根 `StackPane` 的 `style` 属性：
   * 根节点同时挂载风格类：`.gv-light` / `.gv-dark`、`.gv-m3-standard` / `.gv-m3-expressive`、`.gv-font-compact` / `.gv-font-normal` / `.gv-font-large`。
   * 所有组件样式在 `gitviz.css` 中仅引用变量，实现 `< 5ms` 零闪烁动态换肤。

---

## 3. Material Design 3 与 M3 Expressive 完整令牌体系

### 3.1 颜色角色令牌（Color Role Tokens）与旧变量兼容映射

下表定义了完整的 M3 颜色角色、HCT Tone 映射规则、默认钴蓝种子色（`#2563EB`）计算值，以及与现有 `gitviz.css` 中 `-gv-*` 变量的兼容映射。

#### A. 核心强调色与错误色（Accent & Error Roles）

| JavaFX CSS 令牌 | 旧 `-gv-*` 兼容别名 | Light Tone | Dark Tone | 默认浅色 Hex | 默认深色 Hex | 典型使用场景 |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| `-md-sys-color-primary` | `-gv-accent` | T40 | T80 | `#2563EB` | `#93C5FD` | 主按钮填充（查看完整差异、打开仓库）、选中时间线节点 |
| `-md-sys-color-on-primary` | `-gv-on-accent` | T100 | T20 | `#FFFFFF` | `#0F295C` | 主按钮上的文字与图标 |
| `-md-sys-color-primary-container` | `-gv-accent-soft` | T90 | T30 | `#DBEAFE` | `#1E3A8A` | 左侧激活导航胶囊、选中的提交行底色、筛选方案高亮 |
| `-md-sys-color-on-primary-container` | `-gv-on-accent-soft` | T10 | T90 | `#1E3A8A` | `#DBEAFE` | 上述容器内的主文字与图标 |
| `-md-sys-color-secondary` | `-gv-secondary` | T40 | T80 | `#475569` | `#CBD5E1` | 次级图标、非激活操作强调 |
| `-md-sys-color-on-secondary` | — | T100 | T20 | `#FFFFFF` | `#1E293B` | Secondary 填充上的前景 |
| `-md-sys-color-secondary-container` | `-gv-chip-bg` | T90 | T30 | `#E2E8F0` | `#263449` | 首页按钮、哈希胶囊、统计范围未选胶囊、次级按钮 |
| `-md-sys-color-on-secondary-container` | — | T10 | T90 | `#1E293B` | `#E2E8F0` | 次级容器内的文字与代码哈希 |
| `-md-sys-color-tertiary` | `-gv-tertiary` | T40 | T80 | `#6D28D9` | `#DDD6FE` | 贡献统计“活跃作者”KPI、书签标签点缀 |
| `-md-sys-color-on-tertiary` | — | T100 | T20 | `#FFFFFF` | `#3B0764` | Tertiary 填充上的前景 |
| `-md-sys-color-tertiary-container` | — | T90 | T30 | `#EDE9FE` | `#4C1D95` | 教学提示气泡、技术详情折叠触发区 |
| `-md-sys-color-on-tertiary-container` | — | T10 | T90 | `#3B0764` | `#EDE9FE` | Tertiary 容器内的文字 |
| `-md-sys-color-error` | `-gv-error` | T40 | T80 | `#DC2626` | `#FCA5A5` | 路径不存在报错、非法输入校验 |
| `-md-sys-color-on-error` | — | T100 | T20 | `#FFFFFF` | `#7F1D1D` | Error 填充上的文字 |
| `-md-sys-color-error-container` | — | T90 | T30 | `#FEE2E2` | `#7F1D1D` | 错误提示条背景 |
| `-md-sys-color-on-error-container` | — | T10 | T90 | `#7F1D1D` | `#FEE2E2` | 错误提示条文字 |

#### B. 表面层级与轮廓色（Surface Container Hierarchy & Outlines）

M3 使用 **5 级 Surface Container 色调阶梯** 表达视觉层级（替代传统重阴影），非常适合 JavaFX 桌面端的高性能渲染：

| JavaFX CSS 令牌 | 旧 `-gv-*` 兼容别名 | Light Tone | Dark Tone | 默认浅色 Hex | 默认深色 Hex | 典型使用场景 |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| `-md-sys-color-surface` | `-gv-surface` | T98 | T6 | `#F8FAFC` | `#0B1120` | 主内容区画布底色 |
| `-md-sys-color-surface-dim` | — | T87 | T6 | `#E2E8F0` | `#0B1120` | 沉降底色（如拖放区域默认底） |
| `-md-sys-color-surface-bright` | — | T98 | T24 | `#FFFFFF` | `#1E293B` | 最亮表面 |
| `-md-sys-color-surface-container-lowest` | `-gv-card` | T100 | T4 | `#FFFFFF` | `#0F172A` | 顶层内容卡片（Timeline、CommitSummary、KPI 卡片） |
| `-md-sys-color-surface-container-low` | `-gv-sidebar` | T96 | T10 | `#F1F5F9` | `#111827` | 左侧导航栏、顶部工具栏次级区、表头底色 |
| `-md-sys-color-surface-container` | `-gv-panel` | T94 | T12 | `#EEF2F6` | `#162032` | 输入框默认填充、元信息分组盒、代码变更文件项 |
| `-md-sys-color-surface-container-high` | — | T92 | T17 | `#E6ECF3` | `#1E293B` | 模态对话框（P2/P7–P10）、下拉弹出菜单 |
| `-md-sys-color-surface-container-highest` | — | T90 | T22 | `#DCE4EE` | `#263449` | 按钮悬浮态底色、滚动条滑块默认底 |
| `-md-sys-color-on-surface` | `-gv-text` | T10 | T90 | `#0F172A` | `#F1F5F9` | 主标题、提交说明正文、代码主文字 |
| `-md-sys-color-on-surface-variant` | `-gv-muted` | T30 | T80 | `#475569` | `#94A3B8` | 作者名、相对时间、行号、快捷键提示 |
| `-md-sys-color-outline` | `-gv-border-strong` | T50 | T60 | `#94A3B8` | `#475569` | 输入框边框、次级描边按钮边框 |
| `-md-sys-color-outline-variant` | `-gv-border` | T80 | T30 | `#E2E8F0` | `#263449` | 卡片细边框、分隔线、表格网格线 |
| `-md-sys-color-inverse-surface` | — | T20 | T90 | `#1E293B` | `#E2E8F0` | Tooltip 提示气泡、Snackbar 反馈条 |
| `-md-sys-color-inverse-on-surface` | — | T95 | T20 | `#F8FAFC` | `#0F172A` | Tooltip / Snackbar 文字 |
| `-md-sys-color-inverse-primary` | — | T80 | T40 | `#93C5FD` | `#2563EB` | Tooltip 内操作链接 |
| `-md-sys-color-scrim` | — | T0 (32%) | T0 (52%) | `rgba(15,23,42,0.32)` | `rgba(0,0,0,0.52)` | 模态弹窗（P2/P7–P10）背后的防误触遮罩层 |

#### C. GitViz 专属领域语义令牌（HCT 调和扩展）

| JavaFX CSS 令牌 | 默认浅色 Hex | 默认深色 Hex | 典型使用场景 |
| :--- | :---: | :---: | :--- |
| `-gv-addition` | `#16A34A` | `#4ADE80` | `+142` 数字、新增文件 `A` 标记、缓存命中绿点、新增折线/柱状图 |
| `-gv-addition-container` | `#DCFCE7` | `rgba(34,197,94,0.16)` | Diff `+` 行高亮底色、`HEAD` 正常分支胶囊底色 |
| `-gv-on-addition-container` | `#166534` | `#86EFAC` | Diff `+` 行代码文字、`HEAD` 胶囊文字 |
| `-gv-deletion` | `#DC2626` | `#F87171` | `-28` 数字、删除文件 `D` 标记、删除柱状图 |
| `-gv-deletion-container` | `#FEE2E2` | `rgba(248,113,113,0.16)` | Diff `-` 行高亮底色 |
| `-gv-on-deletion-container` | `#991B1B` | `#FCA5A5` | Diff `-` 行代码文字 |
| `-gv-warning` | `#D97706` | `#FBBF24` | 分离头指针提示、已失效书签边框与图标、书签星标 `★` |
| `-gv-warning-container` | `#FEF3C7` | `rgba(251,191,36,0.15)` | 失效书签卡片底色、路径失效仓库徽章、修改文件 `M` 徽章 |
| `-gv-on-warning-container` | `#92400E` | `#FDE68A` | 警告容器内文字 |
| `-gv-diff-hunk-container` | `#EFF6FF` | `#172554` | Diff `@@ -42,6 +42,9 @@` 区块头底色 |
| `-gv-diff-hunk-text` | `#1D4ED8` | `#93C5FD` | Diff 区块头文字 |

---

### 3.2 字体排版令牌（Typography Scale — M3 & M3 Expressive）

* **无衬线字体栈（UI 中文优先）**：`"PingFang SC", "Microsoft YaHei UI", "Microsoft YaHei", "Noto Sans CJK SC", "Segoe UI", sans-serif`
* **等宽字体栈（哈希 / 路径 / Diff 代码）**：`"JetBrains Mono", "Cascadia Code", "Consolas", "Noto Sans Mono CJK SC", monospace`
* **字号缩放倍率（由 `Appearance` 控制）**：紧凑 `0.92x` / 标准 `1.0x` / 舒适 `1.12x`。

| 令牌名称 | 标准 M3（字号 / 字重 / 行高） | M3 Expressive 强调变体（Emphasized） | GitViz 页面应用位置 |
| :--- | :--- | :--- | :--- |
| `headline-medium` | `24px` / `600` / `32px` | `26px` / `700` / `34px`（紧字距） | P1 欢迎页主标题 `欢迎使用 GitViz` |
| `headline-small` | `20px` / `600` / `28px` | `22px` / `700` / `28px` | P4 KPI 核心指标数值（`348`、`+12,480`） |
| `title-large` | `18px` / `600` / `26px` | `19px` / `700` / `26px` | P7–P10 模态弹窗标题、P5 提交主标题 |
| `title-medium` | `15px` / `600` / `22px` | `16px` / `700` / `22px` | P3 右侧提交摘要标题、P1 最近仓库标题 |
| `title-small` | `13.5px` / `600` / `20px` | `14px` / `700` / `20px` | P3 时间线提交标题、卡片头部栏标题 |
| `body-medium` | `13px` / `400` / `20px` | `13px` / `500` / `20px` | 书签笔记正文、设置说明、初学者引导文案 |
| `body-small` | `12px` / `400` / `18px` | `12px` / `500` / `18px` | 作者与时间元信息、底部状态栏统计 |
| `label-large` | `13px` / `600` / `18px` | `13.5px` / `700` / `18px` | 左侧导航项、主/次操作按钮文字 |
| `label-medium` | `11.5px` / `600` / `16px` | `12px` / `700` / `16px` | 分支胶囊、书签标签、文件状态 `M/A/D` |
| `code-medium` | `12px` / `400` / `20px` | `12px` / `500` / `20px`（等宽） | P5 `DiffPane` 代码行与行号 |
| `code-small` | `11px` / `600` / `16px` | `11px` / `600` / `16px`（等宽） | 短哈希 `8f3a21c`、增删统计 `+142 -28`、文件路径 |

---

### 3.3 形状令牌（Shape Scale & M3 Expressive Shape Morphing）

| 形状令牌 | 圆角值 | M3 Standard 用法 | M3 Expressive 差异化强化 |
| :--- | :---: | :--- | :--- |
| `-md-sys-shape-none` | `0px` | 顶部工具栏底边、状态栏 | 保持 `0px` |
| `-md-sys-shape-xs` | `4px` | 文件状态徽章（`M/A/D`）、代码行选区 | `6px` |
| `-md-sys-shape-sm` | `8px` | 输入框、下拉框、哈希胶囊、次级按钮 | `10px`（输入框与内部子项） |
| `-md-sys-shape-md` | `12px` | 内容卡片（Timeline、CommitSummary、书签卡） | `16px`（更柔和饱满的容器卡片） |
| `-md-sys-shape-lg` | `16px` | 拖放区域、大图表卡片 | `20px` |
| `-md-sys-shape-xl` | `24px` | 模态对话框（P2/P7–P10） | `28px` |
| `-md-sys-shape-full` | `9999px` | 导航激活胶囊、`HEAD` 状态条、筛选标签 | **所有主按钮、工具栏按钮、筛选胶囊均默认采用 `full` 胶囊形**，与方正代码区形成 M3 Expressive 强调的“形状对比（Contrasting Shapes）” |

#### M3 Expressive 交互形状变形（Shape Morphing）规范

仅在 `.gv-m3-expressive` 模式下启用（通过 CSS `:pressed` / `:selected` 伪类切换 `-fx-background-radius` 与 `-fx-border-radius`，零 Java 性能开销）：

1. **主操作按钮 / 工具栏按钮**：常态 `9999px`（全圆角胶囊） → `:pressed` 态收缩为 `12px`（方圆角），提供明确的触觉反馈。
2. **连接按钮组（Connected Button Group，用于 P4 统计范围切换 `近30天 | 近90天 | 全部历史`）**：
   * 未选中项：外侧角 `9999px`，内侧相邻角 `4px`。
   * 选中项：四角全部变形为 `9999px` 全胶囊并填充 `primary-container`。
3. **左侧导航项**：未选中 `12px` → 选中态变形为 `9999px` 全胶囊 + 左侧 `4px` 主色指示条。

---

### 3.4 动效与物理弹簧令牌（Motion & Physics Tokens）

M3 Expressive 将传统单一缓动曲线升级为 **两类弹簧物理系统（Spatial 空间弹簧 vs Effects 效果弹簧）**。在 JavaFX 22 中，通过自定义 `Interpolator` 封装阻尼弹簧方程，并在 `SettingsDialog`（P8）提供“减弱动态效果（Reduced Motion）”开关。

| 动效令牌 | 类别 | M3 Standard（时长 / 缓动） | M3 Expressive（弹簧物理参数） | 适用交互场景 |
| :--- | :---: | :--- | :--- | :--- |
| `motion-fast-spatial` | Spatial（允许轻微过冲） | `150ms` / `cubic-bezier(0.2, 0, 0, 1)` | 刚度 `1400` / 阻尼比 `0.9`（约 `180ms`） | 按钮点击缩放/圆角变形、导航胶囊切换、标签选中 |
| `motion-default-spatial` | Spatial | `300ms` / `cubic-bezier(0.2, 0, 0, 1)` | 刚度 `700` / 阻尼比 `0.9`（约 `300ms`） | P3 ⇄ P5 内容区原地切换、P1 ⇄ 工作区过渡、弹窗进出 |
| `motion-slow-spatial` | Spatial | `450ms` / `cubic-bezier(0.2, 0, 0, 1)` | 刚度 `300` / 阻尼比 `0.9`（约 `480ms`） | 响应式窄屏布局切换、P4 图表初次展开 |
| `motion-fast-effects` | Effects（临界阻尼，无过冲） | `100ms` / `ease-out` | 刚度 `3800` / 阻尼比 `1.0`（约 `120ms`） | Hover 状态层显隐、边框高亮、星标颜色切换 |
| `motion-default-effects` | Effects | `200ms` / `ease-out` | 刚度 `1600` / 阻尼比 `1.0`（约 `200ms`） | 主题切换淡入、P2 加载遮罩 `scrim` 淡入、技术详情折叠 |

> **虚拟化列表性能红线**：`TimelineView` 与 `DiffPane` 内部的 `ListCell` 在快速滚动时**禁止**触发 Spatial 动画，仅允许 `hover` 状态层的即时色值切换。

---

### 3.5 状态层（State Layers）、海拔（Elevation）与间距（Spacing）

* **状态层叠加规则（State Layers）**：
  * `Hover`：在容器底色上叠加 `8%` 透明度的前景色（`on-surface` 或 `primary`）。
  * `Focus`（键盘 Tab 导航）：`10%` 叠加 + `2px` `-md-sys-color-primary` 外发光焦点环（`-fx-effect: dropshadow(gaussian, -md-sys-color-primary, 4, 0.2, 0, 0)`）。
  * `Pressed`：`10%` 叠加（Expressive 模式下同步触发圆角收缩）。
  * `Disabled`：容器透明度 `12%`，文字/图标透明度 `38%`。
* **海拔体系（Elevation）**：
  * `Level 0`：主画布（`surface`），无阴影。
  * `Level 1`：页面内常规卡片（`surface-container-lowest` + `1px solid outline-variant`），浅色主题允许极轻阴影 `dropshadow(gaussian, rgba(15,23,42,0.05), 6, 0, 0, 2)`，深色主题**无阴影**（纯靠色调阶梯区分）。
  * `Level 3`：模态弹窗（P2/P7–P10）与下拉菜单（`surface-container-high` + `dropshadow(gaussian, rgba(0,0,0,0.18), 24, 0, 0, 8)`）。
* **间距网格（4px 基准）**：
  * `space-1`: `4px`（徽章内部、紧密图标间距）
  * `space-2`: `8px`（同行按钮间距、标签间距）
  * `space-3`: `12px`（卡片内次级区块间距）
  * `space-4`: `16px`（卡片内边距、面板间距）
  * `space-5`: `20px`（主工作区外边距、弹窗内边距）
  * `space-6`: `24px`（P1 欢迎页大区块间距）

---

## 4. 组件规范与 JavaFX CSS 类契约（Component Contract）

AI 开发时应为现有 JavaFX 控件挂载以下语义化样式类（Style Classes），避免在代码中写内联样式：

| 组件名称 | 对应 JavaFX 控件 / 类 | 约定 CSS 样式类 | 视觉与交互要点 |
| :--- | :--- | :--- | :--- |
| **顶部工具栏** | `WorkspaceView` Top `HBox` | `.gv-toolbar` | 高度 `54px`，底色 `surface-container-lowest`，底边 `1px outline-variant`；含首页按钮、仓库下拉、HEAD 胶囊、只读徽章、刷新/设置按钮 |
| **HEAD 状态胶囊** | `Label` / `HBox` | `.gv-head-pill` + `.is-detached` | 正常分支使用 `addition-container` + 绿点；分离头指针（Detached HEAD）切换 `.is-detached` 使用 `warning-container` + 初学者悬浮解释 Tooltip |
| **左侧导航栏** | `WorkspaceView` Left `VBox` | `.gv-nav-rail` / `.gv-nav-item` | 宽 `200px`，底色 `surface-container-low`；激活项使用 `primary-container` 填充 + 左侧 `4px` `primary` 竖条 + 快捷键右对齐提示（`Ctrl+1/2/3`） |
| **筛选工具条** | `FilterBar` | `.gv-filter-bar` | 卡片化容器（高 `56px`），内含搜索框、作者/时间/筛选方案下拉、保存方案按钮、重置按钮与右侧匹配计数 |
| **提交时间线单元** | `TimelineView` `ListCell` | `.gv-commit-cell` | 固定行高 `74px`（启用 `setFixedCellSize` 保障万级提交流畅度）；左侧纵向时间线轨道与圆点，主行放提交标题，副行放分支/标签胶囊、等宽短哈希、作者与相对时间，右侧放 `+N/-M` 统计胶囊与书签星标 |
| **提交摘要面板** | `CommitSummaryView` | `.gv-summary-card` | 展示完整标题、可一键复制的完整哈希、作者/时间/父提交、初学者友好变更概览条（`primary-container` 浅底）、变更文件列表，底部固定主按钮 `查看完整差异` 与次按钮 `编辑书签` |
| **变更文件单元** | `ChangedFileCell` | `.gv-file-cell` | 左侧 `20×20px` 等宽状态徽章（`A` 绿 / `M` 琥珀 / `D` 红 / `R` 蓝），中间等宽路径（超长中间省略），右侧增删行数 |
| **差异代码行** | `DiffPane` / `DiffLineCell` | `.gv-diff-line` + `.is-add` / `.is-del` / `.is-hunk` | 固定行高 `24px`；双列右对齐行号（旧行号/新行号）+ `1px` 分隔线 + 等宽代码；背景色严格使用 `-gv-addition-container` / `-gv-deletion-container` / `-gv-diff-hunk-container` |
| **连接按钮组** | `StatsView` 范围切换 `HBox` | `.gv-btn-group` / `.gv-btn-group-item` | M3 Expressive 风格分段切换控件，用于 `近 30 天 / 近 90 天 / 全部历史` |
| **书签卡片** | `BookmarksView` `ListCell` | `.gv-bookmark-card` + `.is-invalidated` | 正常书签为 `surface-container-lowest`；历史被 `rebase`/`reset` 重写后自动挂载 `.is-invalidated`，切换为 `warning-container` 浅底 + `warning` 边框 + `已失效 · 历史已重写` 徽章，保留快照查看入口 |
| **模态弹窗** | `LoadingDialog` / P7–P10 | `.gv-dialog` | 圆角 `24px`（Expressive `28px`），底色 `surface-container-high`，遮罩层 `scrim`；P2 加载进度条在 Expressive 模式下支持波浪/圆角加粗轨道样式 |
| **底部状态栏** | `WorkspaceView` Bottom `HBox` | `.gv-status-bar` | 高度 `32px`，左：提交总数与筛选数；中：缓存状态圆点（命中缓存绿 / 全量构建蓝 / 重建琥珀）；右：全局快捷键提示 |

---

## 5. P1–P10 页面级规范与响应式布局

| 页面 | 实现类 | 布局与视觉落地要点 |
| :--- | :--- | :--- |
| **P1 欢迎页** | `WelcomeView`、`RecentReposView` | 居中最大宽度 `760px`；顶部极简标题栏（仅含设置入口）；品牌几何 Logo + 初学者定位副标题；虚线描边拖放区（拖入时高亮 `primary-container`）+ 路径输入框 + 选择目录/打开仓库按钮；下方最近打开列表（置顶星标、根哈希胶囊、路径失效时显示琥珀色“可重定位”徽章） |
| **P2 加载进度** | `LoadingDialog` | 延迟 `300ms` 弹出防闪烁；展示当前加载阶段（如“正在读取提交元数据 / 正在构建 CSV 缓存”）、进度指示器与明确的“取消”次级按钮 |
| **P3 提交历史** | `HistoryView` | 上部 `FilterBar`（通栏）+ 下部 `SplitPane`（左 `TimelineView` 占 `60%`，右 `CommitSummaryView` 占 `40%`） |
| **P4 贡献统计** | `StatsView` | 顶部范围筛选栏（含缓存聚合提示）→ 4 列 KPI 概览卡片 → 2 列图表网格（折线图使用 `primary` 曲线+渐变面积填充；堆叠条形图使用 `addition` / `deletion`）→ 底部作者明细 `TableView`（数字列等宽右对齐） |
| **P5 提交详情与差异** | `CommitDetailView` | 原地替换 P3；顶部面包屑 `← 返回提交历史` + 标题 + 折叠按钮 `技术详情 ▸`（展开显示原始 Git 输出，面向进阶学习者）；次行紧凑元信息条；下部左 `ChangedFileCell`（宽 `260px`）+ 右 `DiffPane`（含自动换行开关） |
| **P6 书签笔记** | `BookmarksView` | 顶部搜索框 + 排序下拉 + 标签筛选胶囊行 + “仅看有效书签”开关；下方卡片流展示书签、笔记预览、标签、跳转提交/查看快照/编辑笔记按钮 |
| **P7 书签编辑** | `BookmarkDialog` | 模态表单：关联提交只读摘要卡 + 标签胶囊输入区 + 多行笔记编辑框 + 底部右对齐“取消 / 保存书签”按钮 |
| **P8 设置** | `SettingsDialog`、`Appearance` | 左侧或顶部轻量分组：**外观与主题**（浅色/深色/跟随系统、**风格模式：Material 3 标准 / M3 Expressive**、**HCT 种子色预设与自定义**、**对比度：标准/中/高**、字号与减弱动效）、**差异显示**、**Git 环境**、**缓存管理** |
| **P9 消息提示** | `MessageDialog` | 语义化图标（信息/警告/错误）+ 初学者友好大白话说明 + 可折叠 `StepDetails` 排查步骤 |
| **P10 保存筛选方案** | `SavePresetDialog` | 方案名称输入框 + 当前筛选条件只读回显胶囊 + “设为当前仓库默认方案”复选框（说明相对时间每日重算） |

### 响应式断点契约（不改动现有 `WorkspaceView` 机制）

* **宽屏模式（窗口宽度 `>= 1200px`，默认 `1280×800`）**：P3 采用左右双栏（`60% / 40%`），P4 图表采用 2 列网格，左侧导航栏保持 `200px` 完整文字标签。
* **紧凑模式（`960px <= 宽度 < 1200px`）**：P3 右侧 `CommitSummaryView` 自动切换至底部上下排列；P4 图表网格自动切换为单列堆叠；KPI 卡片切换为 `2×2` 网格；工具栏隐藏次要辅助标签（如“只读浏览模式”文字收缩为图标+Tooltip）以防溢出。

---

## 6. AI 编程实施蓝图与验收清单（AI Implementation Playbook）

建议 AI 开发代理按以下 **4 个独立可验证的 PR / 阶段** 渐进落地，每次变更均保持编译与测试通过：

### 阶段一：HCT 配色引擎与令牌基础设施（无破坏性）

1. 在 `edu.pbl.gitviz.ui.theme` 新增不可变模型 `ThemeConfig`（`ThemeMode`、`StyleVariant`、`seedColorHex`、`ContrastLevel`、`FontScale`、`reducedMotion`）与 `HctColorSchemeGenerator`。
2. 编写纯 Java 单元测试 `HctColorSchemeGeneratorTest`，校验：
   * 任意种子色生成的 `on-primary / primary`、`on-surface / surface`、`on-primary-container / primary-container` 在浅色与深色下均满足 `WCAG >= 4.5:1`（高对比度模式 `>= 7.0:1`）。
   * 语义色 `addition` / `deletion` / `warning` 调和后色相偏移 `<= 15°`。
3. 扩展 `Appearance` 类，将生成的 `-md-sys-color-*` 与 `-gv-*` 变量同步注入 `MainWindow` 根节点，并持久化到 `~/.gitviz` 设置文件。

### 阶段二：`gitviz.css` 令牌化重构（视觉零回归）

1. 在 `gitviz.css` 顶部建立 `.root` 默认回退令牌块（保证脱离运行时注入也能正常渲染）。
2. 将全文件所有硬编码颜色替换为 `-md-sys-color-*` 或 `-gv-*` 引用；按 `.gv-m3-standard` 与 `.gv-m3-expressive` 两个模式类分别定义圆角与按钮变形规则。
3. 引入状态层交互（`:hover` / `:focused` / `:pressed` / `:selected`）与深浅双主题表面海拔规则。

### 阶段三：页面组件样式类对齐与 P8 设置页升级

1. 依次为 `WorkspaceView`、`WelcomeView`、`HistoryView`、`CommitDetailView`、`StatsView`、`BookmarksView` 及 P2/P7–P10 弹窗补齐第 4 节约定的 CSS 样式类。
2. 在 `SettingsDialog`（P8）中新增 **风格模式（M3 标准 / M3 Expressive）**、**HCT 种子色选择器**、**对比度等级** 与 **减弱动效** 控件，支持切换即时生效无需重启。

### 阶段四：自动化验收与文档同步

* \[ \] 运行 `./mvnw test`（或 Windows `mvnw.cmd test`）全部通过，含 HCT 对比度与样式表加载测试。
* \[ \] 在 `1280×800` 与 `960×640` 两个分辨率下分别核验 P1、P3、P4、P5、P6 在 **浅色 Standard**、**浅色 Expressive**、**深色 Standard**、**深色 Expressive** 四种组合下无文字截断、无边框重叠。
* \[ \] 核查全局 `src/main/java/edu/pbl/gitviz/ui/`：无硬编码 `#HEX` 颜色、无直接文件 I/O、无新增写 Git 命令。
* \[ \] 同步更新 `docs/design/system-design.md`（若 P8 设置项新增持久化字段）并保持与 `AGENTS.md` 约束一致。