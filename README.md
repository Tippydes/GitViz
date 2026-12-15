# GitViz · Git 提交历史可视化与仓库分析工具

帮助 Git 初学者看懂本地仓库的提交历史：提交列表与时间线、贡献统计图表、提交差异。第 9 组 PBL 课程项目，Java + JavaFX + Maven。程序**只读取**仓库，不会修改仓库内容；所有用户数据只写入当前用户主目录下的 `~/.gitviz`。

![提交历史页](docs/screenshots/p3-history.png)

## 功能

- **打开仓库（P1 / P2 / P9）**：输入路径、从系统选择文件夹或把仓库文件夹拖入窗口；统一校验路径与 Git 环境后进入工作区。加载超过 300 毫秒时显示 P2 步骤进度（校验路径、定位根目录、检查缓存、读取提交、写入缓存），随时可取消或按 `Esc`。无效路径、非 Git 目录、Git 命令失败等情况用中文提示说明原因和下一步操作，原始输出放在默认折叠的“技术详情”中。
- **最近仓库列表**：重启后保留；支持右键置顶 / 取消置顶、重命名、重新定位（用根提交哈希确认是不是同一个仓库）以及从列表移除（保留书签与方案并归档，或一并删除书签、方案、记录与缓存）。失效记录灰显并提示。
- **提交历史与筛选（P3）**：列表与时间线两种视图；按作者、时间范围（近 7/30/90 天或自定义）、关键词与是否包含合并提交筛选，支持以 4 位以上十六进制匹配提交哈希前缀；上方摘要区显示当前筛选结果统计。常用条件可命名保存为**筛选方案**（同名覆盖、上限 20 个），一键应用或设为仓库默认方案，打开仓库时自动应用；相对时间范围在每次应用时按当天重新计算。
- **分析缓存**：首次打开把提交元数据与文件变更写入 `~/.gitviz/cache/{repoId}/` 下的 CSV，再次打开直接命中；HEAD 前进时只读取新增提交并增量更新，历史被 amend / reset 改写时自动转全量构建，缓存损坏时重建并在状态栏说明。设置中可以关闭缓存或清理缓存，缓存可随时删除，Git 仓库始终是唯一数据来源。
- **贡献统计（P4）**：作者提交次数柱状图、时间分布折线图、增删行堆叠条与作者明细表；单击作者柱下钻回 P3 只看该作者，支持切换时间粒度，并显示当前统计范围与“统计只描述历史、不代表个人工作质量”的说明。与 P3 共享同一份筛选条件。
- **提交详情与差异（P5）**：左侧为本次提交的文件清单（含重命名、二进制标记与增删行数），右侧按需调用 `git show` 显示文本差异；支持调整上下文行数、忽略空白、大差异折叠阈值、上一条 / 下一条（`Alt+↑/↓`）与 `Esc` 返回列表（保持滚动位置与选中项）。
- **书签与笔记（P6 / P7）**：任意提交可按 `Ctrl+D` 添加或编辑书签，写标签与笔记（最多 2000 字）；P6 集中展示本仓库书签，可同时搜索笔记与提交说明、按标签筛选、按最近更新 / 提交时间 / 创建时间排序。组员 rebase 或 reset 改写历史后，对应书签标为“已失效”并继续用创建时的快照显示标题、作者与时间，由用户决定保留或删除。
- **设置（P8，`Ctrl+,`）**：常规（浅色 / 深色 / 跟随系统主题，M3 标准 / 高表现力视觉风格，钴蓝 / 青松 / 紫罗兰 / 琥珀四套色板，界面字号 12–20，时间格式与时区，最近仓库数上限）、Git 环境（可执行文件与版本检测）、差异显示（差异字号、上下文行数、忽略空白、大差异阈值）、缓存与数据（缓存占用统计、一键清理、打开数据目录）。外观改动在对话框内即时预览，取消 / 关闭 / `Esc` 还原。
- **数据安全**：所有用户数据以 UTF-8 JSON 原子写入（同目录 `.tmp` → 复制 `.bak` → 原子移动），文件损坏时自动隔离并从 `.bak` 恢复；低版本文件先备份再迁移，高版本文件只读展示并持续提示；数据目录不可写时进入只读模式；单实例文件锁防止同时运行两个窗口互相覆盖。

