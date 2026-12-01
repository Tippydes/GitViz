# Issue #5 开发留档：数据文件损坏或异常时不丢数据

- 对应 Issue：`#5`
- 依据文档：`docs/design/system-design.md`（§1.2、§1.3、§2.2.6 表 3、§2.3.1 T01/T25、§3.2 表 7、§3.4–§3.8）
- 分支：`main`（从 `8c0c1ad` 起按纵向小任务分步推进）
- 补充确认的设计约定：
  1. 界面提示位置：P1 欢迎页增加内联提示条，工作区底部状态栏同步保留；普通恢复提示可手动关闭，只读模式与高版本只读持续显示，均提供“打开数据目录”入口。
  2. 单实例锁与目录不可写区分：仅 `app.lock` 锁冲突（`tryLock()` 返回 null 或 `OverlappingFileLockException`）时提示“程序已在运行”并退出；若因权限不足或无法建目录打不开锁文件，则进入只读模式正常启动。
  3. `.bak` 恢复写回与列表校验边界：从 `.bak` 成功恢复后，若非只读且版本不高于当前版本则立即原子写回主文件（损坏 `.bak` 保持原样不额外改名）；列表记录仅未知枚举与失效 `defaultPresetId` 修复为默认值，其余字段缺失/超界/类型错误或主键/路径重复先复制 `.corrupt-<时间戳>` 再跳过该条。

---

## 小任务 1：共享持久化运行时、单实例锁、只读探测与运行日志

### 完成内容
1. **运行日志（`AppLog`）**
   - 新增 [AppLog.java](../../src/main/java/edu/pbl/gitviz/persistence/AppLog.java)：
     - 显式 UTF-8（无 BOM）写入 `logs/gitviz-yyyy-MM-dd.log`，按注入 `Clock` 跨天自动切分日志文件；
     - 启动与跨天切分时清理超过 7 天的 `gitviz-yyyy-MM-dd.log` 文件（保留含今天在内的最近 7 个自然日），忽略无关文件名与异常日期文件名；
     - 只读模式或日志目录不可写时降级为不落盘，不抛出异常阻塞主流程。

2. **单实例文件锁与写入探测（`SingleInstanceLock`、`DataDirectory`）**
   - 新增 [SingleInstanceLock.java](../../src/main/java/edu/pbl/gitviz/persistence/SingleInstanceLock.java) 与 [InstanceAlreadyRunningException.java](../../src/main/java/edu/pbl/gitviz/persistence/InstanceAlreadyRunningException.java)：
     - 启动时对 `app.lock` 加独占 `FileLock`，获取锁后若存在外部残留字节则 `truncate(0)` 保持内容为空；
     - 明确区分“锁被占用（`Optional.empty()`）”与“目录/锁文件不可写（`IOException`）”，退出关闭时释放锁并关闭通道。
   - 更新 [DataDirectory.java](../../src/main/java/edu/pbl/gitviz/persistence/DataDirectory.java)：新增 `lockFile()`、`logsDirectory()` 与通过 `.tmp` 临时文件创建/写入/删除实现的 `probeWritable()`。

3. **共享持久化运行时与只读模式（`PersistenceRuntime`、`PersistenceNotice`、`PersistenceExecutor`）**
   - 新增不可变状态提示记录 [PersistenceNotice.java](../../src/main/java/edu/pbl/gitviz/model/PersistenceNotice.java)（包含 `READ_ONLY_MODE` 持续警告与 `WRITE_FAILED` 运行期写盘失败提示，提供“打开数据目录”标记）。
   - 新增 [PersistenceRuntime.java](../../src/main/java/edu/pbl/gitviz/persistence/PersistenceRuntime.java)：
     - 统一编排启动顺序：先尝试创建数据目录 → 获取 `app.lock` 单实例锁 → 执行写入探测 → 清理上次崩溃残留的 `.tmp` → 初始化 `AppLog`（含 7 天清理）→ 启动单线程 `PersistenceExecutor`；
     - 目录创建、锁文件打开或写入探测任一步发生 `IOException` 时进入只读模式（若在写入探测阶段失败则同步释放已持有的 `app.lock`），跳过 `.tmp` 清理与后续写盘，仅在内存保留本次修改并生成 `READ_ONLY_MODE` 持续提示；
     - 运行期 `PersistenceExecutor` 写入失败时不崩溃、不阻断后续队列任务，将异常写入 `AppLog` 并广播 `WRITE_FAILED` 提示；
     - 关闭时先在 `PersistenceExecutor.DEFAULT_CLOSE_TIMEOUT`（3 秒）内排空写线程，再关闭日志，最后释放 `app.lock`（T25）。
   - 更新 [PersistenceExecutor.java](../../src/main/java/edu/pbl/gitviz/persistence/PersistenceExecutor.java)：公开 `DEFAULT_CLOSE_TIMEOUT` 供运行时共用。

