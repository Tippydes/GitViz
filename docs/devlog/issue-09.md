# Issue #9 开发留档：P5 差异选项与大差异处理

- 对应 Issue：`#9`
- 依据文档：`docs/design/system-design.md`（§2.2.4 ④⑤、§3.1 表 6、§3.4.2、§3.4.8）
- 分支：`issue-9-diff-options`（从 `main` `6ef658a` 起）

---

## 完成内容

### 1. 差异选项模型（`model/DiffOptions`）

- 新增不可变记录 [DiffOptions.java](../../src/main/java/edu/pbl/gitviz/model/DiffOptions.java)：
  `ignoreWhitespace`（对应 git `-w`）与 `contextLines`（0～10，超出范围直接抛 `IllegalArgumentException`）。
- `DEFAULTS = (false, 3)` 是设计规定的初始值（§3.4.2：`diffContextLines` 默认 3、`ignoreWhitespace` 默认关）。
  #19 接入设置后，界面改为从设置读取初始值，这一常量退化为兜底。

### 2. 服务层：把选项翻译成 git 参数

- [GitService.java](../../src/main/java/edu/pbl/gitviz/service/git/GitService.java) 新增
  `readFileDiff(repo, hash, change, DiffOptions, token)`：在 `--` 之前插入
  `--ignore-all-space`（`-w` 的完整写法）与 `-U<n>`；原来的四参数重载保留，等价于默认选项。
- 选项只改变 `git show` 的参数，变更文件列表和增删行数仍来自缓存，与 §2.2.4 ③ 一致。

### 3. 非 UTF-8 文件：先看原始字节，再决定提示

- [GitRunner.java](../../src/main/java/edu/pbl/gitviz/service/git/GitRunner.java) 新增 `runBytes(...)`，
  返回标准输出的原始字节。原来的 `runText` 用 `new String(bytes, UTF_8)`，会把非法字节静默换成 `U+FFFD`，
  之后无法区分“文件是 GBK”和“文件里本来就有 `U+FFFD`”。
- 新增 [GitTextDecoder.java](../../src/main/java/edu/pbl/gitviz/service/git/GitTextDecoder.java)：
  先用 `CharsetDecoder(REPORT)` 严格解码，失败才退回宽松解码；宽松结果只用于显示，
  `nonUtf8` 标记来自严格模式的结论。
- [FileDiff.java](../../src/main/java/edu/pbl/gitviz/model/FileDiff.java) 增加 `nonUtf8` 分量
  （二进制文件恒为 false，因为从不显示它的文本）；[GitDiffParser.java](../../src/main/java/edu/pbl/gitviz/service/git/GitDiffParser.java)
  把它原样带进解析结果，并在“确实没有差异”的提示里区分是否勾选了忽略空白。

### 4. 差异 LRU 缓存（约 20 份，只在内存）

- [DiffService.java](../../src/main/java/edu/pbl/gitviz/service/DiffService.java) 在原有正文缓存旁，
  新增按访问顺序淘汰的 `LinkedHashMap`：键为“仓库 + 提交 + 文件（含旧路径与变更类型）+ 两个选项”，
  值为解析后的 `FileDiff`。默认容量 20，构造函数可注入（测试用）。
- 差异文本从不写盘（§3.1 表 6）；同一键并发请求时可能各跑一次 git，结果相同，不做额外同步。
- 二进制文件跳过缓存、交给 `GitService.readFileDiff` 返回标记：它本来不产生 git 调用，缓存它只会白白占掉
  一个文本差异的槽位（连看几张图片就会把之前读过的文本差异挤出去）；交给 `GitService` 还让"已取消就抛
  `CANCELLED`"的约定只写在一处，`DiffService` 与 `GitService` 两个入口语义一致。

### 5. 大差异折叠

- 新增 [DiffFold.java](../../src/main/java/edu/pbl/gitviz/service/DiffFold.java)：
  `shouldCollapse(行数, 阈值)`（等于阈值不折叠、阈值 + 1 才折叠）与
  `collapsedNotice(行数)`（“差异较大（共 N 行），点击展开”）。默认阈值 5000（§3.4.2），#19 之后来自设置。
- 判断放在服务层，是为了让边界值能脱离界面单测。

### 6. P5 界面（`CommitDetailView`）

- 差异区路径栏右侧加选项栏：`☐ 忽略空白` + `上下文 [3 ▾]`（0～10 下拉）。改动立即重读当前文件，
  命中 LRU 时几乎无等待；离开 P5（`clear()`）时复位为默认值，不改写设置。
