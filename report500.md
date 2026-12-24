# AIReader Full 第六阶段最终独立源码复审报告

**EPUB 正式导入、重选章节、原子事务及资源生命周期专项核查**

复审日期：2026 年 12 月 24 日  
复审分支：`fulltest`  
复审性质：严格只读、独立源码复审

---

# 第一部分　最终结论

| 项目 | 结论 |
|---|---|
| **最终源码核查等级** | **B 级** |
| 6A 导入事务及资源基础 | 部分通过 |
| 6B 正式提取及切分 | 通过 |
| 6C 来源及重选章节 | 通过 |
| 6D 正式开放及回归 | 通过 |
| 新增 P0 | 0 |
| 新增 P1 | 0 |
| 新增 P2 | **1** |
| 新增 P3 | 0 |
| 15 项产品及业务决策 | 15 项通过 |
| 会话所有权 | 通过 |
| 串行访问及关闭等待 | 通过，未发现生产环境循环等待 |
| 三个打开许可 | 单个协调器内通过，应用全局上限存在遗漏 |
| 原子提交 | 通过 |
| 异步保护 | 通过 |
| 第四阶段冻结 | 完整保持 |
| 第五阶段保护 | 完整保持 |
| 两轮 CI 测试修复 | 合理，未削弱原有业务保护 |
| 最终成功 CI 一致性 | 已独立核实 |
| 是否需要额外源码修复 | 是，限 1 项局部资源管理问题 |
| 是否建议第六阶段冻结 | 暂缓，完成最小修复后冻结 |
| 是否需要必要人工补验 | 仅建议针对跨实例资源上限进行专项验证 |
| 是否建议进入第七阶段 | 完成上述修复及验证后进入 |

## 1.1 总体评价

第六阶段整体实现可靠。

正式 EPUB 导入已经形成完整的生产业务链路。真实正文提取、容量验证、强制切分、工作区替换确认、正式来源保留、重选章节及异步取消均具有明确的源码实现。

本轮重点核查的以下高风险问题均未发现充分的缺陷证据。

- 原文章在导入成功前被提前清空。
- 原分段在取消、失败后丢失。
- 正式选择被临时选择污染。
- 重选取消错误关闭正式 EPUB。
- 提取结果未经完整验证直接提交。
- 超长正文先进入单篇编辑器。
- 旧选择、旧提取或旧切分结果覆盖新事务。
- 同一会话并发访问造成关闭竞争。
- 生产环境存在与两轮 CI 相同的循环等待。
- 第四阶段解析器被修改。
- 第五阶段手势隔离及稳定 View ID 被破坏。

**本轮仅发现一项具有明确源码依据的 P2 问题。**

三个打开许可目前属于单个 `PendingEpubImport` 实例。Android 允许同一应用进程存在多个独立 `MainActivity` 实例，每个实例可以拥有独立的 `ReaderViewModel` 和许可池，因此应用实际打开的 EPUB 数量可以超过三个。

该问题不影响常规单窗口使用，也没有发现由此直接造成的正文损坏、错误关闭或永久资源泄漏。

建议进行一次最小范围专项修复，保留当前已经通过真机验收的导入、重选、切分和交互实现。

---

# 第二部分　实际核查基线

## 2.1 实际阅读资料

| 资料 | 核查情况 |
|---|---|
| `AGENTS.md` | 已完整阅读 |
| `requirements.md` | 已完整阅读，共 2,592 行、60,864 字节 |
| `report400.md` | 已完整阅读，包含两轮 CI 失败及最终修复说明 |
| `../report200.md` | 已找到并检查相关章节，属于较早的第五阶段复审报告 |
| `report150.md` | 当前目录未找到 |
| `report280.md` | 当前目录未找到 |
| `report-phase5.1-final.md` | 当前目录未找到 |
| 第四阶段历史资料 | Git 历史中存在相关开发报告 |
| 第六阶段独立完整开发报告 | 当前目录未找到 |

当前 `requirements.md` 是共 89 节的第六阶段独立源码复审任务书，未包含原始 114 节开发任务书全文。

本轮依据当前任务书明确列出的全部复审要求、15 项产品决策、实际 Git 历史、生产源码、测试及可访问 CI 证据进行判断。

未将早期 `report200.md` 所使用的 `47b0a87` 作为本轮差异起点。

## 2.2 Git 基线身份

| 阶段 | 实际 Commit SHA |
|---|---|
| 第四阶段冻结 | `41b6b48c485bbfa730d4198ac1092769de003825` |
| 第五阶段最终冻结 | `81333d31e846be54dfaf402d6ec4e90a34eb28b5` |
| 第六阶段原始开发 | `ba011898e651a928f63f384520a85bccbb7724de` |
| 第六阶段 CI 修复 | `d144abbe088193e67677716c0bdc0b74c0d98684` |
| 当前 HEAD | `d144abbe088193e67677716c0bdc0b74c0d98684` |
| 本地 `origin/fulltest` | `d144abbe088193e67677716c0bdc0b74c0d98684` |

实际提交关系为：

```text
81333d3  第五阶段最终冻结
    ↓
ba01189  第六阶段整体开发
    ↓
d144abb  两轮 CI 失败后的测试修复
```

两个第六阶段提交均为上述直接父子关系，中间不存在其他提交。

## 2.3 Git tree 核查

| 提交 | 实际 Git tree |
|---|---|
| 第五阶段冻结 | `8e5771f6d71778ffcba4aec5385dd6bfbd9b865a` |
| 第六阶段原始开发 | `b7aa4d50e76e22aef6b898db6f8a65e293e4bcf1` |
| 第六阶段最终提交 | `7ebb485d9c45f330636ec0abd5836c06c9a50f03` |

通过 GitHub 公共 API 独立读取了最终远端提交对应的 tree，与本地完全一致。