4. **服务层门面拆分与只读加载（`PersistenceService`、`RepositoryRegistry`、`RepositoryStore`）**
   - 新增 [PersistenceService.java](../../src/main/java/edu/pbl/gitviz/service/PersistenceService.java) 与 [AppAlreadyRunningException.java](../../src/main/java/edu/pbl/gitviz/service/AppAlreadyRunningException.java)：面向界面层暴露共享生命周期、数据目录位置、只读状态与不可变通知订阅，维持“界面层 → 服务层 → 持久化层”单向依赖。
   - 更新 [RepositoryStore.java](../../src/main/java/edu/pbl/gitviz/persistence/RepositoryStore.java)：新增 `load(PersistenceRuntime)` 与 `unsaved(PersistenceRuntime)`，使只读模式下仍可正常读取已有 `repositories.json` 数据并在内存中更新，但永不提交写盘。
   - 重构 [RepositoryRegistry.java](../../src/main/java/edu/pbl/gitviz/service/RepositoryRegistry.java)：移除原先耦合的数据目录初始化、`.tmp` 清理与 `PersistenceExecutor` 管理，改为接收或托管 `PersistenceService`（供后续 `SettingsStore`、`PresetStore`、`BookmarkStore` 共用）。
   - 同步更新 [system-design.md](../design/system-design.md) §1.3 表 1：补充 `PersistenceService`、`PersistenceRuntime`、`AppLog`、`SingleInstanceLock` 的分层与职责说明。

### 自动化测试（TDD）与代码审查
- [AppLogTest.java](../../src/test/java/edu/pbl/gitviz/persistence/AppLogTest.java)：4 个用例（GBK 测试 JVM 下 UTF-8 无 BOM 日志与中文异常栈写入、跨天自动滚动、7 天清理边界与非日志文件保护、不可写目录与禁用模式安全降级）。
- [SingleInstanceLockTest.java](../../src/test/java/edu/pbl/gitviz/persistence/SingleInstanceLockTest.java)：3 个用例（空锁文件获取/拒绝第二实例/关闭释放、路径不可写抛出 `IOException` 而非误判占用、清理外部残留字节）。
- [DataDirectoryTest.java](../../src/test/java/edu/pbl/gitviz/persistence/DataDirectoryTest.java)：3 个用例（含新增可写探测无残留文件与缺失目录失败验证）。
- [PersistenceRuntimeTest.java](../../src/test/java/edu/pbl/gitviz/persistence/PersistenceRuntimeTest.java)：6 个用例（可写启动清理 `.tmp` 与日志初始化及锁释放、第二实例拒绝且不误删在途 `.tmp`、目录不可创建进入只读、写入探测失败进入只读并释放锁、锁文件打开异常回退只读、运行期写盘失败不崩溃且记录日志与提示）。
- [PersistenceServiceTest.java](../../src/test/java/edu/pbl/gitviz/service/PersistenceServiceTest.java)：3 个用例（服务层单实例拦截与释放、只读模式下已有仓库仍可读且修改仅存内存不落盘、共享借用生命周期关闭隔离）。
- [RepositoryRegistryTest.java](../../src/test/java/edu/pbl/gitviz/service/RepositoryRegistryTest.java)：7 个用例（补充不可写数据根目录只读启动、第二独立实例拒绝）；同步调整 [TestDataDirectory.java](../../src/test/java/edu/pbl/gitviz/service/TestDataDirectory.java) 与 [RepositoryLoaderTest.java](../../src/test/java/edu/pbl/gitviz/service/RepositoryLoaderTest.java)（Windows 下 `app.lock` 持有系统级强制锁时快照仅校验其文件元数据）。
- 双轴代码审查与整改：清理未使用的空/过度泛型方法（`PersistenceNotice.Kind` 未用枚举、`PersistenceRuntime.executor()`、`RepositoryStore.empty`/`unsaved` 旧重载），消除 `PersistenceService` 与超时常量重复，修正写入探测失败时释放锁的一致性，补充锁文件打开异常降级测试，并同步更新设计文档 §1.3 表 1。
- 全量验证：运行 `.\mvnw.cmd test`（`-Dfile.encoding=GBK`、`-Xlint:all`），51 个主类与 26 个测试类编译无警告，198 个测试全部通过（0 失败，0 错误，0 跳过）。

