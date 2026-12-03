# Issue #20 开发留档：从最近列表移除与归档

- 对应 Issue：`#20`
- 依据文档：`docs/design/system-design.md`（§2.2.1 ④、§2.2.6(c)、§2.3.1 T24、§3.4.3 末段、§3.6 ②⑤⑥、§3.7 跨文件一致性）
- 分支：`issue-20-recent-remove-archive`（从 `origin/main` `2ab80c1` 切出，已含 #17 / #19）

## 决策留档

1. **新增一个服务层门面 `RepositoryRemovalService`，而不是把逻辑塞进 `RepositoryRegistry`**
   - 一次“一并删除”要动 `bookmarks.json`、`filter_presets.json`、`repositories.json` 与 `cache/{repoId}`。书签和方案的内存副本分别由 `BookmarkService`、`FilterPresetService` 持有；`RepositoryRegistry` 只有仓库记录与缓存。
   - 让登记簿再去 `load` 一份 `BookmarkStore` 是最省事的写法，但会**出现两个内存副本**：删除只改到其中一个，另一个下次 `put` 时用旧快照整文件重写，删掉的书签会“复活”。#19 已经因为同样的理由把缓存能力收在唯一的 `AnalysisCache` 上。
   - 因此编排放在新的服务类里，由它调用三个已有的门面；`AppContext` 创建一份并注入 `MainWindow`。§1.3 表 1 已同步登记这个组件名。

2. **删除顺序照抄 §3.7，并用“断点钩子”证明它成立**
   - 顺序：书签 → 方案 → 仓库记录 → 缓存。每一步都是“引用方先删”，任何一步崩溃都不会留下指向已删仓库的书签或方案；最坏是“记录还在、书签没了”或“缓存目录残留”，后者由 §3.6① 的启动清理回收。
   - 测试用包内可见的 `remove(record, mode, afterStep)` 在每两步之间抛出异常来模拟崩溃，然后**重新打开数据目录**，对 `repositories.json` / `bookmarks.json` / `filter_presets.json` 做一次全局检查：不存在 repoId 找不到所属记录的孤儿。生产入口 `remove(record, mode)` 传的是空回调，这个参数只服务于测试，不进入界面层。

3. **批量删除只写一次盘**
   - 逐条调 `delete` 会把整个 JSON 重写 N 次（每个仓库最多 20 个方案、书签没有上限），中途失败还会留下删了一半的状态。新增 `BookmarkStore.deleteForRepository` / `FilterPresetStore.deleteForRepository`，在内存里筛完一次性 `save()`。
   - 删除时同步清掉 `bookmarkId`、`(repoId, commitHash)` 与 `(repoId, name)` 索引，避免“文件里没了、按主键还能查到”的假命中。

4. **“保留”就是归档，不再写新的恢复逻辑**
   - 记录置 `archived = true` 并删缓存；重新打开同一路径时 `RepositoryStore.prepareOpen` 已经会用 `reopened()` 把 `archived` 改回 false，书签与方案因为 `repoId` 不变而自动恢复——#5 就把这条路径做完了，本 issue 只需保证“不真删记录”。测试用真实 `TestRepo` 走了一遍“归档 → 重启 → 再打开”，确认记录仍是同一条、书签与方案都在。

5. **上限的两处触发点**
   - §3.6⑤ 明确的是“设置里调小上限”这一处；issue 的验收标准还有一句“超过上限时，最久未打开的自动归档”，所以打开成功后也调用一次。
   - `RepositoryRegistry.archiveExcess(maxRecent)` 只处理未置顶、未归档的记录，重复调用是幂等的（第二次返回 0）；`RecentRepos.excess` 与 `visible` 共用同一套口径（置顶不计入上限、已归档不算），两处不会漂移。
   - 它会删目录，因此两个调用点都放到后台任务里；归档后只是隐藏，不动书签与方案。

6. **P9 确认框的默认按钮是“取消”**
   - 三个按钮：保留书签与方案 / 一并删除 / 取消。`取消` 同时是默认按钮与 Esc（§2.2.6(c) 的硬要求），`一并删除` 用 `-gv-deletion` 上色，和保留项在视觉上分开。
   - 只读模式（`registry.canPersist()` 为 false）下不弹这个确认框，直接说明“本次运行不能修改 repositories.json”，而不是让用户选完再失败。

7. **统计缓存大小必须离开界面线程**
   - `AnalysisCache.size(repoId)` 要 `Files.walk` 整个缓存目录；确认框里的数字因此在后台算好再弹窗。书签数与方案数来自内存，同一个任务里取。

## 保持的行为不变量

- 移除只发生在 P1，且任何一步都不改被分析仓库的目录（§1.2 只读 Git、数据只写 `~/.gitviz`）。
- 归档记录仍参与 `findByPath` 与 `defaultPresetId` 校验，只是不出现在最近列表里（`RecentRepos.visible` 过滤）。
- 一次“一并删除”最多写三个 JSON 各一次，缓存删除排在 `PersistenceExecutor` 的同一队列上，与写缓存互不踩踏。

## 真机走查步骤（自动化测试覆盖不到对话框）

1. 打开 2～3 个仓库（含一个带书签与筛选方案的），回首页；在 `cache/` 下确认这几个 `repoId` 目录都在。
2. 右键其中一条 → “从列表移除…”：P9 应写明缓存大小、书签数、方案数；**按 Enter 应什么都不做**（默认按钮是“取消”）。
3. 选“保留书签与方案”：该行消失，`repositories.json` 里这条的 `archived` 变为 `true`，`cache/{repoId}` 目录被删除，`bookmarks.json` / `filter_presets.json` 里它的条目还在。
4. 用路径框重新打开同一目录：记录回到列表（不是新增一条），书签与方案都在。
5. 再移除一次，选“一并删除”：三个 JSON 里都没有它了，缓存目录也没有；另一个仓库不受影响。
6. 打开 11 个仓库（不置顶），把设置里的“最近仓库数”调到 3：列表只剩 3 条，最久没打开的 8 条在 `repositories.json` 里 `archived` 为 `true`，它们的缓存目录被删除；置顶的那条不受影响。
7. 把数据目录设为只读后再点“从列表移除…”：应直接提示只读模式，不弹三选一。