### 功能截图

截图来自 Windows 上中文路径、中文提交说明的演示仓库（`docs/screenshots/`）。

| 欢迎页（P1） | 贡献统计（P4） |
| --- | --- |
| ![欢迎页](docs/screenshots/p1-welcome.png) | ![贡献统计](docs/screenshots/p4-stats.png) |
| **提交详情与差异（P5）** | **书签笔记（P6）** |
| ![提交详情](docs/screenshots/p5-diff.png) | ![书签笔记](docs/screenshots/p6-bookmarks.png) |
| **筛选生效（P3）** | **最近仓库列表（P1）** |
| ![筛选生效](docs/screenshots/p3-filtered.png) | ![最近仓库列表](docs/screenshots/p1-welcome-recent.png) |
| **设置（P8）** | **错误提示（P9）** |
| ![设置](docs/screenshots/p8-settings.png) | ![错误提示](docs/screenshots/p9-error.png) |

## 运行要求

| 依赖 | 版本 | 说明 |
| --- | --- | --- |
| JDK | 17 或更高 | 在 JDK 17 和 21 上验证过；运行自动化测试建议使用 JDK 17 |
| Git | 2.31 或更高 | 程序通过命令行调用 git，命令行里 `git --version` 能看到版本号即可 |
| JavaFX | 22.0.2 | 由 Maven 自动下载，不需要单独安装；选择理由见 [ADR 0001](docs/adr/0001-javafx-22-on-jdk-17.md) |
| Maven | 3.9.16 | 由 Maven Wrapper 自动下载，不需要单独安装 |

## 构建、运行与测试

Windows（PowerShell 或 cmd）：

```
.\mvnw.cmd javafx:run
.\mvnw.cmd test
```

macOS、Linux 或 Git Bash：

```
./mvnw javafx:run
./mvnw test
```

- `javafx:run` 启动程序，`test` 运行全部自动化测试（80 个测试类、637 个用例）。
- 第一次运行会下载 Maven 和依赖，需要联网，可能要几分钟。
- 在 IDE 里直接运行时，入口类选 `edu.pbl.gitviz.Launcher`。
- 测试覆盖范围、系统设计文档 §3.8 逐条对应关系、需手工检查的项目见 [测试说明](docs/testing.md)；大仓库性能实测与四场景验收走查记录见 [交付验收报告](docs/delivery/acceptance-report.md)。

## 数据目录 `~/.gitviz`

程序通过 `System.getProperty("user.home")` 定位数据目录，首次启动自动创建；在 Windows 上通常是 `C:\Users\<用户名>\.gitviz`。**被分析的仓库目录与程序安装目录不会被写入任何文件**。目录内容如下：

| 路径（相对于 `~/.gitviz`） | 内容 | 能否删除 / 删除影响 |
| --- | --- | --- |
| `settings.json` | 应用设置与窗口状态 | 可以删除（下次启动按默认值）；会丢失主题、字号、时间格式、窗口位置等个人设置 |
| `repositories.json` | 最近仓库记录（含已归档记录，以及置顶、显示名、默认方案引用、上次子页） | 不建议删除；删除后最近列表清空，书签与方案失去关联（仍留在磁盘但不显示），需重新打开仓库 |
| `filter_presets.json` | 所有仓库的筛选方案 | 不要删除：用户命名保存的数据无法从仓库恢复 |
| `bookmarks.json` | 所有仓库的书签、标签与笔记 | 不要删除：用户写下的笔记无法从仓库恢复，是最重要的数据 |
| `*.json.bak` | 对应 JSON 文件的上一个版本，每次写入前生成 | 确认主文件正常后可删；删除只会失去损坏时的自动回退 |
| `settings.json.v1.bak` | 设置文件从旧版本格式迁移前的备份（迁移时生成） | 确认设置正常后可删 |
| `*.json.corrupt-<时间戳>` | 解析失败后被隔离的原文件，供手工找回内容，程序不再读取 | 确认无需找回后可删或移走 |
| `*.tmp` | 原子写入过程中的临时文件，正常情况下很快消失 | 可以删除；启动时会自动清理残留 |
| `app.lock` | 单实例锁文件（内容为空） | 程序运行时不要删除；正常退出后自动释放，关闭状态下删掉无影响 |
| `cache/{repoId}/meta.json`、`commits.csv`、`file_changes.csv` | 该仓库的分析缓存（元信息、提交元数据、文件变更；CSV 带 UTF-8 BOM，可直接用 Excel 打开） | **可以随时整体删除**；缓存可完全由 Git 仓库重新生成，也可在 P8 设置中一键清理缓存 |
| `logs/gitviz-yyyy-MM-dd.log` | 运行日志，按天一个文件，自动保留 7 天 | 可以删除；不影响任何数据 |