---

## 小任务 2：通用 JSON 恢复、约束校验与版本迁移管道（并接入 `RepositoryStore`）

### 完成内容
1. **严格 JSON 树解析与字段校验工具（`JsonFieldReader`、`SchemaMigration`）**
   - 新增 [JsonFieldReader.java](../../src/main/java/edu/pbl/gitviz/persistence/JsonFieldReader.java)：
     - 使用 Gson 2.11 `Strictness.STRICT` 解析顶层 JSON 对象，拦截截断 JSON、尾随多余文本及非对象顶层值；
     - 严格区分 JSON 原始类型与字符串强转（如拒绝将 `"14"`、小数或越界值当作整数，拒绝非布尔值强转）；
     - 为设置类文件提供按字段回退默认值的辅助方法（`enumWithFallback`、`intInRangeWithFallback`、`stringWithFallback`、`booleanWithFallback`），同时为列表类文件提供按字段抛出异常供上层跳过的严格读取方法（`requireUuid`、`requireString`、`requireInt`、`requireBoolean`、`requireOffsetDateTime`、`requireEnumWithFallback`、`optionalUuidWithRepair`）。
   - 新增 [SchemaMigration.java](../../src/main/java/edu/pbl/gitviz/persistence/SchemaMigration.java)：定义单步版本迁移函数接口（`v → v + 1`）。

2. **通用 JSON 文档加载与恢复引擎（`JsonDocumentLoader`、`PersistenceNotice`）**
   - 完善 [PersistenceNotice.java](../../src/main/java/edu/pbl/gitviz/model/PersistenceNotice.java)：补充 `HIGHER_SCHEMA_VERSION`（持续只读提醒）与 `RECOVERED_OR_REPAIRED`（损坏恢复/局部修复提醒），以及从备份恢复、备份亦损坏、部分记录跳过、设置修复与高版本只读等工厂方法。
   - 新增 [JsonDocumentLoader.java](../../src/main/java/edu/pbl/gitviz/persistence/JsonDocumentLoader.java)：
     - **损坏隔离与 `.bak` 恢复**：解析失败、非对象或 `schemaVersion` 非法时，将原文件改名为 `<文件名>.corrupt-<时间戳>` 保留（毫秒+序号防重名）→ 尝试按同一管道读取 `.bak`；恢复成功且非只读/非高版本时立即原子写回主文件（此时原文件已移走，不覆盖 `.bak`）；`.bak` 亦不可用时保持 `.bak` 原样不改名并回退默认值/空列表；
     - **校验模式分支**：设置类仅重置出错字段并保留其余有效字段；列表类先将原文件复制为 `.corrupt-<时间戳>` 再跳过无效记录；未知枚举统一回退默认值；
     - **`schemaVersion` 升降级**：版本较低时先复制原文件为 `<文件名>.v<旧版本号>.bak`，再逐级执行 `v → v+1` 迁移并写回；版本较高时尽力读取，本次运行禁止写回（`persistent = false`）并持续发出 `HIGHER_SCHEMA_VERSION` 提示。

3. **接入 `RepositoryStore` 与 `RepositoryRegistry`**
   - 更新 [RepositoryStore.java](../../src/main/java/edu/pbl/gitviz/persistence/RepositoryStore.java)：全面接入 `JsonDocumentLoader`，按 §3.4.3 表 11 校验每条仓库记录与 `repoId` / 规范化路径唯一性（仅 `lastActiveTab` 未知枚举与失效 `defaultPresetId` 修复为默认值，其余缺主键/类型错误/越界/重复记录均先备份 `.corrupt` 再跳过）；高版本只读状态下本次运行 `save()` 永不落盘。
   - 更新 [RepositoryRegistry.java](../../src/main/java/edu/pbl/gitviz/service/RepositoryRegistry.java)：移除临时 `loadOrEmpty` 兜底，直接使用 `RepositoryStore.load(runtime)` 走完整恢复与校验路径。