第五阶段冻结提交对应的 [GitHub Actions Run 51203395232](https://github.com/fate-think/AIReader/actions/runs/51203395232) 也已通过 API 核实为 `success`，提交身份正确。

## 2.4 工作区及暂存区

| 项目 | 实际结果 |
|---|---|
| 当前分支 | `fulltest` |
| 上游分支 | `origin/fulltest` |
| 本地领先 | 0 |
| 本地落后 | 0 |
| 已跟踪文件未暂存修改 | 无 |
| 暂存区修改 | 无 |
| 未跟踪文件 | `report400.md`、`requirements.md` |
| 本轮新增文件 | 无 |
| 本轮修改文件 | 无 |

**当前受跟踪源码与最终成功 CI 对应的源码完全一致。**

## 2.5 三个 Git Diff 范围

| 范围 | 实际差异 | 文件数 | 新增 | 删除 | `diff --check` |
|---|---|---:|---:|---:|---|
| A | `81333d3..ba01189` | 20 | 1,542 | 222 | 通过 |
| B | `ba01189..d144abb` | 2 | 14 | 6 | 通过 |
| C | `81333d3..d144abb` | 21 | 1,555 | 227 | 通过 |

三个范围均已实际检查。

其中范围 C 的累计净差异是本轮正式业务核查依据。

### 最终累计生产源码差异

生产源码目录为 `app/src/main/java/me/aireader/app/`。

| 文件 | 新增 | 删除 |
|---|---:|---:|
| `ArticleDocument.kt` | 3 | 0 |
| `ArticleSplitSheet.kt` | 85 | 30 |
| `DocumentImport.kt` | 40 | 11 |
| `DocumentImportUi.kt` | 31 | 5 |
| `EpubDocumentImport.kt` | 86 | 0 |
| `EpubSelectionSheet.kt` | 14 | 5 |
| `EpubSelectionState.kt` | 25 | 2 |
| `MainActivity.kt` | 44 | 29 |
| `PendingEpubImport.kt` | 199 | 69 |
| `ReaderViewModel.kt` | 267 | 60 |
| `SafDocumentReader.kt` | 15 | 7 |
| **合计** | **809** | **218** |

### 资源及测试差异

| 类别 | 文件数 | 新增 | 删除 |
|---|---:|---:|---:|
| 四套语言及 EPUB 资源 | 6 | 76 | 4 |
| JVM 及 Android 测试 | 4 | 670 | 5 |
| 生产 Kotlin 源码 | 11 | 809 | 218 |
| **累计** | **21** | **1,555** | **227** |

未发现依赖、Gradle 配置、Manifest、Actions 工作流或第四阶段解析器的第六阶段修改。

---

# 第三部分　15 项产品及业务决策

以下行号均以最终提交 `d144abb` 为准。

| 编号 | 产品决策 | 实际实现及源码依据 | 结论 |
|---|---|---|---|
| 01 | 正文切分 | `ArticleSplitSheet.kt:83–135` 使用公共 `SplitSettingsSheet` 和 `ArticleSplitter.split()` | 通过 |
| 02 | 重选正文整体替换 | `ReaderViewModel.kt:838–852、915–966` 重新提取并创建完整新文档 | 通过 |
| 03 | 成功导入后保留正式会话 | `EpubDocumentImport.kt:8–12、46–49`，`ReaderViewModel.kt:944–966` | 通过 |
| 04 | 相同章节选择禁用确认 | `EpubSelectionState.kt:146–149` 的 `matchesCommitted` 和 `canConfirm` | 通过 |
| 05 | 取消强制切分返回章节选择 | `ReaderViewModel.kt:746–756、792–801` | 通过 |
| 06 | EPUB 来源简洁状态条 | `DocumentImportUi.kt:56–76` 展示文件名、格式、编辑状态及重选入口 | 通过 |
| 07 | 建议切分区间允许直接导入 | `EpubSelectionState.kt:63–68`，`EpubSelectionSheet.kt:543–549`，`ReaderViewModel.kt:849–852` | 通过 |
| 08 | 重选恢复选择及展开状态并清空搜索 | `EpubSelectionState.kt:151–159` 的 `forReselection()` | 通过 |
| 09 | 取消切分释放临时全文及结果 | `ReaderViewModel.kt:746–756、792–801`，事务对象不保存全文 | 通过 |
| 10 | 取消替换确认返回上一步 | `ReaderViewModel.kt:736–744` 区分普通提取及切分结果 | 通过 |
| 11 | 相同选择显示提示并禁止确认 | `EpubSelectionSheet.kt:393–400、550`，协调器及事务再次拒绝 | 通过 |
| 12 | 来源失效保留正文并禁止重选 | `ReaderViewModel.kt:891–905`，`DocumentImportUi.kt:69–76` | 通过 |
| 13 | 手动删除全部正文保留会话 | `ArticleDocument.kt:26–37` 保留来源并标记编辑 | 通过 |
| 14 | 再次选择同一 EPUB 作为新事务 | `ReaderViewModel.kt:538–575`，`PendingEpubImport.kt:233–260` | 通过 |
| 15 | Debug 与 Release 统一正式开放 | `MainActivity.kt:297–325、744–754`，原 Debug 开关已删除 | 通过 |

**15 项产品决策全部获得实际源码支持。**

本轮 P2 问题属于应用级资源数量约束，不改变上述 15 项产品决策在常规阅读工作区中的实现结论。

---

# 第四部分　正文导入、切分及原子提交

## 4.1 文件导入入口

实际生产调用链为：

```text
MainActivity.launchDocumentPicker()
    ↓
ReaderViewModel.beginDocumentSelection()
    ↓
ActivityResultContracts.OpenDocument
    ↓
ReaderViewModel.completeDocumentSelection()
    ↓
SafDocumentReader.readImport()
    ↓
EpubImportSource.matches()
    ↓
EpubImportTransaction
    ↓
PendingEpubImport.open()
    ↓
AndroidEpubSource.open()
    ↓
EpubParser.openStream()
```

主要依据：

- `MainActivity.kt:297–330`
- `ReaderViewModel.kt:538–575、631–665`
- `SafDocumentReader.kt:22–29、43–72`
- `PendingEpubImport.kt:41–55、233–260`
- `epub/AndroidEpubSource.kt:21–57`

文件选择器实际包含：

```text
text/*
application/octet-stream
application/epub+zip
application/zip
```

EPUB 识别兼容 `.epub` 扩展名以及标准 MIME，且保留 TXT、MD、Markdown 扩展名的处理优先级。

普通 ZIP 文件不会因 ZIP MIME 就直接被当作有效 EPUB 正文。

实际格式验证继续由冻结解析器负责。

### SAF 安全性

- 限定 `content://`。
- 通过 `ContentResolver` 读取。
- 文件访问使用后台 IO。
- 保留取消信号及可中断读取。
- 不依赖用户文件真实路径。
- 未增加广泛存储权限。
- 不需要持久化原文件访问权限来维持已导入会话。

文件选择器的 `DiscardPickerResult` 状态继续保留。已取消选择器产生的迟到结果会先被消费，在此之前不会重新启动另一个文件选择器请求。

**核查结论：通过。**

## 4.2 正式确认契约

实际入口位于 `PendingEpubImport.kt:591–602`。

```kotlin
fun confirm(
    expected: EpubUnitSelection,
    receive: ((ConfirmedEpubSelection) -> Boolean)?
): Boolean
```

确认前检查：

1. 当前活动 `Slot` 存在。
2. 当前状态为 `Ready`。
3. 当前会话存在。
4. 会话目录仍然有效。
5. `view.canConfirm` 成立。
6. 当前实际选择等于调用方提交的 `expected`。

`EpubSelectionState.kt:146–149、225–228` 进一步要求：

- 目录已经验证。
- 没有正在处理的选择。
- 正文单元非空。
- 选择版本与目录版本一致。
- 合计统计对应当前选择。
- UTF-16 长度大于零。
- 完整性为 `COMPLETE`。
- 容量为 `FITS_EDITOR` 或 `NEEDS_SPLIT`。
- 重选时与正式选择不同。

确认后立即解除当前活动选择槽，并进入 `Idle`，原面板无法再次通过相同入口取得所有权。

`ReaderViewModel.kt:809–837` 还检查对应的 `EpubPending` 对象以及原工作区身份。

第五阶段确认保护得到保留。

## 4.3 真实正文提取与验证

实际调用链为：

```text
confirmEpubSelection()
    ↓
PendingEpubImport.confirm()
    ↓
EpubImportTransaction.accept()
    ↓
ConfirmedEpubSelection.extract()
    ↓
EpubImportSession.extract()
    ↓
SelectionBook.extractSelection()
    ↓
EpubBookSession.extractSelection()
    ↓
EpubImportTransaction.prepared()
    ↓
verifiedEpubText()
    ↓
进入替换或强制切分
```

关键依据：

- `ReaderViewModel.kt:830–864`
- `PendingEpubImport.kt:84–110、156–168`
- `EpubDocumentImport.kt:25–49、52–74`
- `epub/EpubModels.kt:132–164`
- `epub/EpubBookSession.kt:140–147、649–657、762–887`

`verifiedEpubText()` 确实位于真实生产路径。

| 验证项目 | 实际保护 |
|---|---|
| 会话身份 | 比较真实会话对象，检查会话关闭状态 |
| 目录版本 | 提取前后均执行 `requireCurrent()` |
| 正式选择 | 比较 `actual.request` 与确认统计的 `request` |
| 实际正文范围 | 比较 `actual.slices` 与 `statistics.slices` |
| 正文完整性 | 要求 `COMPLETE` |
| 空正文 | 拒绝零长度及 `NO_TEXT` |
| 实际 UTF-16 长度 | `completeText` 自身校验真实字符串长度 |
| 显示字符数 | 与实际字符串及统计长度交叉检查 |
| 总导入容量 | `DocumentCapacity.fitsDocument()` |
| 单篇容量 | 根据真实提取文本重新判断 |
| 统计一致性 | 比较完整 `EpubTextLength` 和容量分类 |

冻结解析器 `EpubBookSession.kt:884` 实际使用：

```kotlin
EpubTextLength(count, count)
```

其计数过程包含提取时插入的分隔符，并使用 UTF-16 长度。

因此当前验证方法与冻结解析器的真实计数契约一致。

未发现使用可能不完整的普通 `text` 绕过 `completeText`，也未发现静默截断、简单累加章节字数或提取不一致后继续提交的生产路径。

**核查结论：通过。**

## 4.4 容量边界

`DocumentImport.kt:34–44` 定义统一容量标准。

| 实际 UTF-16 长度 | 实际行为 | 结论 |
|---:|---|---|
| 0 | 拒绝确认或提取提交 | 通过 |
| 1 | 普通导入 | 通过 |
| 20,000 | 普通导入 | 通过 |
| 20,001 | 显示建议切分，允许直接导入 | 通过 |
| 65,536 | 允许单篇导入 | 通过 |
| 65,537 | 强制切分 | 通过 |
| 2,000,000 | 允许进入强制切分 | 通过 |
| 2,000,001 | 拒绝导入 | 通过 |

EPUB 在建议切分区间沿用章节选择面板中的已有提示。

`ReaderViewModel.kt:849–852` 根据真实正文是否符合单篇编辑器容量决定进入普通替换或强制切分。

未发现将显示字数用于替代真实容量判断的新增错误。

## 4.5 无损切分

实际复用以下已有机制：

- `ArticleSplitter.split()`
- `SplitMode.COUNT`
- `SplitMode.TARGET_LENGTH`
- `SplitSettingsSheet`
- `ArticleSplitResult`
- `ArticleDocument.fromSplit()`
- `DocumentCapacity.oversizedPart()`

原有 `ArticleSplitter.kt` 在第六阶段没有修改。

`ArticleSplitter.MAX_PARTS` 保持为 4,096。

### 正式提交前的追加验证

`EpubDocumentImport.kt:76–86`：

```kotlin
internal fun ArticleSplitResult.matchesImportedText(
    text: String,
    checkCancelled: () -> Unit
): Boolean
```

实际验证包括：

- 总长度一致。
- 分段数量在 2 至 4,096 之间。
- 各分段非空白。
- 每段符合单篇容量。
- 按原始顺序逐段执行 `regionMatches()`。
- 最终偏移量等于原文完整长度。

`ReaderViewModel.kt:679–705` 在 `Dispatchers.Default` 上调用上述函数。

只有验证成功才能创建正式候选分段文章。

`ArticleDocument.kt:67–68` 将新文档索引设置为零，并生成新的文档身份和编辑器身份。

超长正文始终保存在临时导入状态中，没有发现先写入单篇正式编辑器再切分的路径。

**核查结论：通过。**

## 4.6 切分取消与回退

| 操作 | 实际处理 |
|---|---|
| 取消切分计算 | `SplitSettings.cancelCalculation()` 清除计算结果，保留切分设置及临时全文 |
| 重新计算 | 产生新的 `revision` 并重新运行预览 |
| 取消最终无损验证 | 返回切分设置，取消验证 Job |
| 取消切分设置 | 返回章节选择，恢复本次选择快照 |
| 取消切分后的替换确认 | 返回原切分设置并保留有效预览 |
| 取消普通正文替换确认 | 返回章节选择 |
| 取消整个导入 | 清理临时事务及相应资源 |

主要依据：

- `ArticleSplitSheet.kt:39–75、115–145、205–214`
- `ReaderViewModel.kt:736–781、792–801`
- `DocumentImport.kt:75–96`

`EpubImportTransaction` 本身不保存提取全文或切分预览。

返回章节选择后，ViewModel 不再通过当前事务状态持有原 `PreparedDocument` 和切分结果。已启动的后台任务在取消退出过程中可能短暂持有引用，未发现长期保留失效全文的明确路径。

此处只能确认引用生命周期设计，无法通过静态复审证明具体设备上的垃圾回收时间。

## 4.7 原工作区替换保护

核心函数为 `ReaderViewModel.kt:707–728` 的 `offerDocumentReplacement()`。

| 原工作区状态 | EPUB 导入保护 |
|---|---|
| 原文章非空 | 要求确认 |
| 原文章已分段 | 要求确认 |
| 当前段为空但其他段存在 | 通过 `expected.segmented` 保护 |
| 原文章已编辑且当前为空 | 通过来源 `edited` 保护 |
| 已编辑且已经分段 | 要求确认 |
| 存在 Markdown 内容 | 要求确认 |
| 存在思考内容 | 要求确认 |
| 存在完成报告标记 | 要求确认 |
| 工作区为空且无关联结果 | 可直接提交 |

对 EPUB 替换场景，源码使用全部文档的 `totalLength`，并检查原来源编辑状态。

替换确认对话框同时说明阅读结果及关联追问入口将被清除，已保存历史继续保留。

同一次实际替换只需经过一次对应的替换授权。

## 4.8 工作区修订保护

文章修订采用不可变 `ArticleDocument` 对象身份。

`ArticleDocument.kt:26–63` 的以下操作都会生成新文档对象：

- 编辑正文。
- 切换分段。
- 切分或重新切分。
- 恢复全文。
- 更新来源状态。

Markdown 修订采用独立 `markdownRevision`。

| 内容变化入口 | 源码位置 |
|---|---|
| 手动编辑 Markdown | `ReaderViewModel.kt:391–397` |
| 开始正式 AI 阅读 | `ReaderViewModel.kt:419–432` |
| 清空 Markdown | `ReaderViewModel.kt:527–536` |
| 正式替换工作区 | `ReaderViewModel.kt:944–965` |

正式目标使用：

```kotlin
DocumentImportTarget(
    expected,
    markdownRevision
)
```

提交检查位于 `ReaderViewModel.kt:907–925`。

其核心条件包括：

```kotlin
current.document === expected
markdownRevision === target.markdownRevision
```

同时拒绝正在阅读的工作区。

AI 阅读在真正启动前会取消临时导入事务，流式生成期间也无法开始新的文档导入。

阅读结果的单纯预览模式切换不改变正文内容，因此不参与 Markdown 内容修订。

没有发现陈旧授权能够自动覆盖后来文章编辑或 Markdown 修改的明确生产路径。

## 4.9 正式原子提交

核心调用链为：

```text
offerDocumentReplacement()
    ↓
必要时等待 Confirming
    ↓
commitDocumentImport()
    ↓
epub.committed()
    ↓
replaceReadingWorkspace()
    ↓
发布一次新的 ReaderState
    ↓
释放已被替换的旧会话
    ↓
发送成功反馈
```

`ReaderViewModel.kt:915–966` 在正式提交前重新检查：

- 工作区身份。
- Markdown 修订。
- 阅读活动状态。
- EPUB 会话有效性。
- 重选时原正式来源对象身份。

提交过程中一致处理：

| 正式字段 | 处理结果 |
|---|---|
| 文章正文 | 替换 |
| 全部分段 | 替换 |
| 当前分段 | 新文档从第一段开始 |
| 来源 | 更新 |
| 编辑状态 | 重置 |
| `editorKey` | 更新 |
| 正式 EPUB 选择 | 更新 |
| 正式 EPUB 会话 | 更新或保留对应会话 |
| Markdown | 清空 |
| 阅读报告关联 | 清空 |
| 追问来源 | 清空 |
| 旧阅读请求身份 | 失效 |
| 导入事务 | 返回空闲 |
| 已保存 Room 历史 | 保留 |

`committedEpub` 属于 ViewModel 私有状态，在主线程同步提交区内更新。

随后通过一次 `_state.value` 赋值发布新工作区。该区间没有解析、提取、切分或其他需要长时间挂起的工作。

旧正式会话在新状态发布之后才启动释放。

在现有 Main 线程调用约束下，未发现可观察到新文章仍关联旧正式选择的中间状态。

**正式工作区原子提交核查通过。**

---

# 第五部分　重选章节及正式快照

## 5.1 来源状态条

`DocumentImport.kt:12–22` 为来源模型增加：

```kotlin
epubVersion
epubAvailable
```

配合已有的文件名、格式、URI 和 `edited` 字段，足以描述正式来源。

`DocumentImportUi.kt:56–89` 将 EPUB 分支与普通文档编码操作分离。

EPUB 状态条实际展示文件名、EPUB 格式、已编辑状态、重选章节入口，以及失效时的说明。

未向 EPUB 展示编码切换操作。

TXT 和 Markdown 仍走既有编码分支。

## 5.2 正式重选入口

`ReaderViewModel.kt:783–801`：

```kotlin
beginEpubReselection(expected)
```

实际检查：

- 当前文档对象身份。
- 正式来源是否存在。
- 当前导入是否忙碌。
- 当前阅读是否活动。
- 来源是否允许重选。
- 来源版本是否与正式快照一致。

随后创建包含 `previous` 的新事务，调用 `epubImport.resume()`。

此路径没有重新打开文件选择器、读取原始 SAF URI 或重新创建 EPUB 解析会话。

## 5.3 正式快照与临时快照

| 状态内容 | 正式重选恢复 | 同一事务回退 |
|---|---|---|
| 版本化正文单元集合 | 保留 | 保留 |
| 父级本级正文事实 | 保留 | 保留 |
| 补充正文 | 保留 | 保留 |
| 合计统计 | 保留 | 保留 |
| 展开状态 | 保留 | 保留 |
| 搜索词 | 清空 | 保留 |
| 仅看已选 | 关闭 | 保留 |
| 滚动位置 | 重置 | 保留已记录位置 |
| 已失效统计任务 | 不恢复 | 不恢复 |
| 正在扫描标记 | 重置 | 重置 |
| 旧 Job 或 Scope | 不保存 | 不保存 |

源码依据为 `EpubSelectionState.kt:120–159`。

`forReturn()` 保留本次有效数据，清除运行态字段。

`forReselection()` 在此基础上清空查询条件、恢复默认筛选状态并设置：

```kotlin
committed = selected
```

`EpubImportTransaction.committed()` 只有在正式提交路径才会构造新的 `CommittedEpubSource`。

因此，取消整个重选事务后，下次使用的仍是上一次正式成功提交的快照。

## 5.4 可变集合共享检查

冻结解析器 `EpubModels.kt:132–142` 在构造 `EpubUnitSelection` 时对正文单元集合执行不可变复制。

选择计划使用新的集合、数组副本或新状态对象更新。

正式快照与临时快照之间确实共享部分只读数据，例如目录索引和已经取得的统计事实。

实际修改路径采用：

- `copy()`
- 集合加减运算
- 临时可变副本
- 新的 `EpubUnitSelection`

未发现临时选择直接修改正式快照集合的生产调用。

## 5.5 父级本级正文及补充正文

正式恢复依赖已有可靠事实：

- `own`
- `selected.unitIds`
- `supplements`
- `expanded`
- `statistics`
- `total`

`EpubDirectoryProjection` 根据实际可用单元及选择集合计算父级三态。

补充正文保持独立的版本化单元 ID。

没有通过标题、父级 UI 勾选状态、章节数量或字数推测正式正文归属。

不会因父级目录没有完全展开而重新构造不完整正式选择。

## 5.6 相同选择双层拒绝

实际存在三层有效保护。

| 层级 | 源码 | 保护 |
|---|---|---|
| UI | `EpubSelectionSheet.kt:393–400、550` | 禁用按钮并显示简短提示 |
| 协调器 | `PendingEpubImport.kt:591–595` | 再次检查 `canConfirm` |
| 事务 | `EpubDocumentImport.kt:25–27` | 拒绝与原正式集合相同的选择 |

`EpubUnitSelection.equals()` 同时比较目录版本和正文单元集合。

目录版本包含会话 UUID 与 revision。

不同正文集合即使最终文本相同，仍会按不同选择处理。

修改后恢复原集合，也会重新禁止确认。

## 5.7 已编辑及手动删空

`ArticleDocument.kt:26–37` 在正文发生变化时：

- 保留原文档来源。
- 设置 `edited = true`。
- 保留当前文档会话关联。

用户将正文全部手动删除时仍然保留 EPUB 来源和正式会话。

普通切分、重新切分、切换分段及恢复全文继续使用当前正式文档中的实际内容。

`ArticleDocument.restore()` 继续执行编辑器容量和可用内存检查。

没有发现重新读取原 EPUB 覆盖用户手动编辑的路径。

## 5.8 来源失效

`ReaderViewModel.kt:891–905` 的 `failEpubSession()` 对正式来源失效进行处理。

其行为包括：

1. 结束当前临时事务。
2. 验证失效目标仍为原正式来源。
3. 解除正式会话关联。
4. 启动会话释放。
5. 通过 `withDocumentSource()` 保留文章及分段。
6. 将 `epubAvailable` 设置为 `false`。

原 `editorKey`、正文、索引及已编辑状态得到保留。

普通可恢复提取错误会返回章节选择并显示错误，`CLOSED`、`STALE_SELECTION` 或实际版本失效才进入不可恢复路径。

**重选及快照核查通过。**

---

# 第六部分　资源所有权及生命周期专项核查

## 6.1 实际所有权链路

本部分为本轮重点。

实际生产资源交接为：

```text
AndroidEpubSource
    ↓
EpubParser.openStream()
    ↓
EpubBookSession
    ↓
SelectionBook
    ↓
EpubImportSession
    ↓
PendingEpubImport.Slot
    ↓
ConfirmedEpubSelection
    ↓
EpubImportTransaction
    ↓
CommittedEpubSource
    ↓
ReaderViewModel
```

不同阶段实际所有权如下。

| 阶段 | 最终关闭责任 |
|---|---|
| 文件打开尚未返回 | Android 适配器及冻结解析器 |
| 打开成功但尚未登记 | `unclaimed` 保护路径 |
| 首次章节选择 | 拥有会话的 `Slot` |
| 正式确认交接 | `ConfirmedEpubSelection` |
| 首次确认已接收 | `EpubImportTransaction` |
| 正式导入成功 | `CommittedEpubSource` |
| 正式重选 | 原正式持有者继续拥有会话 |
| 临时返回章节选择 | 事务或原正式持有者继续拥有会话 |
| 正式来源解除 | `EpubImportSession.release()` |

## 6.2 确认接收与所有权交接

关键实现：

- `PendingEpubImport.kt:84–110`
- `PendingEpubImport.kt:589–604`
- `EpubDocumentImport.kt:25–38`
- `ReaderViewModel.kt:817–835`

处理顺序为：

1. 协调器验证确认条件。
2. `takeSession()` 解除当前槽。
3. 构造 `ConfirmedEpubSelection`。
4. 同步调用接收方。
5. 接收成功后设置 `accepted`。
6. 事务执行 `takeOwnership()`。
7. 开始正式正文提取。

`takeOwnership()` 依赖：

```kotlin
accepted && owner.compareAndSet(true, false)
```

实际生产接收回调在返回成功之前仅检查 `canAccept()` 并保存候选引用，不会提前取得最终关闭权。

因此接收方拒绝、缺失或抛出普通异常时，原确认结果仍能正确释放自己拥有的会话。

确认成功后，事务已经接管首次导入会话，后续提取的 `finally { confirmed.release() }` 不会误关闭该会话。

**未发现所有权已经转移却又返回失败的生产路径。**

## 6.3 首次导入与重选取消

| 操作 | 实际资源结果 | 结论 |
|---|---|---|
| 首次打开期间取消 | 未登记资源从 `finally` 关闭 | 通过 |
| 首次选择期间取消 | 拥有会话的槽释放 | 通过 |
| 首次确认后取消整个导入 | 临时事务释放 | 通过 |
| 首次取消强制切分 | 保留事务会话 | 通过 |
| 重选面板取消 | 解除借用槽，保留正式会话 | 通过 |
| 重选提取取消 | 等待提取退出后恢复选择 | 通过 |
| 重选普通失败 | 保留有效正式来源 | 通过 |
| 重选成功 | 同一正式会话继续保留 | 通过 |
| 来源确认不可恢复失效 | 释放对应正式会话 | 通过 |

`PendingEpubImport.resume()` 创建：

```kotlin
Slot(source, ownsSession = false)
```

`detach()` 仅在 `slot.ownsSession` 为真时关闭对应资源。

`ReaderViewModel.cancelDocumentImport()` 也只在 `epub.previous == null` 时额外释放事务拥有的会话。

这两处条件共同区分首次导入和正式重选。

## 6.4 同一会话串行访问

`PendingEpubImport.kt:113–180` 的 `EpubImportSession` 是新增资源访问保护核心。

内部包含：

```kotlin
private val access = Mutex()
private val closing = AtomicBoolean()
```

以下工作统一经过 `useBook()` 或同一访问锁：

| 会话操作 | 串行保护 |
|---|---|
| 目录验证 | 有 |
| 恢复会话前检查 | 有 |
| 正文证明 | 有 |
| 浏览统计 | 有 |
| 正式合计 | 有 |
| 补充正文扫描 | 有 |
| 正式提取 | 有 |
| 实际关闭 | 有 |

尤其是正文证明和浏览统计可能包含多个冻结解析器调用，外层互斥覆盖整个应用操作。

这能够防止正式提取插入一组尚未退出的旧证明任务中间。

冻结解析器内部仍保留自身的 `mutex` 和 `closeLock`。

实际锁关系为：

```text
应用层 access
    ↓
解析器内部 mutex
    ↓
必要的短期 closeLock
```

未发现解析器持有内部锁后反向等待应用层 `access` 的调用路径。

## 6.5 取消提取与安全交接

`ReaderViewModel.kt:868–889`：

```kotlin
val extracting = documentImportJob
val waiting = DocumentImportState.EpubExtracting(
    operation.transaction,
    cancelling = true
)
updateDocumentImport(waiting)
extracting?.cancel()
```

随后创建新的等待任务：

```kotlin
extracting?.join()
```

只有当前状态仍然是该 `waiting` 对象，才恢复章节选择。

因此：

- 取消立即使原提取操作身份失效。
- 等待任务与旧提取任务是不同 Job。
- 等待期间没有占用 EPUB 访问锁。
- 旧提取不能自行恢复已经失效的面板。
- 取消期间结束整个事务会使等待任务同样失效。

`resume()` 还会执行 `session.awaitCurrent()`。

这进一步保证旧访问退出后，新选择面板才取得有效会话访问条件。

未发现等待自身 Job 或持锁等待自身退出的问题。

## 6.6 实际关闭及幂等

`PendingEpubImport.kt:170–179`：

```kotlin
if (!closing.compareAndSet(false, true)) return
withContext(NonCancellable) {
    try {
        access.withLock { closeBook(book, io) }
    } finally {
        returnPermit()
    }
}
```

实际关闭具有以下保护：

1. 原子设置关闭状态。
2. 后续新访问被拒绝。
3. 等待正在进行的访问退出。
4. 使用后台 IO 关闭底层书籍。
5. 关闭过程结束后归还许可。

`closeBook()` 位于 `PendingEpubImport.kt:820–822`，使用不可取消后台上下文。

底层 `EpubBookSession.close()` 位于 `epub/EpubBookSession.kt:169–180`，具有自己的同步及关闭幂等保护。

`EpubArchive.kt:74–76` 在 ZIP 关闭的 `finally` 中释放所拥有的临时文件。

`EpubCache.release()` 仅处理由解析器登记的临时副本。

未发现删除用户原始 EPUB 的生产路径。

### 关闭异常

关闭异常不会回滚已经正式提交的新文章，也不会跳过外层许可归还。

需要保留证据边界。源码可以保证执行一次关闭尝试和必要的状态清理，无法保证操作系统发生异常时所有底层文件删除都必然成功。

当前没有实际持续泄漏证据。

## 6.7 已取消作用域中的清理

`PendingEpubImport.kt:349–352`：

```kotlin
scope.launch(start = CoroutineStart.UNDISPATCHED) {
    withContext(NonCancellable) {
        action()
    }
}
```

该路径与普通默认启动的协程存在重要区别。

项目使用 `kotlinx-coroutines-android:1.10.2`。

已核查对应版本的 [CoroutineStart.kt 官方源码](https://github.com/Kotlin/kotlinx.coroutines/blob/1.10.2/kotlinx-coroutines-core/common/src/CoroutineStart.kt)，`UNDISPATCHED` 能够在所属作用域已经取消时进入协程体。

进入后，资源清理被放入 `NonCancellable` 上下文。

因此 ViewModel 作用域先被取消，再执行 `onCleared()`，仍具有启动必要清理工作的有效机制。

在应用进程继续存活、调度器能够正常执行且底层操作最终返回的条件下，未发现清理任务因作用域取消而永久无法执行的问题。

## 6.8 三个打开许可

### 单个协调器内的获取及归还

`PendingEpubImport.kt:228–260`：

```kotlin
private val openPermits = Semaphore(3)
```

实际生命周期如下。

| 情况 | 许可处理 |
|---|---|
| 等待许可期间取消 | 协程信号量取消机制处理 |
| 已获得许可，打开失败 | 外层 `finally` 归还 |
| 已打开但尚未登记即取消 | `unclaimed` 先关闭，随后归还 |
| 已登记后目录验证失败 | 会话释放路径归还 |
| 正式导入成功 | 正式会话继续持有 |
| 重选 | 复用原许可 |
| 取消切分返回选择 | 沿用原许可 |
| 正式会话被替换 | 旧会话关闭后归还 |
| 重复释放 | 原子关闭保护阻止重复归还 |
| 关闭抛出异常 | `finally` 确保归还 |

已核查项目对应版本的 [Semaphore.kt 官方源码](https://github.com/Kotlin/kotlinx.coroutines/blob/1.10.2/kotlinx-coroutines-core/common/src/sync/Semaphore.kt)。

挂起获取许可期间发生取消时，协程信号量具备取消保护。即使许可已经分配但挂起恢复被取消，也有相应的许可恢复机制。

成功获得许可后，应用程序自己的 `try/finally` 负责尚未完成交接的资源。

没有发现单个协调器内部许可提前归还、重复归还或异常遗漏归还的问题。

### 应用级数量上限

**本项部分通过。**

`openPermits` 是实例属性。

一个 `PendingEpubImport` 拥有一个独立的 `Semaphore(3)`。

由于 `ReaderViewModel` 可以存在多个独立实例，当前实现不能保证整个应用进程始终最多持有三个实际打开许可。

具体证据见第十部分 `F6-01`。

## 6.9 五个快速连续操作场景

| 场景 | 静态时序核查 | 结论 |
|---|---|---|
| A 正式来源存在，取消 B 后立即打开 C | A 持有正式许可，B 等待关闭，C 可取得剩余许可 | 通过 |
| A 重选提取未退出，结束重选后导入 B | A 保留正式所有权，旧提取失去事务身份，B 独立打开 | 通过 |
| B 正在目录验证时真实离页 | 解除旧槽，取消验证，关闭等待其退出 | 通过 |
| 旧任务退出期间销毁 ViewModel | `onCleared()` 解除临时和正式资源，后台继续清理 | 通过 |
| 已取得许可但会话尚未登记时取消 | `unclaimed` 及双层 `finally` 处理 | 通过 |

上述结论适用于同一个阅读协调器。

跨独立 ViewModel 的累计资源数量存在第十部分所列问题。

## 6.10 生产环境循环等待专项结论

| 待核查等待关系 | 实际判断 |
|---|---|
| 持有访问锁的工作等待关闭 | 未发现 |
| 关闭等待正在反向等待关闭的工作 | 未发现 |
| 取消提取等待自身 Job | 未发现 |
| 旧选择尚未退出即并行提取 | 访问锁阻止并行执行 |
| 提取尚未退出即恢复新访问 | `join()` 和 `awaitCurrent()` 保护 |
| 关闭占用旧任务唯一执行线程 | 未发现此类阻塞式等待 |
| 新许可与旧关闭互相等待 | 旧关闭不需要取得新许可 |
| Main 线程阻塞等待 Main 恢复 | 实际为协程挂起 |
| 已取消作用域无法清理 | `UNDISPATCHED` 与 `NonCancellable` 保护 |
| 异常遗留访问锁 | `withLock` 负责释放 |

**未发现生产环境可达的内部死锁或永久循环依赖。**

外部 SAF 提供者本身长期不响应、操作系统文件读写异常等情况无法由本轮静态核查完全排除，属于后续真实环境测试范围。

## 6.11 正式会话保留及释放边界

| 操作 | 正式会话 |
|---|---|
| 编辑正文 | 保留 |
| 手动删空正文 | 保留 |
| 切换分段 | 保留 |
| 普通切分 | 保留 |
| 重新切分 | 保留 |
| 恢复全文 | 保留 |
| 开始 AI 阅读 | 保留 |
| 基于本文对话 | 保留 |
| 全新对话 | 保留 |
| 历史及设置页面切换 | 保留 |
| 应用进入后台 | 保留 |
| 普通 Activity 配置重建 | 保留 |
| 重选取消 | 保留 |
| 新文件导入失败 | 保留 |
| 重选成功 | 保留同一个正式会话 |
| 新 EPUB 正式替换 | 释放旧会话 |
| TXT、Markdown 正式替换 | 释放旧会话 |
| 剪贴板正式替换 | 释放旧会话 |
| 正式清空整个文档 | 释放 |
| 来源确认不可恢复失效 | 释放 |
| ViewModel 最终销毁 | 释放 |

关键释放入口：

- `ReaderViewModel.kt:334–341`
- `ReaderViewModel.kt:759–781`
- `ReaderViewModel.kt:891–905`
- `ReaderViewModel.kt:935–966`
- `ReaderViewModel.kt:1223–1231`

没有发现普通文章操作误释放正式 EPUB 会话的明确路径。

## 6.12 配置重建、真实离页及进程死亡

| 生命周期事件 | 实际处理 |
|---|---|
| Activity 配置重建 | ViewModel 保留已有正式会话及有效事务 |
| 阅读工作区真实离页 | 取消临时事务，正式来源继续保留 |
| App 暂时进入后台 | 未发现无条件关闭正式会话 |
| ViewModel 最终销毁 | 结束临时事务并释放正式会话 |
| App 进程死亡 | 内存状态失效，不能承诺执行协程清理回调 |

冻结解析器已有过期临时文件清理机制。

`EpubArchive.kt:161–190` 在后续缓存创建时检查过期、非活动的临时文件。

本轮未要求新增进程死亡后的正式文章持久化恢复能力。

---

# 第七部分　异步竞争保护

## 7.1 四层身份保护

| 层级 | 实际身份 | 关键检查位置 |
|---|---|---|
| 导入事务 | `DocumentImportState` 对象身份及事务引用 | `ReaderViewModel.kt:637、680、731、804、810` |
| 工作区 | `ArticleDocument` 对象及 `markdownRevision` | `ReaderViewModel.kt:907–925` |
| EPUB 会话及目录 | `EpubImportSession`、UUID、revision | `PendingEpubImport.kt:125–133、156–167` |
| 当前异步操作 | `Slot`、`Running`、`Work`、提取 operation、切分 revision | `PendingEpubImport.kt:545–558、606–645、706–714` |

这些检查覆盖了任务启动和结果应用两个阶段。

## 7.2 相同选择不同提取请求

静态推演如下。

```text
A1 开始提取
    ↓
用户取消
    ↓
当前状态替换为独立 waiting 对象
    ↓
A1 失去结果应用资格
    ↓
等待 A1 实际退出
    ↓
恢复原选择
    ↓
相同选择重新确认
    ↓
建立新的 A2 operation
```

`ReaderViewModel.kt:842、857、869、876` 使用操作对象身份判断。

即使 A1 与 A2 的 `EpubUnitSelection` 完全相同，A1 仍然无法凭借选择集合相等进入 A2 的提交路径。

旧取消回调也无法取消新的提取操作。

## 7.3 切分参数变化与迟到结果

`ArticleSplitSheet.kt:39–75` 中 `SplitSettings` 为每次参数变化创建新的 `revision`。

预览结果应用前检查：

```kotlin
settings.revision === revision
```

确认按钮再次检查当前预览对象和修订。

ViewModel 还会验证：

```kotlin
settings.preview === split
```

正式无损验证完成后检查当前 `validation` 操作身份。

参数 A → B → A 的变化仍产生不同修订，旧 A 计算结果不能仅凭参数相同覆盖新 A。

## 7.4 面板迟到回调

- 章节面板由 `key(pendingEpub)` 区分事务。
- 确认及取消入口检查 `EpubPending` 对象身份。
- 重选来源入口检查当前文档及正式版本。
- 滚动位置和延迟可见行更新使用 `presentation` 身份。
- 替换确认使用独立 `Confirming` 对象。
- 同一确认对象重复提交时，第一次成功后当前状态已经改变。

普通同步按钮及搜索输入仍依赖 Compose 原有组合生命周期和主线程事件派发。未发现第六阶段新增的可达迟到事件污染路径。

## 7.5 真实离页及互斥操作

`MainActivity.kt:294–307、590` 在阅读工作区真实离页时取消导入。

此外：

- 真正开始 AI 阅读前取消导入。
- 清空文章时取消导入。
- 剪贴板正式替换时取消导入。
- 文件选择器通过 `busy` 阻止重复启动。
- 来源重选同样检查 `busy`。

旧异步操作在应用结果时继续比较原操作身份。

未发现已结束事务重新弹出章节、切分或确认面板的明确路径。

## 7.6 成功反馈

`ReaderViewModel.kt:926–927` 先执行正式工作区替换，再发送 `DocumentImportNotice`。

`MainActivity.kt:308–320` 消费一次性通知并调用现有胶囊反馈。

已删除旧 Debug 确认成功反馈路径。

未发现单纯完成章节选择、恢复面板、配置重建或普通重组触发虚假正式导入成功提示的问题。

**异步竞争保护核查通过。**

---

# 第八部分　CI 测试修复及测试覆盖

## 8.1 四个阶段测试声明独立统计

通过对各指定提交的 `app/src/test` 和 `app/src/androidTest` 执行静态 `@Test` 声明统计，获得以下结果。

| 基线 | JVM 测试声明 | Android 设备测试声明 |
|---|---:|---:|
| 第四阶段冻结 `41b6b48` | 280 | 30 |
| 第五阶段冻结 `81333d3` | 347 | 34 |
| 第六阶段原始 `ba01189` | 353 | 40 |
| 第六阶段最终 `d144abb` | **353** | **40** |

与任务书记录完全一致。

进一步比较第四阶段至当前最终提交的两个测试目录，实际文件差异全部为新增文件。

**原有 280 项 JVM 基线测试所在文件没有被修改。**

原有 30 项 Android 设备测试所在文件同样没有被修改。

## 8.2 CI 修复实际差异

范围：

```text
ba011898e651a928f63f384520a85bccbb7724de
..
d144abbe088193e67677716c0bdc0b74c0d98684
```

实际只涉及：

| 文件 | 新增 | 删除 |
|---|---:|---:|
| `EpubDocumentImportTest.kt` | 1 | 1 |
| `EpubSchedulingLifecycleTest.kt` | 13 | 5 |
| **合计** | **14** | **6** |

确认不存在：

- 生产源码修改。
- Actions 工作流修改。
- 依赖修改。
- 资源修改。
- 删除测试。
- 跳过失败测试。
- 增加超时时间掩盖失败。
- 移除核心业务断言。

## 8.3 第一项失败测试

### `finalSplitMustRespectCapacityAndReconstructEveryUtf16UnitInOrder`

文件为 `EpubDocumentImportTest.kt:56–65`。

原测试数据是：

```kotlin
("第一段。\n\n第二段😀\r\n").repeat(6000)
```

每个重复单元包含 13 个 UTF-16 单元。

完整正文长度为 78,000。

目标长度设为 10,000 时，现有切分算法确定 8 段，每段理想长度为 9,750。

而：

```text
9,750 = 13 × 750
```

因此原测试数据确实允许每个切分结果都由同样数量的重复单元构成。

即使反转分段，重构的全文仍然可能完全相同。

原错误顺序断言使用了无法有效区分顺序的数据。

最终修复加入：

```kotlin
"唯一开头。\n\n" + ...
```

首段具有唯一前缀，反转后该标记不再处于原文开头。

修复后仍保留：

- 正确拼接通过断言。
- 第一段索引为零断言。
- 反转顺序拒绝断言。
- 超过 65,536 单元拒绝断言。
- 仅有一个分段拒绝断言。

实际调用正式生产验证函数 `matchesImportedText()`。

**结论：原失败原因成立，修复合理。**

## 8.4 第二项失败测试

### `replacingReadyBookDuringProofClosesOnlyOldBookAndRejectsLateResult`

文件为 `EpubSchedulingLifecycleTest.kt:268–294`。

原测试使用 `PausedUnits` 人为暂停旧证明工作。

`EpubChoiceRecoveryTest.kt:422–429` 中暂停机制使用不可取消上下文等待测试主动放行。

原时序为：

```text
旧正文证明取得访问锁
    ↓
测试暂停旧证明
    ↓
打开新书
    ↓
旧书关闭等待访问锁
    ↓
测试等待旧书关闭
    ↓
测试原计划在关闭后放行旧证明
```

形成测试内部循环等待。

最终修复后的时序为：

1. 确认新书可以进入 Ready。
2. 断言旧书尚未关闭。
3. 在新书选择章节并取得有效合计。
4. 主动放行旧证明。
5. 等待旧书关闭。
6. 验证新选择保持不变。
7. 断言旧书只关闭一次。
8. 断言新书没有被关闭。

新增断言实际增强了旧资源关闭时序及迟到结果保护。

生产代码不存在 `PausedUnits.finish.await()` 这种由等待关闭的一方控制的人工放行依赖。

**结论：原失败原因成立，修复合理，未发现相同生产死锁。**

## 8.5 第三项失败测试

### `cancellingOwningScopeDuringValidationCleansRegisteredBookExactlyOnce`

文件为 `EpubSchedulingLifecycleTest.kt:336–367`。

原目录验证使用：

```kotlin
withContext(NonCancellable) {
    returnValidation.await()
}
```

验证尚未退出时仍持有会话访问锁。

原测试取消 owner 后先等待实际关闭，再放行目录验证，因此同样产生人工循环等待。

修复后的行为为：

- 取消 owner。
- 等待协调器进入 `Idle`。
- 断言实际关闭次数为零。
- 放行仍在执行的目录验证。
- 等待底层关闭完成。
- 等待 owner 退出。
- 再次验证 `Idle`。
- 再次调用取消并确认关闭次数仍为一次。

该测试明确区分了业务身份失效和底层资源完成关闭两个时刻。

**结论：修复正确，原保护保持，并增加了关闭时序验证。**

## 8.6 六项新增 JVM 测试

| 测试 | 实际保护 |
|---|---|
| `validatesActualUtf16CapacityAtEveryBoundary` | UTF-16、建议切分、单篇上限、总容量 |
| `rejectsEmptyIncompleteAndUnverifiedExtraction` | 空正文、不完整、长度、显示计数、选择及版本不一致 |
| `finalSplitMustRespectCapacityAndReconstructEveryUtf16UnitInOrder` | 顺序、容量、完整重构及分段数量 |
| `confirmedExtractionWaitsForCancelledBrowseWorkAndCloseWaitsForExtraction` | 浏览、正式提取、关闭三者串行关系 |
| `rejectedBorrowAndStaleDirectoryDoNotCloseTheFormalOwnerOrRestoreOldUnits` | 借用拒绝、正式所有权、目录版本失效 |
| `formalImportRestoresVerifiedOwnAndSupplementBodiesAndReplacesThroughTheSameSession` | 真实 EPUB 解析、确认、提取、正式快照恢复及关闭 |

六项均存在实际业务价值。

没有发现仅通过独立示意状态机模拟生产行为的新增 JVM 测试。

## 8.7 真实 EPUB 集成测试的实际范围

`EpubSelectionIntegrationTest.kt:20–120` 新增测试实际经过：

```text
真实 EPUB 测试文件
    ↓
EpubParser.openStream()
    ↓
冻结目录验证
    ↓
父级正文及子章节选择
    ↓
补充正文扫描
    ↓
真实选择统计
    ↓
正式确认交接
    ↓
真实正文提取
    ↓
EpubImportTransaction.prepared()
    ↓
创建 ArticleDocument
    ↓
建立正式快照
    ↓
重选恢复及取消
    ↓
重新提取
    ↓
创建替换文章
    ↓
重复释放验证
```

具体断言覆盖：

- 父级本级正文存在。
- 子章节正文存在。
- 补充正文被正确提取。
- 合计统计恢复。
- 正式集合恢复。
- 展开状态恢复。
- 搜索及仅看已选重置。
- 相同选择拒绝。
- 修改后恢复原集合再次拒绝。
- 取消重选保留原正式选择。
- 使用同一会话提取新的正文。
- 旧正式选择不受新选择污染。
- 实际关闭一次。
- 临时文件删除。
- 原测试 EPUB 文件保留。

其明确限制为：

- 没有运行真实 Android SAF。
- 没有经过真实 `ReaderViewModel.replaceReadingWorkspace()`。
- 没有执行正式 Compose 页面完整交互。
- 没有经过强制切分正式提交。

因此该测试可认定为高价值的真实解析器与导入协调层集成测试。

完整 Android 工作区正式提交仍主要依赖设备测试及源码核查。

## 8.8 六项新增 Android 设备测试

文件为 `EpubDocumentImportDeviceTest.kt`，共 388 行。

| 测试位置 | 实际覆盖 |
|---|---|
| 38–94 | 真实导入、删空正文、配置重建、重选取消、重新确认、剪贴板替换 |
| 96–160 | 强制切分、原分段保护、Markdown 保护、返回选择、陈旧授权拒绝、正式提交 |
| 162–192 | 新书打开失败、原正式副本保护、同 URI 新事务、旧资源释放 |
| 194–219 | 正式来源失效、保留正文、禁用重选 |
| 221–244 | ViewModel 最终销毁，同时清理正式书及待导入书 |
| 246–305 | A1 提取取消、等待真实退出、相同选择 A2、旧取消回调失效 |

测试使用：

- `createAndroidComposeRule<MainActivity>()`
- 真实 `ReaderViewModel`
- `ViewModelStore`
- `FileProvider`
- 实际 EPUB ZIP 测试文件
- 正式 `AndroidEpubSource`
- 已有 Compose 测试依赖

测试文件提供者路径与现有 `html_file_paths.xml` 映射一致。

其中最后一项使用可控提取延迟，但内部仍先调用真实提取逻辑。

未发现明显的空断言、直接绕过生产事务或仅验证示意状态的实现。

部分交互依赖 Compose 同步、真实文件缓存、Activity 重建及 10 秒等待条件，其实际稳定性尚需设备执行证据。

## 8.9 关键业务测试覆盖矩阵

下表中的 JVM 覆盖表示存在有效测试源码，最终 CI 单元测试步骤成功。由于未取得逐项成功日志，无法为每个方法提供独立运行记录。

| 业务风险 | JVM 保护 | Android 设备测试 | 综合判断 |
|---|---|---|---|
| 正式提取完整性 | 有 | 有 | 有效覆盖 |
| 容量精确边界 | 有 | 部分 | 有效覆盖 |
| 无损切分 | 有 | 有 | 有效覆盖 |
| 正式工作区原子提交 | 协调层部分 | 有 | 部分运行证据 |
| 原工作区取消保护 | 部分 | 有 | 部分运行证据 |
| 相同选择拒绝 | 有 | 有 | 有效覆盖 |
| 重选取消 | 有 | 有 | 有效覆盖 |
| 父级本级正文恢复 | 有，真实解析器 | 间接 | 有效覆盖 |
| 补充正文恢复 | 有，真实解析器 | 间接 | 有效覆盖 |
| 临时回退及筛选 | 部分 | 有 | 部分运行证据 |
| 新旧会话替换 | 有 | 有 | 有效覆盖 |
| 所有权交接及异常 | 有 | 部分 | 有效覆盖 |
| 打开期间取消 | 有 | 部分 | 有效覆盖 |
| 三个许可饱和与归还 | 间接 | 未见直接验证 | 部分覆盖 |
| 跨 ViewModel 全局上限 | 未见 | 未见 | **未覆盖，关联 F6-01** |
| 会话访问及关闭顺序 | 有 | 有 | 有效覆盖 |
| 相同请求迟到结果 | 有 | 有 | 有效覆盖 |
| 陈旧 Markdown 授权 | 间接 | 有 | 主要依赖设备测试 |
| ViewModel 最终销毁 | 作用域测试 | 有 | 部分运行证据 |
| TXT、Markdown 联动 | 既有测试 | 既有测试 | 未发现新增回归 |
| 普通切分与恢复 | 既有测试 | 既有测试 | 未发现新增回归 |
| Release 正式入口 | 静态检查 | 无 Release 运行证据 | 静态通过 |

回归测试整体具有实际价值。

本轮没有因测试数量少而机械新增问题，也没有将设备测试源码存在直接认定为设备测试已经通过。

---

# 第九部分　冻结保护及正式开放

## 9.1 第四阶段解析器冻结

实际核查目录：

```text
app/src/main/java/me/aireader/app/epub/

app/src/test/java/me/aireader/app/epub/
```

独立读取四个提交的目录 Git tree。

| 基线 | 解析器生产目录 tree | 解析器测试目录 tree |
|---|---|---|
| 第四阶段冻结 | `f4a46228310818e3c5bbf9b6ffd6c12cdf7ee685` | `e32b0e57e9c4d34d9e6e327773d5186c79442a8a` |
| 第五阶段冻结 | 完全相同 | 完全相同 |
| 第六阶段原始提交 | 完全相同 | 完全相同 |
| 第六阶段最终提交 | 完全相同 | 完全相同 |

同时实际执行上述目录的 Git Diff，返回无差异。

这能够确认以下既有解析能力没有被第六阶段修改：

- ZIP 安全限制。
- 容器及 OPF。
- EPUB 2、EPUB 3 目录。
- 正文边界。
- 父级本级正文。
- 正文范围去重。
- 版本化身份。
- 补充正文算法。
- 正文提取及统计契约。
- XML 和字符编码安全。
- 缓存及资源预算。

**第四阶段冻结完整保持。**

## 9.2 第五阶段选择方向及证明机制

直接比较第五阶段冻结提交与最终提交。

| 文件 | 第六阶段差异 |
|---|---|
| `EpubChoicePlan.kt` | 无 |
| `EpubSelectionStatistics.kt` | 无 |
| `EpubSelectionSheetGestureTest.kt` | 无 |
| `ArticleSplitter.kt` | 无 |

`PendingEpubImport.kt` 中仍保留：

- 最新明确选择方向。
- ADD、REMOVE 覆盖。
- PARTIAL 父级选择语义。
- `proofQueries()` 精确证明。
- 相交证明事实复用。
- 当前选择计划重新计算。
- 旧结果身份检查。
- 实际失败重试。

`EpubChoicePlan.apply()` 使用最新选择计划决定最终集合，旧证明结果只能提供正文事实。

没有发现新快照恢复导致已排除子树重新自动加入正式选择。

## 9.3 第五阶段统计调度

`PendingEpubImport.kt:545–559、606–645` 仍然维持以下优先级。

```text
正文选择证明
    ↓
waitingCount 防抖门控
    ↓
正式合计
    ↓
补充正文扫描
    ↓
可见行浏览统计
```

单执行槽仍由 `slot.running` 控制。

已有低优先级中断机制得到保留。新增会话互斥层限制真实访问顺序，没有改变上述调度决策。

`current()` 继续检查当前 `Slot`、`Running`、取消状态、目录版本及合计请求对象身份。

未发现旧统计结果在返回选择后恢复为有效新请求。

## 9.4 F5.1-03～F5.1-06 与 P3-01

| 冻结保护 | 实际结果 |
|---|---|
| 右上角关闭 | 保留 |
| 底部取消 | 保留 |
| 禁止隐式下拉关闭 | 保留 |
| 禁止遮罩关闭 | 保留 |
| `ModalBottomSheet` | 保留 |
| 跳过半屏状态 | 保留 |
| 独立 `AndroidView` | 保留 |
| 独立 `AbstractComposeView` | 保留 |
| 原生 `LazyColumn` | 保留 |
| 原生 `LazyRow` | 保留 |
| `EpubSheetScrollBoundary` | 保留 |
| 输入事件隔离 | 保留 |
| 原 Composition 生命周期 | 未发现新增破坏 |
| DOWN、UP、CANCEL 原生事件路径 | 未发现新增修改 |
| 稳定唯一 View ID | 保留 |
| 输入法优先返回 | 保留 |
| 实时 IME Insets | 保留 |
| 搜索框稳定组合身份 | 保留 |
| 横屏及极低高度适配 | 保留 |
| 全局 TTF 和主题继承 | 保留 |

关键源码为 `EpubSelectionSheet.kt:55–215`。

第六阶段在该文件的累计差异只有 14 行新增、5 行删除，主要涉及滚动位置、面板身份、相同选择提示及提取错误提示。

原独立输入根核心没有被替换。

`app/src/main/res/values/epub_selection.xml` 仍保留：

```xml
<item name="epub_sheet_input_root" type="id" />
```

仅移除了原 Debug 验证开关。

**第五阶段冻结交互保护静态核查通过。**

## 9.5 第一至第三阶段既有业务

| 业务 | 关联核查结果 |
|---|---|
| 普通文章切分 | 继续使用原切分算法 |
| 重新切分 | 使用当前全部分段内容 |
| 恢复全文 | 保留单篇容量及内存限制 |
| 全部分段状态 | 保留 |
| TXT 文件导入 | 保留 |
| Markdown 文件导入 | 保留 |
| 多编码识别 | 原解码器未修改 |
| 编码重新选择 | 保留，EPUB 明确排除 |
| 超长普通文档 | 保留原入口 |
| 剪贴板导入 | 增加旧 EPUB 会话解除 |
| AI 阅读 | 保留当前文章及分段快照机制 |
| 阅读报告 | 按正式替换契约处理 |
| Room 历史 | 未修改 |

没有发现第六阶段差异造成上述业务的明确回归。

## 9.6 Debug 与 Release 正式开放

已核查并搜索以下旧限制：

```text
enable_epub_selection_debug
FLAG_DEBUGGABLE
completeDebugDocumentSelection
finishDebugEpubSelection
已确认 N 项 EPUB 正文
```

最终应用源码中已无上述旧验证路径。

原 Debug 资源文件被移除，主资源中的布尔开关被删除。

正式选择器及正式确认接收方位于公共 `main` 源码中。

| 项目 | 证据结论 |
|---|---|
| Debug 正式导入入口 | 已接入 |
| Debug APK 构建 | 已独立核实成功 |
| Release 正式导入入口 | 公共生产源码静态通过 |
| Release 专属 EPUB 限制 | 未发现 |
| Release APK 实际构建 | 本轮无对应证据 |
| Release APK 真机运行 | 本轮无对应证据 |

---

# 第十部分　正式问题清单

## 10.1 问题统计

| 等级 | 数量 |
|---|---:|
| P0 | 0 |
| P1 | 0 |
| P2 | **1** |
| P3 | 0 |
| **合计** | **1** |

## 10.2 F6-01　三个打开许可仅限制单个协调器，未限制应用进程累计打开数量

**严重等级：P2**

### 一、实际源码位置

| 文件 | 行号 | 相关实现 |
|---|---:|---|
| [PendingEpubImport.kt](app/src/main/java/me/aireader/app/PendingEpubImport.kt#L193) | 193–230 | 协调器及实例许可池 |
| [PendingEpubImport.kt](app/src/main/java/me/aireader/app/PendingEpubImport.kt#L233) | 233–260 | 获取许可及打开会话 |
| [ReaderViewModel.kt](app/src/main/java/me/aireader/app/ReaderViewModel.kt#L146) | 146–152 | 每个 ViewModel 创建自己的协调器 |
| [MainActivity.kt](app/src/main/java/me/aireader/app/MainActivity.kt#L108) | 108–110 | Activity 根组合取得 ViewModel |
| [MainActivity.kt](app/src/main/java/me/aireader/app/MainActivity.kt#L163) | 163–165 | 暂停时保留工作区资源 |
| [AndroidManifest.xml](app/src/main/AndroidManifest.xml#L21) | 21–29 | `MainActivity` 使用 `singleTop` |
| [ReaderViewModel.kt](app/src/main/java/me/aireader/app/ReaderViewModel.kt#L1223) | 1223–1231 | ViewModel 最终销毁时清理 |

### 二、实际根因

当前实现为：

```kotlin
internal class PendingEpubImport(...) {
    private val openPermits = Semaphore(3)
}
```

许可池是普通实例字段。

`ReaderViewModel` 又通过以下方式创建协调器：

```kotlin
internal val epubImport =
    PendingEpubImport(viewModelScope, ...)
```

每个独立 `ReaderViewModel` 都会创建新的许可池。

应用 Manifest 为：

```xml
android:launchMode="singleTop"
```

按照 Android 官方的 [Tasks and the back stack](https://developer.android.com/guide/components/activities/tasks-and-back-stack) 契约，`singleTop` 允许一个 Activity 类拥有多个实例，尤其是在不同任务中。

Compose 的 `viewModel()` 默认使用最近的 `ViewModelStoreOwner`。当前调用位于 Activity 根组合，因此独立 Activity 实例可以拥有独立 ViewModel。该行为可由 [Android 官方 ViewModel 作用域说明](https://developer.android.com/topic/libraries/architecture/viewmodel/viewmodel-apis) 确认。

项目中未发现应用进程级共享 EPUB 打开许可管理器。

### 三、明确可达触发条件

Android 通过允许独立任务的启动方式创建第二个 `MainActivity` 实例。

Android 官方 [Intent.FLAG_ACTIVITY_MULTIPLE_TASK](https://developer.android.com/reference/android/content/Intent#FLAG_ACTIVITY_MULTIPLE_TASK) 契约支持此类独立任务启动。

两个 Activity 位于同一个应用进程，并分别拥有自己的 ViewModel。

该场景无需依赖解析器异常、关闭失败、线程阻塞或人工延迟。

### 四、具体触发时序

| 步骤 | 工作区 A | 工作区 B | 应用累计打开数量 |
|---|---|---|---:|
| 1 | 成功导入 EPUB A1 | 尚未创建 | 1 |
| 2 | 打开 EPUB A2，停留在章节选择 | 尚未创建 | 2 |
| 3 | 保留正式 A1 及待导入 A2 | 创建独立 Activity | 2 |
| 4 | 保留 | 成功导入 EPUB B1 | 3 |
| 5 | 保留 | 打开 EPUB B2 | **4** |

步骤 5 实际使用的是工作区 B 自己的：

```kotlin
openPermits.acquire()
```

该许可池此前只占用了 B1 的一个许可，因此能够再次成功取得许可。

此时两个协调器的状态为：

```text
工作区 A
    正式 EPUB A1
    待导入 EPUB A2
    已使用许可 2 / 3

工作区 B
    正式 EPUB B1
    待导入 EPUB B2
    已使用许可 2 / 3

应用进程累计实际打开 EPUB
    4
```

工作区 A 切入后台并不会自动释放其正式来源或仍在保留的选择事务。

因此该场景可以在四个底层会话均尚未开始关闭时成立。

### 五、当前错误行为

应用级 EPUB 实际打开数量可以超过任务书第三十九节所列的三个许可上限。

当前最多三个的限制只在各自协调器内部成立。

### 六、预期正确行为

若将任务书规定的三个打开许可作为应用级资源预算，则同一应用进程中的全部正式 EPUB、待导入 EPUB 及尚未实际关闭的 EPUB 应共同受到该上限约束。

第四个打开请求不应直接获得新的实际打开资格。

### 七、实际影响

可能导致额外持有：

- ZIP 文件句柄。
- EPUB 临时副本。
- 解析器缓存。
- 目录索引及正文事实。
- 正在执行的解析资源。

该影响能够通过实际对象及许可池数量直接确定。

目前没有证据证明上述情况已经导致实际 OOM、数据损坏、正式来源错配或持续泄漏，所以本轮定为 P2。

### 八、是否属于第六阶段新增差异

**是。**

第五阶段冻结版本没有当前 `Semaphore(3)` 应用层资源管理实现。

第六阶段正式来源长期保留，以及正式来源与待导入书同时存在，使跨协调器累计资源数量成为新增资源管理问题。

原有 `singleTop` 配置本身不单独列为缺陷。

### 九、现有测试为什么没有覆盖

当前 JVM 资源测试主要围绕一个 `PendingEpubImport` 实例执行。

设备测试虽然创建了独立 `ViewModelStore`，但没有同时在两个独立 ViewModel 中打开及保留多本 EPUB，也没有断言整个应用进程的累计打开数量。

现有测试能够证明：

- 单个协调器的资源关闭。
- 会话替换保护。
- 取消后的清理。
- ViewModel 销毁后的释放。

尚不能证明跨协调器的应用级许可上限。

### 十、最小修复方向

建议将三个打开许可调整为同一应用进程内共享的资源预算。

保留当前以下实现：

- `EpubImportSession` 串行访问。
- `ConfirmedEpubSelection` 所有权交接。
- `unclaimed` 异常清理。
- `permitTransferred` 交接保护。
- 实际关闭后的许可归还。
- 正式及借用会话区分。

共享许可后，需要同时确保多个工作区长期保留正式来源时，后续导入能够取消或明确报告资源占用，避免所有许可长期被正式来源占满后出现没有退出途径的等待。

不建议修改冻结解析器，不需要调整 EPUB 章节选择 UI，也不建议仅为此问题改变整个应用的 Activity 启动模式。

### 十一、建议专项回归验证

至少覆盖以下业务结果：

1. 两个协调器累计取得三个打开资格后，第四个请求无法直接打开。
2. 等待中的第四个请求可以取消。
3. 旧资源实际关闭后，新请求能够继续。
4. 打开异常不会永久占用共享许可。
5. 取消、销毁及重复释放不会重复归还。
6. 多个工作区的正式来源不会互相关闭。

这是由实际问题直接产生的专项回归需求。

## 10.3 未列为正式问题的观察事项

以下事项没有被计入 P0～P3。

| 观察事项 | 判断 |
|---|---|
| 无法读取完整成功 CI 日志 | 证据限制 |
| Android 设备测试缺少实际运行记录 | 证据限制 |
| 外部 SAF 提供者可能长期不响应 | 后续真实兼容性验证 |
| 临时全文具体垃圾回收时间 | 需要运行时内存观察 |
| 大目录及大型 EPUB 内存峰值 | 第七阶段范围 |
| 普通点击回调依赖 Compose 生命周期 | 未发现实际可达污染证据 |
| 底层关闭异常可能导致临时文件未成功删除 | 已有异常清理保护，未发现新增持续泄漏证据 |
| 用户已经满意的交互布局 | 不重新进行主观评价 |

---

# 第十一部分　CI 一致性及候选冻结基线

## 11.1 三次 GitHub Actions 独立核查

本轮通过 GitHub 公共 REST API 实际取得三次 Run、对应 Job 及最终 Artifact 的元数据。

| 项目 | 第一轮失败 | 第二轮失败 | 最终成功 |
|---|---|---|---|
| Run ID | [51440125175](https://github.com/fate-think/AIReader/actions/runs/51440125175) | [51447306652](https://github.com/fate-think/AIReader/actions/runs/51447306652) | [51488911614](https://github.com/fate-think/AIReader/actions/runs/51488911614) |
| Commit | `ba01189` | `ba01189` | `d144abb` |
| Job ID | `158955004270` | `158979615156` | `159119568754` |
| Run 状态 | completed | completed | completed |
| Run 结论 | failure | failure | success |
| Job 结论 | failure | failure | success |
| Run unit tests | failure | failure | success |
| Assemble Debug APK | skipped | skipped | success |
| Upload Debug APK | skipped | skipped | success |

**已独立证实两轮失败确实使用同一个完整提交。**

```text
ba011898e651a928f63f384520a85bccbb7724de
```

两轮失败期间没有不同的生产源码版本。

最终修复提交只修改测试，随后所有规定的 Debug 工作流步骤成功。

## 11.2 最终 Artifact 核查

| 项目 | 独立核实结果 |
|---|---|
| Artifact ID | `17729270613` |
| Artifact 名称 | `AIReader-debug-apk` |
| 所属 Run | `51488911614` |
| 对应提交 | `d144abbe088193e67677716c0bdc0b74c0d98684` |
| API 返回过期状态 | `false` |
| APK 构建步骤 | 成功 |
| APK 上传步骤 | 成功 |

对应链接：

- [最终成功 Actions Run](https://github.com/fate-think/AIReader/actions/runs/51488911614)
- [最终成功构建 Job](https://github.com/fate-think/AIReader/actions/runs/51488911614/job/159119568754)
- [AIReader-debug-apk Artifact](https://github.com/fate-think/AIReader/actions/runs/51488911614/artifacts/17729270613)

本轮核实了 Artifact 元数据，没有下载、安装或分析 APK 二进制文件。

## 11.3 完整日志访问限制

实际分别请求三个 Job 的日志接口。

| Job ID | 实际结果 |
|---|---|
| `158955004270` | HTTP 403 |
| `158979615156` | HTTP 403 |
| `159119568754` | HTTP 403 |

GitHub API 返回需要仓库管理权限。

同时检查了公开 Check Run 批注。两次失败批注只能确认进程退出码为 1，没有提供完整单元测试明细。

因此本轮不能声称已经独立读取三个 Job 的完整执行日志。

## 11.4 最终测试证据边界

| 证据项目 | 实际核查结论 |
|---|---|
| JVM 测试声明 353 项 | 已独立统计确认 |
| Android 设备测试声明 40 项 | 已独立统计确认 |
| 两轮失败均使用相同提交 | 已独立确认 |
| 两轮单元测试步骤均失败 | 已独立确认 |
| 两轮分别执行 353 项 | 用户提供的 `report400.md` 记录 |
| 两轮分别失败 3 项 | 用户提供的 `report400.md` 记录 |
| 三项失败原因 | 实际测试源码支持报告中的原因分析 |
| 最终单元测试步骤成功 | 已独立确认 |
| 最终实际 353 项通过、0 项失败 | 具有充分合理推定依据，未取得逐项成功日志 |
| Debug APK 构建成功 | 已独立确认 |
| Debug APK 上传成功 | 已独立确认 |
| Android 设备测试 APK 编译 | 未取得证据 |
| Android 设备测试实际运行 | 未取得证据 |
| 用户真机功能验收满意 | 任务书明确提供 |
| Release APK 构建 | 本轮未核实 |

`.github/workflows/build-apk.yml` 实际执行：

```text
testDebugUnitTest
assembleDebug
Upload Debug APK
```

没有配置 Android 设备测试 APK 的专门编译及运行步骤。

现有两个 Release 工作流同样未提供本轮设备测试执行证据。

**可以合理推定最终 353 项 JVM 测试全部通过，但不能将其表述为已从完整成功日志独立核实。**

## 11.5 候选冻结基线

当前经过成功 CI 和用户真机验收的候选提交为：

```text
分支
fulltest

Commit
d144abbe088193e67677716c0bdc0b74c0d98684

Git tree
7ebb485d9c45f330636ec0abd5836c06c9a50f03

Run ID
51488911614

Job ID
159119568754

Artifact ID
17729270613

Artifact
AIReader-debug-apk
```

当前版本可以作为第六阶段最小专项修复的正式开发基线。

由于存在 `F6-01`，暂不建议直接将该提交确定为最终不可变冻结提交。

建议最终冻结基线采用完成 `F6-01` 修复、通过专项核查并重新获得成功 CI 的后续提交。

目前该后续 SHA 尚不存在，不提前指定。

---

# 第十二部分　最终验收建议

## 12.1 是否需要额外源码修复

**需要。**

仅修复：

> F6-01　三个打开许可的应用级资源预算作用域。

其余已通过核查的生产业务不建议主动调整。

尤其建议保持以下实现稳定：

- 第四阶段冻结解析器。
- 第五阶段选择计划及正文证明。
- 已稳定的手势隔离及输入法过渡。
- 真实正文验证。
- 当前无损切分算法。
- 原子工作区提交。
- 正式选择及临时选择恢复。
- 现有所有权交接。
- 已完成的 CI 测试修复。

## 12.2 是否需要独立局部复审

**需要一次有限局部差异核查。**

范围限制在：

- 共享打开许可的生命周期。
- 等待、取消及异常归还。
- 多实例正式来源共存。
- 实际关闭后的许可归还。
- 新增专项回归测试。
- 成功 CI 与最终源码一致性。

无需重新开展第六阶段完整独立源码复审。

## 12.3 是否需要必要人工补验

用户已经完成多项真机测试并明确满意。

本轮不建议重复已经确认满意的导入、重选、面板滑动、搜索及普通阅读体验测试。

仅针对 `F6-01`，建议在具备条件的环境验证多实例资源占用达到上限后的等待、取消及释放。

若专项自动化测试能够可靠覆盖两个独立协调器的实际资源上限及归还关系，可以减少对应人工补验。

不将全部 40 项设备测试尚未运行单独作为冻结阻断条件。

## 12.4 是否建议第六阶段正式冻结

**当前暂缓。**

完成 `F6-01` 的最小修复、专项回归及成功 CI 后，如果没有引入新的实质性问题，建议直接正式冻结第六阶段。

无需主动设立常规 Phase 6.1。

## 12.5 是否建议进入第七阶段

**建议在上述专项修复完成后进入第七阶段。**

第七阶段继续承担原定的真实样本、复杂兼容性及综合性能验收。

本轮不提前扩大第七阶段工作范围。

---

# 最终执行声明

| 声明事项 | 实际执行情况 |
|---|---|
| 是否完整阅读 `AGENTS.md` | 是 |
| 是否完整阅读 `requirements.md` | 是 |
| 是否实际核查三个 Git Diff 范围 | 是 |
| 是否核实第四阶段冻结 | 是 |
| 是否核实第五阶段冻结 | 是 |
| 是否核查三个打开许可 | 是 |
| 是否核查会话串行访问及关闭等待 | 是 |
| 是否核查实际所有权交接 | 是 |
| 是否核查正式工作区原子提交 | 是 |
| 是否核查两轮 CI 测试修复 | 是 |
| 是否独立核实三个 Actions Run | 是 |
| 是否独立核实最终 Artifact 元数据 | 是 |
| 是否读取完整成功 CI 日志 | 否，GitHub API 返回 403 |
| 是否独立确认实际测试执行数量 | 否，已独立确认源码声明数量 |
| 是否确认 Android 设备测试实际运行 | 否 |
| 是否修改生产源码 | 否 |
| 是否修改测试 | 否 |
| 是否修改资源 | 否 |
| 是否修改依赖 | 否 |
| 是否修改 GitHub Actions | 否 |
| 是否修改 `AGENTS.md` | 否 |
| 是否修改 `requirements.md` | 否 |
| 是否创建或覆盖报告文件 | 否 |
| 是否执行本地编译或测试 | 否 |
| 是否重新触发 CI | 否 |
| 是否暂存、提交或推送 | 否 |
| 是否改变 Git 分支及历史 | 否 |
| 是否清理用户未跟踪文件 | 否 |
| 是否存在未完成核查事项 | 完整 CI 日志及设备运行证据受限，原始 114 节开发任务书未取得 |
| **最终核查等级** | **B 级** |
| **建议修复起点** | **`d144abbe088193e67677716c0bdc0b74c0d98684`** |
| **建议冻结基线** | **F6-01 最小修复并获得成功 CI 的后续提交** |

---

**最终结论：第六阶段核心导入、重选、正文验证、工作区原子提交及单会话资源生命周期实现可靠。15 项产品决策全部通过。未发现 P0、P1 问题。**

**仅保留一项 P2 应用级打开许可上限问题，建议最小专项修复后直接冻结第六阶段。**

本次最终独立源码复审完成，全程严格只读，未修改任何项目文件及 Git 状态。
