# Issue #8 开发留档：查看一次提交改了哪些文件和具体差异（P5）

- 对应 Issue：`#8`
- 依据文档：`docs/design/system-design.md`（§1.2、§1.3、§2.1、§2.2.4、§2.3.1、§2.3.3、§3.3.3）
- 分支：`main`（从 `c754571` 起按纵向小任务分步推进）

---

## 小任务 1：服务层差异读取、统一差异解析与提交说明正文读取

### 完成内容
1. **差异数据模型（`edu.pbl.gitviz.model`）**
   - 新增不可变记录 [DiffLine.java](../../src/main/java/edu/pbl/gitviz/model/DiffLine.java)：表示统一差异中的行（`HUNK_HEADER` 块头、`CONTEXT` 上下文、`ADDITION` 新增、`DELETION` 删除、`NOTE` 说明行），记录对应的旧/新行号与展示文本。
   - 新增不可变记录 [FileDiff.java](../../src/main/java/edu/pbl/gitviz/model/FileDiff.java)：封装单个文件的解析结果，强制二进制文件不携带文本行（`lines` 恒为空），并为纯重命名、空文件、类型变化等无文本块场景携带中文提示 `emptyNotice`。

2. **统一差异解析（`GitDiffParser`）**
   - 新增 [GitDiffParser.java](../../src/main/java/edu/pbl/gitviz/service/git/GitDiffParser.java)：
     - 解析 `@@ -old,count +new,count @@`（含 Git 省略 `,1` 的简写形式），准确追踪旧/新行号；
     - 正确处理 `\ No newline at end of file`（不递增行号）和 CRLF 行尾；
     - 识别 `Binary files ... differ` 与 `GIT binary patch` 以及 `FileChange.binary()` 标记，永不按文本渲染；
     - 在存在多个 `diff --git` 分段时优先按目标路径精确匹配；对纯重命名、复制无改动、空文件新增/删除、类型变化和仅属性变更给出明确的中文空状态说明。

3. **只读 Git 读取与配置隔离（`GitRunner`、`GitService`）**
   - 在 [GitRunner.java](../../src/main/java/edu/pbl/gitviz/service/git/GitRunner.java) 的 `PINNED_CONFIG` 中补充固定 `diff.noprefix=false`、`diff.mnemonicPrefix=false`、`diff.suppressBlankEmpty=false`、`core.quotePath=false`，防止个人 Git 配置改变统一差异输出格式或转义中文路径。
   - 在 [GitService.java](../../src/main/java/edu/pbl/gitviz/service/git/GitService.java) 新增：
     - `readCommitBody(...)`：通过 `git show -s --no-show-signature --no-color --format=%b <hash> --` 按需读取提交说明正文（不含首行标题，避免在 P5 头部重复）。
     - `readFileDiff(...)`：通过 `git show <hash> --format= --patch --diff-merges=first-parent -M --root --no-textconv --no-ext-diff --no-color --no-show-signature`（`C` 复制时补充 `-C`）读取单文件差异；重命名/复制同时传入旧路径与新路径；路径使用 `:(top,literal)` 防止子目录工作路径与通配符字符干扰，并对非 ASCII 路径在测试环境编码退化时保留按 UTF-8 全补丁匹配回退；二进制文件跳过启动 git 子进程；支持 `CancellationToken` 取消。

4. **按需读取与内存缓存（`DiffService`）**
   - 新增 [DiffService.java](../../src/main/java/edu/pbl/gitviz/service/DiffService.java)：封装按需差异读取与提交说明正文读取，正文使用线程安全、上限 100 条的内存 LRU 缓存（不写盘）；二进制文件直接返回标记不调用 git。

### 自动化测试（TDD）
- [GitDiffParserTest.java](../../src/test/java/edu/pbl/gitviz/service/git/GitDiffParserTest.java)：5 个用例（块头与行号计算、新增/删除与文件末尾无换行、纯重命名/空文件/复制/类型变化、二进制屏蔽、多段差异按目标路径选取）。
- [GitServiceDiffTest.java](../../src/test/java/edu/pbl/gitviz/service/git/GitServiceDiffTest.java)：8 个用例（基于 `TestRepo` 真实 git 验证多行中文提交说明、无正文提交、非法/不存在哈希、取消与个人配置隔离；验证根提交新增、修改、删除、纯重命名、重命名并修改、二进制、合并提交 `--diff-merges=first-parent`、子目录与多种 `diff.*` 个人配置隔离、差异读取取消）。
- [DiffServiceTest.java](../../src/test/java/edu/pbl/gitviz/service/DiffServiceTest.java)：3 个用例（正文内存 LRU 缓存命中与淘汰、二进制文件零 git 启动跳过、缓存容量校验）。
- 运行 `.\mvnw.cmd test "-Dtest=DiffServiceTest,GitDiffParserTest,GitServiceDiffTest"`：16 个测试全部通过（0 失败）。
