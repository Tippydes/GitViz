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