### 自动化测试（TDD）
- [JsonDocumentLoaderTest.java](../../src/test/java/edu/pbl/gitviz/persistence/JsonDocumentLoaderTest.java)：6 个用例（截断 JSON 隔离并从 `.bak` 恢复且写回、主文件与 `.bak` 均损坏回退默认且保留原 `.bak`、设置类字段级修复并保留有效配置、构造 `v1 → v2 → v3` 逐级升级与 `.v1.bak` 留存、构造 `v2` 降级只读不写回与持久提示、尾随多余文本拦截与恢复）。
- [RepositoryStoreTest.java](../../src/test/java/edu/pbl/gitviz/persistence/RepositoryStoreTest.java)：9 个用例（新增缺失 `repoId`/错误类型 `openCount`/重复主键/时间倒挂跳过并复制 `.corrupt` + `lastActiveTab` 与 `defaultPresetId` 修复验证；构造版本号升降级路径验证）。
- [RepositoryRegistryTest.java](../../src/test/java/edu/pbl/gitviz/service/RepositoryRegistryTest.java)：7 个用例（验证损坏的 `repositories.json` 隔离为 `.corrupt` 后从 `.bak` 恢复、无备份时隔离并回退空列表）。
- 运行 `.\mvnw.cmd test "-Dtest=JsonDocumentLoaderTest,RepositoryStoreTest,RepositoryRegistryTest,PersistenceServiceTest"`：25 个测试全部通过（0 失败，编译 54 个主类与 27 个测试类无警告）。

---

## 小任务 3：界面非阻塞提示接入、单实例启动提示与双轴审查整改

### 完成内容
1. **活动提醒管理模型（`PersistenceNoticeBoard`）**
   - 新增 [PersistenceNoticeBoard.java](../../src/main/java/edu/pbl/gitviz/service/PersistenceNoticeBoard.java)：
     - 维护当前界面的活动持久化提醒队列，持续性警告（`READ_ONLY_MODE`、`HIGHER_SCHEMA_VERSION`）优先置顶且不可关闭，普通恢复或运行期写盘失败提示允许手动关闭；
     - 自动去重相同提醒并生成工作区状态栏摘要（含完整 tooltip、`hasDismissible` 与 `hasOpenDataDirectory` 标志）。

2. **启动单实例锁检查与退出提示（`AppContext`、`GitVizApp`、`MessageDialog`、`RepositoryRegistry`）**
   - 更新 [AppContext.java](../../src/main/java/edu/pbl/gitviz/ui/AppContext.java)：改为先调用 `PersistenceService.openDefault()` 获取共享生命周期（抛出 `AppAlreadyRunningException`），再借用它打开 `RepositoryRegistry`；退出 `shutdown()` 时停止后台线程并关闭 `PersistenceService`（等待排队写入完成并释放 `app.lock`，T25）。
   - 移除 [RepositoryRegistry.java](../../src/main/java/edu/pbl/gitviz/service/RepositoryRegistry.java) 中临时性的 `openDefault()` 包装方法。
   - 更新 [MessageDialog.java](../../src/main/java/edu/pbl/gitviz/ui/MessageDialog.java) 与 [GitVizApp.java](../../src/main/java/edu/pbl/gitviz/GitVizApp.java)：启动时若捕获 `AppAlreadyRunningException`，弹出 P9 风格的“程序已在运行”模态提示（展示占用原因与数据目录路径），用户确认或关闭后调用 `Platform.exit()` 正常退出（T01）。

