# Issue #18 开发留档：P8 设置（常规、Git 环境）与窗口状态

- 对应 Issue：`#18`
- 依据文档：`docs/design/system-design.md`（§2.2.1 ①⑤、§2.2.7(a)、§2.3.1 T18/T19/T25、§2.3.5、§3.4.2 表 9/表 10、§3.6 ⑤⑧）
- 分支：`issue-18-settings`（从 `origin/main` `d39aaae` 切出）

## 决策留档

1. **设置文件复用 #5 的校验基础设施**
   - `SettingsStore` 走 `JsonDocumentLoader` 的 `ValidationMode.SETTINGS`，逐字段调用 `JsonFieldReader` 的 `*WithFallback`；坏字段回退默认值并计入"设置文件已修复"提示，其余字段保留。
   - `window` 作为嵌套对象单独校验：整体缺失/非对象按默认窗口处理；`x`/`y` 可各自回退为 null（居中），宽高与 `historySplit` 逐项回退。
   - 宽高上限额外定为 20000：表 10 只写了"≥ 960 / ≥ 640"，但手工改坏的文件不该让窗口大到点不到关闭按钮。

2. **`dateTimePattern` 的预设值由 `model.DateTimeFormats` 定义**
   - 文档只要求"必须是预设列表中的值"，没有列出条目。实现选定 5 条（默认 `yyyy-MM-dd HH:mm`、带秒、斜杠分隔、月日、中文年月日），并同步写进 §3.4.2，避免文档与代码各说一套。
   - 模型层持有预设列表，持久化层（校验）与界面层（下拉框）共用同一份，不会漂移。

3. **界面字号用 `em` 实现整窗缩放**
   - `gitviz.css` 里原本 63 处固定 `px` 字号改为相对根节点的 `em`，根节点由 `Appearance` 写入 `-fx-font-size: <12～20>px`。
   - 效果是标题、次要说明、表格文字按比例变化，而不是只有默认控件变大；间距仍为固定像素，避免布局在小字号下过分松散。

4. **"跟随系统"的判定**
   - 按 ADR-0001 使用 JavaFX 22 的 `Platform.getPreferences().getColorScheme()`（`LIGHT` / `DARK`），并监听 `colorSchemeProperty()`：用户在系统里切换深浅色时窗口立即跟着变，不再只在启动时读一次。
   - 读不到（`null`，平台不支持）按浅色处理；整个过程不启动子进程，也不受 Windows 组策略对 `reg` 的限制。

5. **Git 路径变化要真正生效，而不只是刷新胶囊**
   - `AppContext` 持有当前 `GitService` / `RepositoryLoader`，设置保存且路径变化时重建；`DiffService` 改为持有 `Supplier<GitService>`，P5 的按需差异读取跟随新路径，不必重建界面与缓存。
   - 设置页的"检测"按钮用输入框里的路径现场执行 `git --version`，失败时显示 `GitException.userMessage()`。

6. **窗口状态与分隔比例**
   - 只在 `stage.setOnHidden` 写一次（§3.6 ⑧）：位置、尺寸、最大化、`historySplit`，顺带写 `lastBrowseDir`；写入经 `PersistenceService` 排队的原子写，`Application.stop()` 里排空。
   - 恢复时若坐标不在任何 `Screen` 内（外接显示器已拔掉）则保持居中。P3 的 `SplitPane` 只记录左右布局下的比例：窄窗口自动改为上下布局时，分隔条位置是另一套含义，写进 `settings.json` 会让下次宽窗口启动得到奇怪的比例。

7. **P8 的"恢复默认"不关闭对话框**
   - 用 `ButtonType(ButtonData.OTHER)` + 事件过滤器 `consume()` 阻止默认关闭，符合"只重置对话框中的值，仍需保存才生效"。
   - 校验范围：字号 12～20、最近仓库数 1～30、git 路径（留空从 PATH 查找；非空须是存在的可执行文件）。有任一问题时该项红框 + 保存按钮不可用。