> 想彻底重新开始：关闭程序后删除整个 `~/.gitviz` 即可，不会影响任何被分析的 Git 仓库。只想释放磁盘空间：删除 `cache/` 与 `logs/` 即可。

## 代码结构

```
src/main/java/edu/pbl/gitviz/
├── common/       与层无关的小工具（Platform：运行平台判断）
├── model/        不可变值对象（CommitRecord、FileChange、HeadInfo、RepositoryRecord、CommitBookmark、
│                 BookmarkRules、FilterPreset、FilterPresetRules、RangeType、AppSettings、WindowState、
│                 Theme、StyleMode、ThemePalette、DateTimeFormats 等）
├── service/      服务层（RepositoryLoader、RepositorySession、RepositoryRegistry、RepositoryRemovalService、
│                 PersistenceService、SettingsService、BookmarkService、FilterPresetService、StatsService、
│                 DiffService、TimeDisplay、RecentRepos；筛选用的 FilterState、FilterSnapshot、FilterCriteria、
│                 CommitFilter、Authors、DateRange；书签的 BookmarkEntry、BookmarkQuery；Git 服务组织）
│   └── git/      只读调用 git：GitCommand 白名单、GitRunner 进程管理、GitLogParser、GitDiffParser、GitService
├── persistence/  持久化层（DataDirectory、AtomicFileWriter、PersistenceExecutor、PersistenceRuntime、AppLog、
│                 SingleInstanceLock、JsonDocumentLoader、RepositoryStore、AnalysisCache、CacheMeta、
│                 BookmarkStore、FilterPresetStore、SettingsStore）
└── ui/           界面层（MainWindow、WelcomeView = P1、RecentReposView = 最近仓库与右键菜单、WorkspaceView、
                  HistoryView = P3、FilterBar、TimelineView、PresetDropdownState、StatsView = P4、
                  CommitDetailView / DiffPane = P5、BookmarksView = P6、BookmarkDialog = P7、SettingsDialog = P8、
                  SavePresetDialog = P10、SavePresetState、LoadingDialog = P2、MessageDialog = P9、
                  Appearance 主题与字号、gitviz.css）
src/test/java/edu/pbl/gitviz/
├── testutil/     临时目录里的测试仓库（TestRepo）与数据目录（TestDataDirectory）
└── delivery/     交付验证用的界面截图与走查脚本（不属于 JUnit 测试）
```

界面层只依赖服务层（例如仓库记录一律经 `RepositoryRegistry` 读写，界面不碰持久化层的类），服务层不接触界面对象；持久化层是纯 Java，只被服务层调用。三层都能脱离界面单独测试。

## 文档

- [测试说明](docs/testing.md)：自动化测试覆盖、§3.8 逐条对应、运行方式与手工检查清单
- [交付验收报告](docs/delivery/acceptance-report.md)：验收标准逐条结果、四场景走查、中文路径走查与大仓库实测
- [系统设计文档](docs/design/system-design.md)：页面原型、页面跳转、数据持久化设计、实测结果
- [前端视觉规格](docs/design/ui-design-spec.md)：令牌、配色、组件样式类与响应式断点
- [开题文档](docs/design/proposal.md)：项目目标、需求范围、验收标准
- [AGENTS.md](AGENTS.md)：开发约定（同时供 coding agent 阅读）