3. **P1 欢迎页提示条与工作区状态栏联动（`WelcomeView`、`WorkspaceView`、`MainWindow`、`gitviz.css`）**
   - 更新 [WelcomeView.java](../../src/main/java/edu/pbl/gitviz/ui/WelcomeView.java)：在顶部与打开区之间加入默认隐藏的 `noticeBox`，按警告/恢复类别渲染内联提示条，提供“打开数据目录”入口，并仅对可关闭提示显示“知道了”按钮。
   - 更新 [WorkspaceView.java](../../src/main/java/edu/pbl/gitviz/ui/WorkspaceView.java)：在底部状态栏加入独立的 `persistenceStatusBox`（与具体仓库会话警告 `warningLabel` 隔离，切换/刷新仓库不会被覆盖），同步展示摘要、完整悬停提示、“打开数据目录”链接及可关闭提示的 `×` 按钮。
   - 更新 [MainWindow.java](../../src/main/java/edu/pbl/gitviz/ui/MainWindow.java)：持有 `PersistenceNoticeBoard` 并订阅 `PersistenceService` 的实时写盘失败通知（经 `Platform.runLater` 切回 JavaFX 应用线程），将活动提醒同步刷新到 P1 与工作区；窗口关闭时移除监听。
   - 更新 [gitviz.css](../../src/main/resources/edu/pbl/gitviz/ui/gitviz.css)：将所有新增语义配色收敛到 `.root` 变量（`-gv-warning`、`-gv-warning-bg`、`-gv-warning-border`、`-gv-info-bg`、`-gv-info-border`），并修正状态栏样式层叠顺序。

### 代码审查与整改（`/code-review` 双轴并行审查）
- 审查基准：`8c0c1ad`..工作区全量改动（涵盖任务 1～3 全部代码与文档）。
- **Spec 轴发现与整改**：
  1. 修复 [JsonFieldReader.java](../../src/main/java/edu/pbl/gitviz/persistence/JsonFieldReader.java) `requireEnumWithFallback` 对缺失或 `null` 必填枚举键静默回退而非抛出类型错误的缺陷，使其符合 §3.4.1/§3.4.3 表 11 约定；
  2. 修复 [RepositoryStore.java](../../src/main/java/edu/pbl/gitviz/persistence/RepositoryStore.java) `decodeRecord` 未校验 `path` 非空白且为绝对路径的问题（并同步调整 [RepositoryStoreTest.java](../../src/test/java/edu/pbl/gitviz/persistence/RepositoryStoreTest.java) 的跨平台绝对路径构造）；
  3. 修复 [JsonDocumentLoader.java](../../src/main/java/edu/pbl/gitviz/persistence/JsonDocumentLoader.java) 对高 `schemaVersion` 且顶层结构不兼容文件误隔离/允许覆写的风险（改为保留原文件不变、回退内存空数据并保持只读）；
  4. 修复 `.bak` 恢复写回前未校验 `corruptName != null` 的风险（仅当损坏主文件已安全移走时写回）及只读模式下恢复文案的表述，并补充 `RepositoryStore` 双重损坏与高版本兼容单测。
- **Standards 轴发现与整改**：
  1. 同步更新 [system-design.md](../design/system-design.md) §2.2.1、§2.2.6 表 3 与 §3.7 表 18，使其与 P1 提示条、工作区状态栏同步、锁失败 vs 只读区分、`.bak` 恢复写回及列表校验约定保持一致；
  2. 在 [MainWindow.java](../../src/main/java/edu/pbl/gitviz/ui/MainWindow.java) 改为先注册通知监听再读取初始通知、统一从 `context.persistence().dataDirectory()` 取数据目录；
  3. 清理 [JsonDocumentLoader.java](../../src/main/java/edu/pbl/gitviz/persistence/JsonDocumentLoader.java) 中的死参数、重复 fallback 分支与 7 参数数据泥团，抽取 `PersistenceNotice.isWarning()` 与 `MessageDialog.wrappedLabel`。

### 测试与手工走查说明
- **自动化测试**：
  - 新增 [PersistenceNoticeBoardTest.java](../../src/test/java/edu/pbl/gitviz/service/PersistenceNoticeBoardTest.java)：2 个用例（持续警告不可关闭与排序、去重与状态栏摘要计算）。
  - 扩充 [JsonDocumentLoaderTest.java](../../src/test/java/edu/pbl/gitviz/persistence/JsonDocumentLoaderTest.java)（7 个用例）与 [RepositoryStoreTest.java](../../src/test/java/edu/pbl/gitviz/persistence/RepositoryStoreTest.java)（10 个用例）。
  - **整改后全量复验**：运行 `.\mvnw.cmd test`（`-Dfile.encoding=GBK`、`-Xlint:all`），55 个主类与 28 个测试类编译无警告，**210 个测试全部通过（0 失败，0 错误，0 跳过）**。
