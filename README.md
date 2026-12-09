# GitViz · Git 提交历史可视化与仓库分析工具

帮助 Git 初学者看懂本地仓库的提交历史：提交列表与时间线、贡献统计图表、提交差异。第 9 组 PBL 课程项目，Java + JavaFX + Maven。程序只读取仓库，不会修改仓库内容。

> 开发中。目前可以输入仓库路径或从"最近打开的仓库"列表打开仓库，读取全部提交并在提交历史页按作者、时间与关键词筛选；常用的筛选条件可以命名保存为筛选方案（`~/.gitviz/filter_presets.json`）并在 P3 一键应用或设为仓库默认方案，打开非空仓库时自动应用默认方案，相对时间范围在每次应用时按当天重新计算。提交元数据在首次打开时写入 `~/.gitviz/cache/{repoId}/` 下的 CSV 缓存，再次打开同一仓库直接读缓存，状态栏显示这次是全量构建、缓存命中还是"缓存损坏，已重新构建"。打开过的仓库记录保存在 `~/.gitviz/repositories.json`，重启后仍可双击打开，工作区工具栏的仓库下拉框也能直接切换。最近列表支持右键置顶 / 取消置顶、重命名和重新定位：仓库文件夹被移动后，失效记录会灰显并提示，重新定位到新位置时用根提交哈希确认是不是同一个仓库。可以为任意提交加书签、写标签与笔记（Ctrl+D），书签与笔记保存在 `~/.gitviz/bookmarks.json`；左侧"书签笔记"页集中展示本仓库的全部书签，可同时搜索笔记与提交说明、按标签筛选、按最近更新 / 提交时间 / 创建时间排序。组员用 rebase 或 reset 改写历史后，对应书签不会丢失，而是标为"已失效"并继续用创建时的快照显示标题、作者和时间，由用户决定保留还是删除。缓存可以随时删除（`~/.gitviz/cache/`），Git 仓库始终是唯一的数据来源。进度见 [Issues](https://github.com/Tippydes/GitViz/issues)。

![提交历史页](docs/screenshots/p3-history.png)

## 运行要求

| 依赖 | 版本 | 说明 |
| --- | --- | --- |
| JDK | 17 或更高 | 在 JDK 17 和 21 上验证过 |
| Git | 2.31 或更高 | 程序通过命令行调用 git，命令行里 `git --version` 能看到版本号即可 |
| JavaFX | 22.0.2 | 由 Maven 自动下载，不需要单独安装；选择理由见 [ADR 0001](docs/adr/0001-javafx-22-on-jdk-17.md) |
| Maven | 3.9.16 | 由 Maven Wrapper 自动下载，不需要单独安装 |

## 构建与运行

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

`javafx:run` 启动程序，`test` 运行全部测试。第一次运行会下载 Maven 和依赖，需要联网，可能要几分钟。

在 IDE 里直接运行时，入口类选 `edu.pbl.gitviz.Launcher`。

## 代码结构

```
src/main/java/edu/pbl/gitviz/
├── common/       与层无关的小工具（Platform：运行平台判断）
├── model/        不可变的数据对象（CommitRecord、FileChange、HeadInfo、RepositoryRecord、CommitBookmark、
│                 BookmarkRules、FilterPreset、FilterPresetRules、RangeType、AppSettings、WindowState、
│                 Theme、DateTimeFormats）
├── service/      服务层（RepositoryLoader、RepositorySession、RepositoryRegistry、CacheStatus、RepositoryLocation、
│                 TimeDisplay、RecentRepos、SettingsService、BookmarkService、FilterPresetService；
│                 筛选用的 FilterState、FilterSnapshot、FilterCriteria、CommitFilter、Authors、DateRange；
│                 书签的 BookmarkEntry、BookmarkQuery 也直接在本包）
│   └── git/      只读调用 git：GitCommand 白名单、GitRunner 进程管理、GitLogParser、GitService
├── persistence/  持久化层（DataDirectory、AtomicFileWriter、PersistenceExecutor、RepositoryStore、
│                 AnalysisCache、CacheMeta、BookmarkStore、FilterPresetStore、SettingsStore）
└── ui/           界面层（MainWindow、WelcomeView = P1、RecentReposView = 最近仓库与右键菜单、WorkspaceView、
                  HistoryView = P3、FilterBar 筛选栏、PresetDropdownState、StatsView = P4、
                  CommitDetailView = P5、BookmarksView = P6、BookmarkDialog = P7、SettingsDialog = P8、
                  SavePresetDialog = P10、SavePresetState、LoadingDialog = P2、Appearance 主题与字号）
src/test/java/edu/pbl/gitviz/testutil/   临时目录里的测试仓库（TestRepo）与数据目录（TestDataDirectory）
```

界面层只依赖服务层（例如仓库记录一律经 `RepositoryRegistry` 读写，界面不碰持久化层的类），服务层不接触界面对象；持久化层是纯 Java，只被服务层调用。三层都能脱离界面单独测试。

## 文档

- [系统设计文档](docs/design/system-design.md)：页面原型、页面跳转、数据持久化设计
- [前端视觉规格](docs/design/ui-design-spec.md)：令牌、配色、组件样式类与响应式断点（#61 起的目标态，不是当前实现）
- [开题文档](docs/design/proposal.md)：项目目标、需求范围、验收标准
- [AGENTS.md](AGENTS.md)：开发约定（同时供 coding agent 阅读）
