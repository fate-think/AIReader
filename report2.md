已在 `epubtest` 分支完成 `requirements.md` 要求的 13 项 EPUB 解析器源码修复，新增 25 个回归测试。`git diff --check` 和变更文件的静态检查已通过。**回归测试代码已编写，待 GitHub Actions 验证。**

## 开发基线

HEAD 为 `7a993341bcab9d0e54876c130ffbdbd4e70f5f46`。开发前只有未跟踪的 `requirements.md`，该文件未改动。基线中的两项 CI 修复均已保留，包括章节测试显式构造反向集合，以及 SAX 包装异常保留原始业务错误码。

修改了 9 个文件，新增了 5 个文件。生产改动位于 `EpubBookSession.kt`、`EpubDirectory.kt`、`EpubModels.kt`、`EpubPackage.kt`、`EpubText.kt`、`EpubXml.kt`，新增 `EpubEncoding.kt`。测试改动位于 `EpubChaptersTest.kt`、`EpubFixture.kt`、`EpubPathAndXmlTest.kt`，新增 `EpubSelectionRegressionTest.kt`、`EpubDirectoryRegressionTest.kt`、`EpubFormatRegressionTest.kt`、`EpubCapacityRegressionTest.kt`。没有提交或推送。

## 13 项修复

各项状态均为源码已实现、回归代码已编写、运行待验证。

| 编号 | 原因与处理 | 回归覆盖 |
|---|---|---|
| P1-01 | `endOf` 保留缺失、重复及不可定位的边界，并将原因传给依赖该边界的章节。能依据 Spine 确定安全前缀时只保留该前缀，否则返回边界不可靠。 | 同文件缺失锚点、末尾坏锚点、重复锚点、父级跨文件边界 |
| P1-02 | `resolve` 和 `chapterUnits` 将父级独立正文与子树正文分别生成单元，统一按区间去重。 | 选父后排除中间子章、只选全部子章、纯分组、多级目录、共享范围和非线性子章 |
| P1-03 | `EpubTextLength` 分别提供 `displayCharacterCount` 和 `utf16Length`。显示沿用阅读首页的 `String.length` 口径。 | 中文、英文、组合字符、旗帜和 ZWJ Emoji、空正文、分隔符与容量临界值 |
| P1-04 | `locationsAt` 按目录版本复用资源定位表，单任务保留当前索引，`countChapters` 批量复用工作状态。 | 240 个锚点、逐章及批量统计、关闭正文缓存、索引超权重、取消与关闭 |
| P1-05 | `cacheWeight` 纳入标题、缓存键、正文及锚点等保留字段，并按记录的 `Long` 权重扣减。 | 长标题、小预算、累计权重、LRU 淘汰和重新解析 |
| P2-01 | `scanSupplements` 返回条目、失败资源、未知归属及扫描完整性。补充正文使用会话内 ID，与章节走同一选择流程。 | 多补充条目混选、位置去重、扫描不完整、跨会话拒绝、关闭及容量超限 |
| P2-02 | `validateDirectory` 确认候选目录能产生可信正文。整套目录失效时继续尝试下一候选，切换后提升目录版本。 | Nav 回退 NCX、再回退 Spine、混合有效目录、旧选择失效、按需读取 |
| P2-03 | Spine 备用目录保留不可读的线性位置，分别记录未映射、缺失、不支持、fallback 失败、加密和正文解析失败。 | 不可用位置前后的正文、重复 fallback 位置、只选可用章节及全不可用目录 |
| P2-04 | `beforeText` 先结算块间分隔符，再绑定锚点并输出引用前缀。 | 引用块、首段、嵌套引用、段内锚点、空锚点及列表标记 |
| P2-05 | `withoutLegacyDoctype` 仅识别 XML 序言中的真实声明，保留 CDATA、注释与处理指令。 | 跨行旧式声明、UTF-16、合法字面内容、内部子集、非法 XML 和节点限制 |
| P2-06 | `EpubEncoding.decode` 按 XML/XHTML 与兼容 HTML 的规则识别声明，严格解码后交给 Jsoup。正文缓存同时区分两种解码策略。 | OPF、NCX、Nav、XHTML 原始字节，未知编码、非法字节、BOM 冲突及合法 `U+FFFD` |
| P2-07 | `EpubSelection` 独立返回完整性和容量。部分可用的已知正文超限时，两项状态同时保留。 | 跨文件缺失资源且已知正文超限，检查统计、实际切片、失败原因与正文输出 |
| P2-08 | `EpubFallbacks.resolve` 迭代遍历并记忆共享链结果，保留每次 Spine 出现位置及具体失败原因。 | 共享长链、循环、缺失终点、有效终点、实际访问次数与取消 |

主要实现见 [EpubBookSession.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubBookSession.kt:94)、[EpubDirectory.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubDirectory.kt:28)、[EpubPackage.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubPackage.kt:148)、[EpubEncoding.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubEncoding.kt:16) 和 [EpubXml.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubXml.kt:26)。