- **JavaFX 界面手工检查步骤（对应未设 headless UI 框架的界面层验收）**：
  1. **单实例提示退出**：运行两次 `.\mvnw.cmd javafx:run`，第二个实例应弹出“程序已在运行”模态框，点“退出”后正常结束，不损坏第一个实例的 `app.lock` 与数据；关闭第一个实例后 `app.lock` 释放，可再次正常启动。
  2. **损坏恢复提示与打开数据目录**：在 `~/.gitviz/repositories.json` 写入截断 JSON（保留完好的 `.bak`）后启动程序，确认 P1 顶部显示“仓库列表文件已损坏，已从备份恢复”，点击“打开数据目录”可在资源管理器中看到 `.corrupt-<时间戳>` 文件，打开仓库进入工作区后状态栏同步保留提示，点击“知道了”或 `×` 可关闭。
  3. **只读模式 / 高版本只读持续警告**：将 `~/.gitviz/repositories.json` 的 `schemaVersion` 改为 `99` 后启动，确认 P1 提示条与工作区状态栏均持续显示只读提醒（无关闭按钮），切换或刷新仓库后提示不被清除，退出后原文件 `schemaVersion: 99` 与新版字段不被覆写。

---

## PR #32 双轴审查问题修复留档

针对合入最新 `main`（`6ef658a`）创建 PR #32 后在 PR 上执行的 `/code-review` 双轴审查结论，补充完成以下修复与规范同步：

1. **文档与注释规范同步（Spec + Standards 硬规范）**
   - 同步更新 [system-design.md](../design/system-design.md) §3.6 ①：将旧的“不写回该文件 / 后续实现恢复与状态栏提示”描述更新为与 `PersistenceRuntime` + `JsonDocumentLoader` 一致的单实例锁、只读模式、高版本只读、`.corrupt` 隔离、`.bak` 恢复写回与 P1/状态栏联动说明（并明确启动清理孤立缓存目录由 `#13` 接入）。
   - 更新 [GitVizJson.java](../../src/main/java/edu/pbl/gitviz/persistence/GitVizJson.java) `SCHEMA_VERSION` 注释，移除残留的“由 #5 实现”字样。
   - 在 [SingleInstanceLockTest.java](../../src/test/java/edu/pbl/gitviz/persistence/SingleInstanceLockTest.java) 与 [RepositoryRegistryTest.java](../../src/test/java/edu/pbl/gitviz/service/RepositoryRegistryTest.java) 的测试文件写入调用中显式指定 `StandardCharsets.UTF_8`。

2. **列表记录 `.corrupt` 备份失败保护与日志统一（Spec + Standards）**
   - 修复 [JsonDocumentLoader.java](../../src/main/java/edu/pbl/gitviz/persistence/JsonDocumentLoader.java)：当 `ValidationMode.LIST` 在可写主文件上跳过无效记录、但跳过前的 `.corrupt-<时间戳>` 副本复制失败（返回 `null`）时，本次运行同时禁用自动迁移写回与后续 `save()`（`persistent = false`），防止下次保存覆盖未备份的坏记录原文。
   - 统一记录 `ctx.repairedReasons()` 到 `AppLog`（覆盖列表模式下 `lastActiveTab` / `defaultPresetId` 的自动修复）；同时将 `ValidationMode` 的 `shouldBackupBeforeSkip()` 与 `emitNotice()` 收敛为枚举多态方法，消除两处重复的模式分支判断。

3. **表 11 约束补全与设置类回退辅助完善（Spec）**
   - 更新 [RepositoryStore.java](../../src/main/java/edu/pbl/gitviz/persistence/RepositoryStore.java) `decodeRecord`：按 §3.4.3 表 11 补充校验 `path` 必须已规范化（`parsedPath.equals(parsedPath.normalize())`），并校验 `rootCommitHash` 条件约束（`lastCommitCount > 0` 时必填，`lastCommitCount == 0` 时必须为 `null`）；同步校准 [RepositoryStoreTest.java](../../src/test/java/edu/pbl/gitviz/persistence/RepositoryStoreTest.java)、[RepositoryRegistryTest.java](../../src/test/java/edu/pbl/gitviz/service/RepositoryRegistryTest.java) 与 [PersistenceServiceTest.java](../../src/test/java/edu/pbl/gitviz/service/PersistenceServiceTest.java) 中用于持久化加载测试的样本记录。
   - 更新 [JsonFieldReader.java](../../src/main/java/edu/pbl/gitviz/persistence/JsonFieldReader.java)：抽取 `parseEnumOrFallback` 消除枚举解析重复分支；补全 §3.4.2 表 9 / 表 10 所需的 `readStrictDouble`、`doubleInRangeWithFallback`、`optionalDoubleWithFallback` 与 `optionalStringWithFallback`。