- 折叠态：超过阈值时差异区整块替换为一行可点击的“差异较大（共 N 行），点击展开”，点击后才把行交给
  `ListView` 渲染（`ListView` 本身虚拟化，展开后滚动仍只渲染可见行）。
- 编码提示：`nonUtf8` 时在差异区上方显示“文件可能不是 UTF-8 编码，部分字符可能显示异常”，
  文本仍按宽松解码尽力显示；切换文件或重新读取时自动收起。
- 提示条的失效统一由 `resetDiffArea(...)` 负责（收起提示 + 清空 `currentDiff` + 显示占位说明）。
  切到没有变更文件的提交、过滤条件把已选文件筛掉这两条路径不经过 `loadDiffFor`，
  曾经会让上一条文件的黄色提示残留到下一条。
- 样式：新增 `-gv-warning*` 三个颜色变量与 `.diff-option`、`.diff-context-combo`、`.diff-encoding-notice`、
  `.diff-fold-link`，颜色仍集中在 `.root` 定义。

---

## 自动化测试

| 测试类 | 新增用例 | 覆盖内容 |
| --- | --- | --- |
| `DiffOptionsTest` | 3 | 默认值符合设计、0 与 10 边界、-1 与 11 被拒绝 |
| `DiffFoldTest` | 5 | 默认阈值、N = 阈值不折叠、阈值 + 1 折叠、提示文案、负数被拒绝 |
| `DiffServiceTest` | 5 | 换选项得到不同缓存键（换回仍命中）、第 21 份淘汰最久未用、读过的条目刷新最近使用顺序、二进制不占缓存槽位、二进制读取同样遵守取消约定、缓存容量校验 |
| `GitServiceDiffTest` | 4 | `-w` 隐藏纯缩进改动并给出对应提示、`-U0`/`-U5` 上下文行数（0 与 10 行）、GBK 文件标记 `nonUtf8` 且仍出行、UTF-8 中文不误报 |

全部测试：`./mvnw test`，**225 个用例全部通过（新增 17 个）**。测试 JVM 默认字符集刻意设为 GBK，
漏写 UTF-8 或误判编码的实现在中文数据上会失败。

## 需要人工走查（JavaFX 界面按项目约定不写无头测试）

1. 打开任一提交的 P5，差异区右上角出现“忽略空白”与“上下文 3”；切到只改缩进的文件，勾选后差异变为“忽略空白后没有文本内容差异”。
2. 把上下文改成 0 与 10，块头 `@@` 前后的上下文行数随之变化；返回列表再进入 P5，选项回到默认（不忽略空白、3 行）。
3. 打开一个 GBK 编码的文件，差异区上方出现黄色提示，文本仍尽量显示；换成 UTF-8 文件后提示消失。
4. 打开改动超过 5000 行的文件，差异区显示“差异较大（共 N 行），点击展开”，点击后展开且滚动流畅。
5. 快速在两个文件之间来回切换，第二次切换不再出现加载动画（命中内存缓存）。
6. 打开一个 GBK 文件让黄色提示出现，然后 `Alt+↑/↓` 切到“没有变更文件”的提交，或在文件过滤框里输入一段匹配不到的内容：
   黄色提示必须随差异区一起消失，不能残留。

## 已知限制

- **非 ASCII 路径回退分支的编码判定是整份补丁口径**（`GitService` 的 `includePaths = false` 分支）：
  路径含非 ASCII 且第一次读补丁没命中目标分段时，会改读整次提交的补丁，`nonUtf8` 因此变成
  “整份补丁里有没有坏字节”。若同一次提交还改了另一个 GBK 文件，目标文件会被连带提示编码异常（只是多一条黄色提示，
  文本显示不受影响）。要精确到单文件需要按 `diff --git` 分段切原始字节，而这条路径只在 pathspec 未命中时才会走到，
  暂不为此增加解码复杂度，已在代码里注明。
- **`-w` 下 `R`/`C` 的“无差异”文案仍是“内容未改动”**：重命名/复制伴随纯空白改动时，措辞略不精确，
  但面向初学者“内容未改动”比“忽略空白后没有文本差异”更易懂，保留现状。

## 设计文档

- §2.2.4 ④ 补充了 N 的口径（解析后实际显示的行数），⑤ 补充了“忽略空白后没有文本内容差异”的提示文案；
  其余实现与设计一致。