8. **承接 #23 留下的两条 `MessageDialog` 收尾项**
   - "复制详情"移到折叠的"技术详情"面板上方：默认折叠时也能直接点，复制后对话框不关闭。
   - 抽取公共初始化样板的建议（可选）未做：`configurePane` 已经被四个入口共用，进一步抽取只会把 `Dialog` 泛型参数在方法间传来传去，收益不大。

## 主要改动

| 文件 | 内容 |
| --- | --- |
| `model/AppSettings.java`、`WindowState.java`、`Theme.java`、`DateTimeFormats.java` | 表 9 / 表 10 的不可变值对象、默认值与范围校验 |
| `persistence/SettingsStore.java`、`DataDirectory.settingsFile()` | settings.json 的加载（逐字段回退）与整文件重写 |
| `service/SettingsService.java` | 服务层门面，界面不接触持久化层 |
| `ui/AppContext.java` | 启动时加载设置；保存后替换 `TimeDisplay`、重建 git 相关服务 |
| `ui/SettingsDialog.java` | P8 两个分组、校验、恢复默认、检测 git |
| `ui/Appearance.java` + `gitviz.css` | 主题（含深色变量）、字号、对话框套用 |
| `ui/MainWindow.java` | Ctrl+,、P1/工作区设置入口、P9"打开设置"、窗口状态恢复与保存、上限传入最近列表 |
| `ui/WelcomeView.java`、`WorkspaceView.java` | 设置按钮；红/橙胶囊可点击进入"Git 环境" |
| `ui/HistoryView.java` | 分隔比例的记录与恢复 |
| `ui/MessageDialog.java` | 接通 `OPEN_SETTINGS`；"复制详情"位置调整 |
| `service/DiffService.java`、`RepositoryRegistry.java` | git 可执行文件热替换；最近仓库上限参数化 |

## 自动化测试

- `AppSettingsTest`（9 例）：默认值、空白 git 路径归一为 null、字号 11/12/20/21、最近仓库 0/1/30/31、非预设格式、构造器拒绝越界、分隔比例 0.29/0.3/0.8/0.81、"恢复默认"保留窗口与浏览目录。
- `SettingsStoreTest`（6 例）：文件缺失用默认值且不创建文件、全字段往返（含嵌套 window）、window 缺失、逐字段回退（未知主题、字号 21、非预设格式、0 条、0.29）、边界值 12/30/0.8 接受、宽高低于下限回退。
- `TimeDisplayTest` 增 1 例：`TimeDisplay.of(settings, zone)` 同时取到格式与时区，`LOCAL` 下显示时间与所属日期都按本机时区。
- `./mvnw -o test`：388 个用例全部通过。

## 界面冒烟（`target/demo` 下的临时脚本，不提交）

JavaFX 没有 UI 测试框架，所以用三个一次性程序验了样式与对话框：

| 脚本 | 检查内容 | 结果 |
| --- | --- | --- |
| `AppearanceProbe` | 根字号 12 / 16 / 20 时，普通文字、`.form-hint`、按钮的实际字号；主题切换后的文字颜色 | 12→12/10.3、20→20/17.1，按 em 等比缩放；深色下文字色 `#E6EDF3`，"跟随系统"随 `setSystemDark` 在 `#333333` 与 `#E6EDF3` 之间切换 |
| `SettingsLayoutProbe` | 把 `DialogPane` 当作场景根（与真实 Dialog 一致），640 宽下两个主题 × 三种字号的内容宽度 | 内容最小宽度 338～351，远小于 640 → 提示文字换行而非横向裁切；`.form-hint` 的 `-gv-muted` 正常解析（浅色 `#656D76`、深色 `#9198A1`） |
| `SettingsDialogProbe` | 完整走一遍 `SettingsDialog.show`（含校验绑定、保存按钮、"Git 环境"分组），1.5 秒后自动关闭；浅色与深色各一次 | 两次都正常打开并关闭，无异常 |