4. **运行时测试注入简化（Standards 坏味道清理）**
   - 移除 [PersistenceRuntime.java](../../src/main/java/edu/pbl/gitviz/persistence/PersistenceRuntime.java) 与 [PersistenceService.java](../../src/main/java/edu/pbl/gitviz/service/PersistenceService.java) 测试注入重载中冗余的无状态 `AtomicFileWriter` 参数（同步更新 [PersistenceRuntimeTest.java](../../src/test/java/edu/pbl/gitviz/persistence/PersistenceRuntimeTest.java)）。

### 复验结果
- 在 [JsonDocumentLoaderTest.java](../../src/test/java/edu/pbl/gitviz/persistence/JsonDocumentLoaderTest.java) 新增 2 个用例（列表 `.corrupt` 复制失败禁止写回保护、`double` / 可选字符串回退辅助验证，共 9 个用例）；在 [RepositoryStoreTest.java](../../src/test/java/edu/pbl/gitviz/persistence/RepositoryStoreTest.java) 新增 1 个用例并补充修复日志断言（未规范化路径与 `rootCommitHash` 条件失配跳过，共 11 个用例）。
- 整改后全量执行 `.\mvnw.cmd test`（`-Dfile.encoding=GBK`、`-Xlint:all`）：65 个主类与 33 个测试类编译 **0 警告**，**242 个测试全部通过（0 失败，0 错误，0 跳过）**。

---

## 合入 main（含 PR #26 / #27 / #29）与二轮审查收尾留档

### 合并顺序决策
结合 PR #27（`#3`）、PR #30（`#6`）、PR #32（`#5`）的冲突面、依赖与协作者修改状态，采用 **`PR #27 → PR #32 → PR #30`** 的顺序合并：
1. **先合 PR #27（`#3`）**：已通过二轮复审与 4/4 CI 且无冲突；先落入 `main` 后，PR #32 只需合一次 `main` 即可同时消化 `#26`/`#27`/`#29`。
2. **次合 PR #32（`#5`）**：合入包含 `#27` 在内的最新 `origin/main`（`078d094`）并一次解决冲突与二轮审查遗留项，待 CI 全绿后合入。
3. **最后 PR #30（`#6`）**：其代码负责人（`LRXZH`）仍在按审查意见修改中，且与 `#27`（5 文件）、`#32`（10 文件）均有较多接口重叠（P2 加载遮罩与取消、`RepositoryStore.records()` 同步、表 11 校验），待前两者落入 `main` 后再一次性合入最新 `main` 收口最为稳妥。

### 合入 `main` 的冲突解决
合入最新 `origin/main`（`078d094`）时共处理 5 个重叠文件（其中 4 个存在合并冲突标记）：
1. [system-design.md](../design/system-design.md)：在 §1.3 表 1 合并 `#7` 的 `FilterBar` / `CommitFilter` / `Authors` 与 `#5` 的 `PersistenceService` / `PersistenceRuntime` / `AppLog` / `SingleInstanceLock` 职责描述，并保留两边新增章节内容。
2. [WorkspaceView.java](../../src/main/java/edu/pbl/gitviz/ui/WorkspaceView.java)：合并 `#7` 的 `FilterState` / `FilterBar` 接线与状态栏提交统计，同步保留 `#5` 的 `persistenceStatusBox` 状态栏持久化提醒（不随仓库切换/刷新清除）。
3. [MainWindow.java](../../src/main/java/edu/pbl/gitviz/ui/MainWindow.java)：接入 `#27` 的 P2 `inputBlocker`、`LoadDialogDelay`、`Scene` 级键盘过滤器与 `abortLoading()`（移除已废弃的 `busyOverlay` 与 `cancelLoading()`），同时保留 `#7` 的 `Ctrl+F` / `showWorkspace(..., resetFilters)` 与 `#5` 的 `PersistenceNoticeBoard` 监听注册与卸载顺序、`openDataDirectory()` 数据目录入口及 `showAlreadyRunning`。
4. [gitviz.css](../../src/main/resources/edu/pbl/gitviz/ui/gitviz.css)：合并 P2 加载样式、差异选项、筛选栏与持久化提示条，移除已废弃的 `-gv-overlay` 变量。
5. [RepositoryLoaderTest.java](../../src/test/java/edu/pbl/gitviz/service/RepositoryLoaderTest.java)：保留 `#27` 新增的 `aFailedRefreshLeavesTheExistingRecordUntouched` 与 `#5` 的 Windows `app.lock` 元数据快照处理。