## 供第五、第六阶段使用的接口

- `validateDirectory(): EpubDirectorySnapshot` 返回已校验的目录树、来源和版本。打开会话后可先读取 `directorySnapshot`，保留选择前应使用校验后的版本。
- `resolveChapters(ids: Set<String>? = null)` 返回范围、边界、可用状态和警告。`countChapter(id: String)` 与 `countChapters(ids: Set<String>)` 提供单章及批量统计。
- `chapterUnits(chapterId: String, includeDescendants: Boolean = true)` 默认返回整个子树的单元，传 `false` 获取节点自身的独立单元。`scanSupplements(): EpubSupplementScan` 提供可混选的补充正文。
- `countSelection(selection: EpubUnitSelection)` 和 `extractSelection(selection: EpubUnitSelection)` 接收同一份版本化选择。统计与提取共用 Spine 顺序、范围合并、分隔符和容量规则。正式导入应读取 `completeText`，部分结果的 `text` 可供预览。
- 挂起调用支持协程取消，同一会话串行执行。`close()` 释放正文缓存、定位表及归档资源，关闭后的调用返回 `CLOSED`。其他会话或过期版本的单元返回 `STALE_SELECTION`。

```kotlin
val directory = book.validateDirectory()
val units = book.chapterUnits(parentId)
val excluded = book.chapterUnits(childId).map { it.id }.toSet()
val selected = units.map { it.id }.toSet() - excluded
val supplements = book.scanSupplements().entries.take(1).map { it.unit.id }

val request = EpubUnitSelection(directory.version, selected + supplements)
val count = book.countSelection(request)
val extraction = book.extractSelection(request)
val importableText = extraction.completeText
```

界面可以按已选单元与节点子树的交集显示未选、半选和全选。逐个选中全部子章时，父级独立正文仍可保持未选。不可用子项可显示具体状态和警告。`sharesStart` 与范围可用于提示共享正文，移除其中一个别名时，另一个已选别名仍会保留同一段正文。 [EpubModels.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubModels.kt:118)

## 边界、容量与资源约束

- 精确锚点、资源推导终点和合法书末分别记录。坏边界带上来源章节，依赖它的章节会收到相应警告。同文件的未知偏移会阻止范围扩张，跨文件只在资源位置可靠时保留前缀。父级通过可信父范围扣除可信子范围获取独立正文。归属未确定的区间也会影响补充扫描状态。
- 阅读首页实际将 `state.article.length` 传入字数显示。两个长度字段目前数值相同，均包含最终分隔符。部分结果的长度只代表已知可读正文。超过总容量时保留计数和原因，提取正文返回空值。 [MainActivity.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/MainActivity.kt:933)
- 会话定位表每个目录节点只保留轻量位置及状态，规模受 10,000 节点上限约束。正文 LRU 沿用 32 项、400 万估算权重和原有读取预算。轻量索引中的展示标题最多保留 256 个 UTF-16 单元，并避开代理对中间。回归代码以读取次数、边界表构建次数和缓存权重检查工作量。
- XML/XHTML 优先识别 BOM、UTF-16 字节特征和 XML 声明。兼容 HTML 检查前 1,024 字节的编码元数据。未知声明、冲突及非法字节会返回对应解析错误。旧式 DOCTYPE 只在真实序言中移除，原有 SAX 异常映射、实体及 XInclude 防护继续生效。ZIP、CRC 和容量检查沿用原有实现。

## 验证与已知限制

基线有 **235 个单元测试，其中 EPUB 20 个**。本次新增 **25 个**、调整 **2 个**既有用例，源码中现有 **260 个单元测试，其中 EPUB 45 个**。原有 CI 用例保留。调整的 NCX 用例将坏锚点移到后一资源，以继续断言别名去重和合法正文。另一处将旧的补充正文数量断言改为未知归属和扫描不完整的断言。非连续父级独立区间已有差集测试，仍缺真实 EPUB 端到端样本。 [选择回归](/root/codex/AIReader/app/src/test/java/me/aireader/app/epub/EpubSelectionRegressionTest.kt) · [目录回归](/root/codex/AIReader/app/src/test/java/me/aireader/app/epub/EpubDirectoryRegressionTest.kt) · [格式回归](/root/codex/AIReader/app/src/test/java/me/aireader/app/epub/EpubFormatRegressionTest.kt) · [容量回归](/root/codex/AIReader/app/src/test/java/me/aireader/app/epub/EpubCapacityRegressionTest.kt)

按任务书未执行本地编译或测试。Android SAX、`ZipFile`、SAF 提供器的读入与取消、真实 EPUB 兼容性、解析耗时和内存峰值仍需实测。Jsoup 建树阶段仍可能先于 DOM 检查分配内存。DRM 正文和不受支持的资源保持不可用，无法定位的归属区间继续保守处理。Debug、Release 和 R8 验证及独立源码复审仍待完成。