- 另用 `-Duser.home=<临时目录>` 启动过一次完整应用：日志只有"持久化运行时已就绪"，窗口标题正常，未触碰真实 `~/.gitviz`。
- 顺带修掉一处会直接崩的写法：`fontSpinner.getEditor().setTooltip(...)`。`Spinner` 的编辑器把 `tooltip` 绑定到了 `Spinner` 自身，对编辑器调用 `setTooltip` 抛 `A bound value cannot be set`，即点开设置就报错；改为设在 `Spinner` 上。
- 最初的"跟随系统"用 `reg query` / `defaults read` 读系统偏好，在开发机上被策略拦住（返回 empty、降级为浅色）。二轮 review 按 ADR-0001 改为 JavaFX 原生 `Platform.getPreferences()`，这段子进程实现已删除。

## 手工检查步骤（需在真机执行）

1. `./mvnw javafx:run` → 右上角"设置"、Ctrl+,、P1 胶囊（断开 PATH 后变红）都能打开 P8；红色胶囊直接停在"Git 环境"。
2. 主题切到"深色"→ 保存：P1、工作区、P9 对话框同时变深色；切回"跟随系统"应与系统设置一致（Windows 设置 → 个性化 → 颜色）。
3. 字号设 20 与 12：P1、P3 筛选栏、状态栏文字按比例变化，窗口 960×640 时无横向滚动条（用 `target/demo` 打印控件 `layoutX + width` 的方式核对）。
4. 时间格式改为"yyyy年M月d日 HH:mm"、时区改为"本机时区"：P3 列表、P5 详情、P4 作者明细、日期筛选与时间线分组同步变化。
5. 最近仓库数改为 3：P1 列表底部显示"已显示 3 / 3 条"，工作区下拉框也只到 3 条；置顶记录不计入。
6. 设置里指定一个错误的 git 路径 → 该项红框、"保存"不可用；"检测"显示失败原因；改回留空后胶囊恢复绿色。
7. 拖动 P3 分隔条到约 0.4 → 关闭程序 → 重新启动，比例恢复；把窗口拖到副屏、最大化后关闭，再拔掉副屏启动，窗口应居中显示。

## 二轮 review 的修正

| 意见 | 原因 | 修法 |
| --- | --- | --- |
| 阻塞：分隔条拖出 0.3～0.8 时关窗抛异常 | `HistoryView.historySplit()` 返回 SplitPane 的真实位置，而窄窗口布局把两栏最小宽度放开了；`new WindowState(...)` 直接抛 `IllegalArgumentException`，`stage.setOnHidden` 里剩下的保存浏览目录与 `workspaceView.clear()` 都执行不到 | 新增 `WindowState.clampSplit`（非有限数按 0.65），`saveWindowState()` 写盘前钳位；`lastBrowseDir` 超过 1024 就丢弃，不再让关窗流程因一个路径中断 |
| 硬性：违背 ADR-0001，用 `reg`/`defaults` 子进程读系统主题 | ADR 明确 #18 直接用 `Platform.getPreferences()`；子进程在组策略受限的 Windows 上失效，也不支持运行期热切换 | `common.Platform` 删除主题探测（只剩平台判断），`MainWindow` 改用 `getColorScheme()` 并监听 `colorSchemeProperty()`；本机实测读到 `DARK` |
| 硬性：FX 线程同步 stat | `gitPathProblem()` 在保存按钮绑定与文本框监听里调 `Files.isRegularFile`/`isExecutable`，断开的 UNC 路径会卡住界面 | 拆成两段：语法与长度检查留在 FX 线程；文件存在性与可执行性改为 250 ms 防抖后排队到后台（`Task` + 代次号丢弃过时结果），检查期间按钮禁用、提示写"正在检查…" |
| 缺陷：P2 不跟随主题与字号 | `LoadingDialog` 自己挂样式表，没加 `dark` 类与字号 | 改用 `Appearance.style(pane)` |
| 缺陷：深色样式回归 | `.drop-zone-active` 的 `derive(-gv-accent, 92%)` 在深色下接近白色；选中文字写死 `white`；`.workspace-nav` 悬停用 `derive(-gv-surface, -6%)` 越悬越黑；`.recent-warning` 写死 `14px` | 新增 `-gv-hover` / `-gv-accent-soft` 两个按主题定义的变量；选中文字改 `-gv-on-accent`；字号改 `1em`；`.root.dark` 的 `-fx-background` / `-fx-control-inner-background` 改引用 `-gv-surface` / `-gv-card` |
| 缺陷：「设置文件文件中」 | `displayName` 传了"设置文件"，而提示语统一拼成"<名字>文件…" | 改为"设置"；补测试断言摘要正是"设置文件中 1 项无效配置已恢复默认值" |
| 部分实现：空白 `gitExecutable` 未计入修复 | `AppSettings` 构造器把空白串静默转成 null，这一步在校验计数之外 | `SettingsStore.decode` 显式判断并 `markFieldRepaired` |
| 异味：`withSchemaVersion` 读全部字段重建 | 位置不对，14 个字段的名字散落在持久化层 | 移到 `AppSettings.withSchemaVersion` |
| 异味：`GitService` 构造重复 | `AppContext` 与 `SettingsDialog` 各拼一遍 `GitRunner` | 新增 `GitService.forExecutable(String)`，两处共用 |
| 文档：表 10 未写宽高上限 | `WindowState` 已有 20000 上限 | 表 10 的 `width`/`height` 补 20000，`historySplit` 补"写盘前钳位" |