### 二轮审查收尾改动
1. **`.corrupt` 隔离或备份失败禁写降级持续警示（Spec）**：
   - 更新 [PersistenceNotice.java](../../src/main/java/edu/pbl/gitviz/model/PersistenceNotice.java)：`isWarning()` 对 `persistent == true` 的恢复降级提示同样判定为警告样式；新增区分“只读模式（`readOnly`）”与“可写状态下隔离/备份失败触发本次禁写”的提示构造（`recoveredFromBackup`、`corruptWithoutBackup`、`partialRecordsSkipped`），明确告知“本次只读 / 不会写回该文件”并置为 `persistent = true`，避免在非只读模式下误称“只读状态下未改名”。
   - 更新 [JsonDocumentLoader.java](../../src/main/java/edu/pbl/gitviz/persistence/JsonDocumentLoader.java)：`DecodedFile` 与 `ValidationMode.emitNotice` 透传 `skippedWithoutBackup` 与 `env.readOnly()`；将双布尔参数 `saveCorruptCopy(file, env, allowed, move)` 拆分为 `isolateCorruptFile` 与 `copyCorruptSnapshot`。
2. **`JsonFieldReader` 与 `RepositoryStore` 小幅收口（Standards）**：
   - 更新 [JsonFieldReader.java](../../src/main/java/edu/pbl/gitviz/persistence/JsonFieldReader.java)：抽取 `validateString` 私有辅助方法消除 `stringWithFallback` 与 `optionalStringWithFallback` 的重复校验逻辑。
   - 更新 [RepositoryStore.java](../../src/main/java/edu/pbl/gitviz/persistence/RepositoryStore.java)：为 `records()` 补齐 `synchronized` 并同步类注释中的线程安全说明。
3. **测试与验证**：
   - 在 [JsonDocumentLoaderTest.java](../../src/test/java/edu/pbl/gitviz/persistence/JsonDocumentLoaderTest.java) 强化 `disablesPersistenceWhenCorruptBackupCopyFailsBeforeSkippingInvalidListRecords` 断言并新增 `disablesPersistenceAndEmitsPersistentWarningWhenQuarantineFailsInWritableMode`（共 10 个用例）；在 [PersistenceNoticeBoardTest.java](../../src/test/java/edu/pbl/gitviz/service/PersistenceNoticeBoardTest.java) 新增 `writeDisabledRecoveryNoticeActsAsPersistentWarning`（共 3 个用例）。
   - 代码修改完成后运行全量 `.\mvnw.cmd test`（`-Dfile.encoding=GBK`、`-Xlint:all`）：80 个主类与 44 个测试类编译 **0 警告**，**301 个测试全部通过（0 失败，0 错误，0 跳过）**。

### 留作后续 Issue 跟进的事项
- **#18（设置 P8）**：复用已预留的 `JsonFieldReader` 浮点/可选字符串辅助方法、`ValidationMode.SETTINGS` 与 `PersistenceNotice.settingsRepaired` 实现 `SettingsStore`，并补齐 `window` 嵌套对象整体校验；按实际调用情况清理未用预留或 `offerOpenDataDirectory` 恒真分支。
- **#31（仓库记录路径规范化）**：结合后续 `toRealPath()` 规范化与 PR #30 合入后的记录校验，一并评估收紧 `RepositoryRecord` 紧凑构造器（当前因兼容已有合成路径测试与进行中的 PR #30 暂未收紧）及检查 `RepositoryLoader.rootCommitHash` 边界，实现双端校验对齐（§3.4.1）。
- **#21（交付验收与手工走查）**：纳入 PR #27（P2 进度与取消）与 PR #32（单实例拦截、`.bak` 恢复与高版本只读）的 JavaFX 界面手工走查清单及“从工作区发起加载失败不替换原会话”的会话级自动化测试说明。