测试：`./mvnw -o test` → **394 个用例全部通过**（新增 `WindowStateTest` 5 个与"空白 gitExecutable 计入修复"1 个）。

真机验证：用一次性程序在 JavaFX 22 上打印 `Platform.getPreferences().getColorScheme()`，本机返回 `DARK`，
说明 ADR-0001 的路径可用（此前 `reg` 被策略拦截、只能验证降级路径）。

## 与 main 的合并（#13、#15 合入后）

PR 提交后 main 依次合入 #13（分析缓存）与 #15（书签），分支变成 `CONFLICTING`。冲突状态下 GitHub
不触发 CI，二轮修正的 `e22de0f` 因此一直没有 CI 结果。用 `git merge origin/main`（提交 `01e1df6`，
第一父 `e22de0f`）清掉冲突，未 rebase、未 force push。

| 冲突文件 | 原因 | 解法 |
| --- | --- | --- |
| `README.md` | 两边都改"代码结构"段 | 两种结构合并：#18 的 `AppSettings`/`WindowState`/`Theme`/`DateTimeFormats`、`SettingsService`、`SettingsStore`、`SettingsDialog`/`Appearance`，加 #13 的 `CacheStatus`/`AnalysisCache`/`CacheMeta` 与 #15 的 `CommitBookmark`/`BookmarkRules`/`BookmarkStore`/`BookmarkService` |
| `DataDirectory.java` | 都在 `repositoriesFile()` 后加方法 | `settingsFile()` 与 `bookmarksFile()` 并存 |
| `AppContext.java` | #18 把 `DiffService` 改为持有 `Supplier<GitService>`、`RepositoryLoader` 改为可重建；main 改为构造器注入 | 保留 `SettingsService` 与 `BookmarkService`；`RepositoryLoader` 仍在构造器内 `registry.newLoader(gitService)` 建立（git 路径变更时重建），`DiffService` 仍跟随 `Supplier`；`createDefault()` 改为五参构造 |
| `MainWindow.java` | `WorkspaceView` 构造参数两边都加了东西 | 按合并后签名：`timeDisplay, diffService, bookmarkService, executor, onHome, onRefresh, onSwitchRepo, onOpenOther, onOpenSettings` |
| `gitviz.css` | P8 与 P7 两个样式块都追加在文件末尾 | 两块都保留，各自补回右花括号 |

合并没有改动设置功能的逻辑：`SettingsDialog`、`SettingsStore`、`AppSettings`、`WindowState` 与
`e22de0f` 逐字节一致。唯一顺手改的是 #15 书签对话框里写死的 `12px`/`13px`/`18px`，换算成
`0.857em`/`0.929em`/`1.286em`（基准 14px，与原值等价）——否则"字号设置立即生效"对 P7 对话框不成立。

合并后 `./mvnw -o test` → **468 个用例全部通过**（394 加上 #13/#15 带入的用例）；
CI run 46835129253 4/4 通过，Windows JDK 17 上 `Tests run: 468, Skipped: 0`。
