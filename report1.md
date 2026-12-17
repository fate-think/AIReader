# AIReader Full 第四阶段 EPUB 解析器专项源码审查报告

## 1. 审查结论摘要

**结论 B：修复指定问题后，可以进入第五阶段。**

最需要先修的是**章节结束边界的可信度**。当目录的第二章指向一个不存在的锚点时，单独选择第一章，当前实现可以把第二章正文一起导入，并返回 `COMPLETE`。这条路径不需要损坏 ZIP、不需要超过容量限制，也不会抛异常。现有测试验证了“选中坏节点会得到部分成功”，没有验证“坏节点会不会污染仅选中的相邻好章节”。

第二个阻碍是**父章节的选择语义**。解析器已经能算出常规父级导言，但统计和提取接口只接收章节 ID 集合。用户选中父章再取消一个子章时，现有接口无法同时保留导言和排除该子章。这会直接影响第五阶段三态选择与第六阶段实际导入的一致性。

| 项目 | 核对结果 |
|---|---|
| 当前分支 | `epubtest`，比本地记录的 `origin/epubtest` 领先 1 个提交 |
| HEAD | `e97684fe08b7661d4e66c066e03ef471e9be90da` |
| 比较基线 | HEAD 是第三阶段 TXT/Markdown 多编码及超长文档导入提交。第四阶段实现在当前工作树中，尚未提交 |
| 已跟踪差异 | `app/build.gradle.kts` 增加 3 行，分别启用 core library desugaring、声明 NIO desugaring 依赖、声明 Jsoup 依赖 |
| 未跟踪生产文件 | `AndroidEpubSource.kt`、`EpubArchive.kt`、`EpubBookSession.kt`、`EpubDirectory.kt`、`EpubModels.kt`、`EpubPackage.kt`、`EpubParser.kt`、`EpubPath.kt`、`EpubText.kt`、`EpubXml.kt` |
| 未跟踪测试文件 | `EpubFixture.kt`、`EpubContainerTest.kt`、`EpubPathAndXmlTest.kt`、`EpubTextTest.kt`、`EpubChaptersTest.kt` |
| 其他既有未跟踪文件 | `requirements.md` |
| 实际审查范围 | 完整阅读上述 10 个生产文件、5 个测试文件、`requirements.md` 和 `AGENTS.md`。另核对构建配置、工作流、既有容量常量、文章切分与导入提交路径 |

第四阶段已具备可保留的基础。它以 Spine 出现位置和最终文本 UTF-16 偏移表示区间，按位置去重，统计与提取走同一输出逻辑，ZIP 读取有实际字节预算，原始文件与私有副本的所有权也有明确区分。常规章节、跨文件、父子重叠和非连续选择的实现有具体源码及精确断言支撑。**尚未完全达到“选中内容不遗漏、未选内容不混入、异常不冒充完整成功、后台统计可用于大型目录”的目标。**

## 2. 问题数量统计

| 严重程度 | 已确认数量 |
|---|---:|
| P0 | 0 |
| P1 | 5 |
| P2 | 8 |
| P3 | 0 |
| **合计** | **13** |

另列 **8 组待运行验证事项**，见第 4 节。没有把未经测量的 OOM、真机 SAX 失败、R8 失败或外部实体访问计作已确认缺陷。

## 3. 已确认问题

以下反例均为依据执行路径所作的纸面推演。章节例子默认具有正常的 container、OPF 和可读 XHTML，只列出影响结论的差异。

### P1-01　缺失章节锚点会扩大相邻章节，并返回完整成功

**证据。** `boundariesAt()` 第 238 行对无法定位的节点直接 `continue`。`nextOutsideSubtree()` 只看剩余有效位置。`resolve()` 使用找到的下一个位置或整书末尾作为终点。`selection()` 只把已选节点和实际读取失败资源计入不可用状态。位于可读 XHTML 中的坏锚点不会造成资源读取失败。[EpubBookSession.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubBookSession.kt:233)

**最小反例。** 同级目录依次指向 `#a`、`#b`、`#c`。实际 XHTML 如下。

```html
<p id="a">第一章</p><p>第二章</p><p id="c">第三章</p>
```

只选第一章，当前路径取 `[#a,#c)`，得到 `第一章\n\n第二章\n\n`，状态可以是 `COMPLETE`。若 `#c` 也不存在，范围可延伸至余下线性 Spine。父节点子树之后的第一个节点失效时，也有同一根因。第二章自身会被识别为无效，这个信息没有传给依赖它确定结束位置的第一章。

**修复与回归。** 保留“应当在此提供边界、实际未能定位”的信息。能证明安全前缀时仅提供该前缀；无法证明时，明确标记边界不可靠并阻止作为完整章节导入。不能仅给已经扩大的正文加一个普通提示后照常导入。回归分别覆盖中间坏锚点、末尾坏锚点、重复 ID、父子树后的坏锚点，并且**只选前面的好节点**，同时断言正文、状态和警告归属。**第五阶段前必须修复。**

### P1-02　选择接口无法表达保留父导言并取消一个子章

**证据。** `resolve()` 第 329–332 行可以生成 `introduction` 和完整父范围。`countSelection()`、`extractSelection()` 第 84–91 行只收 `Set<String>`，随后取所选节点完整范围的并集。`introduction` 没有可选择的身份，接口也没有排除区间的表达方式。[EpubBookSession.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubBookSession.kt:329)

**最小反例。** 父章 P 含 `导言、A、B、C`。先选 P，再取消 B。传 `{P,A,C}` 会重新纳入 B；传 `{A,C}` 会丢失导言。即使 UI 准确画出半选状态，也无法把用户意图交给当前解析器。反过来，从空选择逐个勾完 A、B、C，也不能无条件折叠成 `{P}`，否则会额外选中导言。

**修复与回归。** 让统计和提取共享一种会话内选择表示，至少能表达父级独立正文和选中子树，或表达父范围减去排除范围。让两条操作消费同一份选择。测试直接选父、只选部分子、逐个选全子、选父后取消一个子、纯分组、多层及不可用子节点；逐项断言完整正文和计数。**第五阶段前必须定下接口。**

### P1-03　`characters` 实际是 UTF-16 长度，接口缺少独立的显示字数

**证据。** `selection()` 第 414–422 行将 `end - start` 与插入的换行长度相加。`countChapter()` 将该数放入 `ChapterLength.Counted`，补充正文也用偏移之差。`EpubSelection` 只提供一个 `characters` 字段。[EpubBookSession.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubBookSession.kt:414) · [EpubModels.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubModels.kt:93)

**最小反例。** 单章只有 `😀`，统计为 2；只有 `e` 加组合重音，统计也为 2。两者用作 UTF-16 容量都正确。若在章节列表把它们作为用户可见字符显示，则都不能表示一个可见字形。资源间补入的空行也计入该值。

**现有项目口径。** 已核对到现有阅读结果 UI 本身就用 `state.result.length` 显示“字”。`ArticleSplitter` 有字素边界逻辑，`DocumentDecoder` 有预览码点计数；两者用途不同。本次没有找到一个已统一供阅读页调用、可以直接等同于需求所述“实际用户可见字数”的函数。**当前 EPUB 统计与 `extractSelection().text.length` 一致**，这一点应保留。问题是交付接口缺少需求所要求的第二种量。[MainActivity.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/MainActivity.kt:1070) · [ArticleSplitter.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/ArticleSplitter.kt:22)

**修复与回归。** 将容量明确命名为 UTF-16 长度，确定显示字数对组合字符、空白和分隔符的产品口径，增加独立计数。按最终输出片段计算，两条入口共用；不要为统计整本书拼出超大字符串。回归覆盖 Emoji、组合字符、普通中文、空白、跨资源分隔符和容量临界值。**第五阶段显示字数前必须处理。**

### P1-04　逐章统计反复建立同一资源的边界表，大目录可出现平方级工作

**证据。** `task()` 每次创建新的 `Work`；`locations`、`resolved`、`boundaries` 都随调用结束丢弃。`boundariesAt()` 为一个 Spine 位置遍历该资源上的全部目录节点。`countChapter()` 内同一次调用能复用 `resolved`，不同章节调用之间不能复用边界表。[EpubBookSession.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubBookSession.kt:140) · [边界表构建](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubBookSession.kt:233)

**触发与影响。** 一个 XHTML 有 N 个同级锚点，列表依次请求 N 次 `countChapter`。每次可能重访 N 个定位项并向 `TreeMap` 插入，合计已有约 N² 次节点访问，另有树操作成本。正文 LRU 命中可以省去 Jsoup 重解析，省不掉这批遍历。若单项权重过大而不能入缓存，`locate()` 甚至能在同一次边界构建中反复解压、解析同一资源，消耗任务预算。短章本身没超限，也可能因其他锚点定位耗尽预算而失败。750 节点测试只提取最后一章，不能验证逐章加载成本。

**修复与回归。** 至少在构建一个资源的边界表时持有一次索引；再提供按资源批量统计，或让轻量边界元数据在会话内有界复用。保留解压预算。用同文件多锚点、禁用缓存、超过单项缓存权重和多个小文件验证解析次数、正确性与取消，不用不稳定的耗时阈值代替次数断言。**第五阶段接入后台逐章统计前必须处理。**

### P1-05　缓存权重漏计长期保存的标题字符串

**证据。** `IndexedEpubText` 长期保存 `text`、`anchors`、`ambiguous` 和 `title`。`build()` 在无正文标题时保存 `dom.title().trim()`。`weight()` 第 157–158 行仅计算正文、锚点和歧义集合，完全遗漏标题。[EpubText.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubText.kt:78) · [EpubBookSession.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubBookSession.kt:157)

**最小反例。** 一个文件的 `<title>` 比正文长，正文仅 `<p>x</p>`，没有锚点。其索引权重为 1，与标题实际长度无关。多个资源可同时进入缓存。32 项上限仍生效，但 4,000,000 总权重对这部分长期对象失效。影响低内存 Android 设备；实际峰值没有测量。

**修复与回归。** 将保留的标题计入单项及总权重；若界面只需短标题，可另设合理显示长度，保持正文完整。用小权重阈值、短正文和较长标题验证拒收或 LRU 淘汰，无需制作大文件。**建议第五阶段前修复。**

### P2-01　备用正文扫描静默跳过失败资源，补充条目也缺少会话归属

**证据与反例。** `uncoveredLinearText()` 第 101 行对 `tryIndex()` 失败直接 `continue`，只返回 `List<EpubSupplement>`。有一个可读前言和一个不可读线性资源时，调用方看到的列表可与“全书只有这一个前言”相同。资源级失败没有随扫描结果返回。`extractSupplement()` 第 116–127 行只验证传入切片在**当前**索引上的边界；两本书的位置和长度相同时，误传旧书条目可以取得新书的正文。[EpubBookSession.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubBookSession.kt:94)

**修复与回归。** 让扫描返回条目及逐资源结果，用会话内受验证的条目标识提取。测试可读与不可读资源混合、无间隙、跨会话误传和关闭后提取。期望 UI 能区分“无备用正文”和“扫描不完整”，重选不会读错书。**第五阶段若展示备用条目，接入前修复。**

### P2-02　正式目录全部锚点失效时，仍可能压住有效备用目录

**证据与反例。** `DirectoryBuilder.node()` 第 133 行在路径、媒体类型等通过时增加 `usable`，尚未验证片段。`loadDirectory()` 看到 `usable > 0` 即返回。EPUB 3 的 Nav 指向存在文件的 `#old`，文件内没有该 ID，同时 NCX 有有效入口。当前会选 Nav，随后目录唯一节点才变成 `INVALID_TARGET`，已没有转用 NCX 的入口。[EpubDirectory.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubDirectory.kt:25)

**修复与回归。** 保持初次打开惰性；在确认正式目录无可用节点后允许明确切换下一候选。有效与无效节点混合时保留原树。分别测试“全坏 Nav、好 NCX”和“半坏 Nav、好 NCX”，断言实际可选正文。**建议第五阶段前修复。**

### P2-03　Spine 备用目录会把部分不可用阅读位置完全过滤掉

**证据与反例。** `loadDirectory()` 第 44–55 行在生成节点前就删除空路径及非正文媒体类型。`parsePackage()` 第 125 行只对资源缺失发 `MISSING_SPINE_ITEM`。无正式目录，Spine 为可读 A、存在但不支持且无 fallback 的 B、可读 C 时，列表只有 A、C。B 可以连一条指明“不支持此阅读位置”的警告都没有。用户全选可见条目后得到 `COMPLETE`。[EpubDirectory.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubDirectory.kt:43) · [EpubPackage.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubPackage.kt:114)

**修复与回归。** 对参与备用目录的线性 Spine 保留不可用占位或位置明确的警告，继续区分显式辅助资源。测试未映射 idref、缺 ZIP 条目、不支持媒体、可用 fallback 四种情况，断言顺序、状态和原因。**建议第五阶段前修复。**

### P2-04　锚点位于引用开头时，引用前缀会被分到上一章

**证据与最小 XHTML。** `beforeText()` 第 192 行先追加 `> `，第 193 行才绑定锚点。[EpubText.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubText.kt:185)

```html
<p id="a">甲</p><blockquote id="b"><p>乙</p></blockquote>
```

最终文本为 `甲\n\n> 乙`。`#b` 指向 `乙`，因此 A 的切片为 `甲\n\n> `，B 的切片为 `乙`。上一章取得下一章的格式字符，单独导入 B 则丢失引用格式。一般段落锚点没有这个问题。

**修复与回归。** 区分“属于当前块的输出前缀”和“块间分隔符”的绑定时机。对引用块本身、引用首段及段中行内锚点分别断言偏移与两侧完整正文，避免修复后把段中锚点提前。**可与第六阶段正文质量联动处理。**

### P2-05　DOCTYPE 的全字符串匹配会改变合法 XML 数据

**证据与反例。** `EpubXml.parse()` 第 56–62 行在整个解码后的文本里寻找 `<!DOCTYPE`，没有识别 prolog、注释和 CDATA 的上下文。合法标题 `<dc:title><![CDATA[示例 <!DOCTYPE book>]]></dc:title>` 中的文字会被替换为空格。另有真实旧式声明时，正文里的同名文字还可导致整个资源被拒绝。[EpubXml.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubXml.kt:54)

**修复与回归。** 在有界的 XML 序言范围内识别真正的声明，保留 CDATA 和注释内容；对无法安全解释的真实声明继续拒绝。测试 UTF-8、UTF-16、跨行简单声明、CDATA、注释、内部子集及引号内特殊字符。此项确认的是误删和误拒，未发现由此通向外部实体读取的执行路径。**建议第五阶段前修复。**

### P2-06　正文和 XML 的编码错误处理不一致

**证据与反例。** XML 路径显式使用 `CharsetDecoder` 和 `REPORT`。Nav/XHTML 只把字节和推测编码传给 `Jsoup.parse()`。例如，无 BOM、无 XML 声明、只有一个无法识别的 HTML `meta charset` 的正文，Jsoup 的检测路径可放弃该编码，继续按默认编码解析；应用没有把这个事件转成资源错误。BOM 和声明冲突时，应用也没有报告冲突。用户可以得到成功的正文，却无从知道编码声明没有被采用。[EpubXml.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubXml.kt:31) · [EpubText.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubText.kt:23) · [Jsoup 1.24.1 编码检测实现](https://raw.githubusercontent.com/jhy/jsoup/jsoup-1.24.1/src/main/java/org/jsoup/helper/DataUtil.java)

**修复与回归。** 明确 BOM、XML 声明、HTML 声明的优先级及冲突策略，选定编码后严格解码一次，再传入 DOM 解析。测试应使用原始字节，包含 UTF-8 BOM、UTF-16 LE/BE、未知编码、冲突声明、非法字节，以及原文合法包含 `�` 的情况。具体非法字节在各 Android 解码路径上的表现仍需运行验证。**建议第五阶段前修复。**

### P2-07　单章同时超限和部分失败时，会丢失部分失败状态

**证据与反例。** `selection()` 第 438 行优先选 `TOO_LARGE`，但仍保留 `unavailable`。`countChapter()` 第 72–80 行对 `TOO_LARGE` 走 `else`，回填先前只按边界得到的 `resolved.status`，不检查 `count.unavailable[id]`。一个跨文件章节含可读 A、缺失 B、可读 C，降低测试用 `selectionChars` 使 A+C 超限，即可同时满足两个条件。单章行可能显示 `AVAILABLE / Counted`，而合计结果知道该章只取得部分正文。[EpubBookSession.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubBookSession.kt:67)

**修复与回归。** 分别保留正文完整性和容量结果，单章统计从最终选择结果取两者。用小容量阈值断言单章、合计、提取三者的长度、部分状态、超限和空正文返回值。**建议第五阶段前修复。**

### P2-08　OPF fallback 链在每个 Spine 项重新遍历，且循环中缺少取消检查

**证据与反例。** `parsePackage()` 第 115–124 行为每个 `itemref` 新建 `visited`，重新沿 Manifest fallback 链查找。多个阅读位置都指向经相同 fallback 链才能得到的正文时，会反复遍历同一条链。循环检测能终止单次查找；不同位置之间不复用结论。该函数未接收 `budget.check`，文件读取完毕后取消也要等这段同步计算返回。[EpubPackage.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubPackage.kt:114)

**修复与回归。** 对 Manifest ID 的有效 fallback 结果做包内记忆，保留每个 Spine 出现位置，在遍历中检查取消。用普通的共享链、循环链、缺失终点和取消回调验证结果及查找次数。实际设备上的耗时尚未测量。**可留第七阶段优化；若先做大型书性能验收，应纳入该验收。**

## 4. 尚需运行验证的风险

| 组 | 验证对象 | 静态证据和仍待验证的内容 |
|---|---|---|
| 1 | Android SAX/XML | 项目设置并回读两项外部实体 feature。AOSP Android 35 的 `ExpatReader` 对两项均支持设为 `false` 并返回 `false`。仍需 API 26 和较新设备验证 factory、XInclude、命名空间及异常传播。[AOSP ExpatReader](https://android.googlesource.com/platform/prebuilts/fullsdk/sources/%2B/refs/heads/androidx-constraintlayout-release/android-35/org/apache/harmony/xml/ExpatReader.java) |
| 2 | Android `ZipFile` | 项目先检查中央目录，再交给平台打开和解压。损坏压缩流、局部头与中央头不一致、ZIP64 扩展和读中关闭，在不同 Android 版本上的拒绝时机、异常映射仍待验证。 |
| 3 | Jsoup 与编码 | 配置与 Jsoup 官方要求的 NIO desugaring 方向一致。需在最低支持版本验证 HTML 纠错、实体、UTF-16 BE、字节错误及带命名空间的真实 XHTML。[Jsoup Android 支持说明](https://jsoup.org/download) |
| 4 | Debug 构建 | AGP `8.9.2`、Gradle `8.11.1`、Kotlin/Compose 插件 `2.1.20`、KSP `2.1.20-2.0.1`，Java 源/目标和 Kotlin JVM target 均为 17；`minSdk 26`，`compileSdk/targetSdk 35`。当前未提交工作树没有本次审查取得的 Actions 构建结果。 |
| 5 | Release、R8 与签名 | Release 开启 R8 和资源缩减，签名配置及工作流无差异。新增依赖和全模块 desugaring 会参与 D8/R8 及最终 APK 生成。需对包含本批源码的 Release 验证构建、运行及既有签名校验。[Android desugaring 文档](https://developer.android.com/studio/write/java8-support) |
| 6 | SAF、取消及关闭 | `CancellationSignal`、`runInterruptible` 和分块检查都已接入。真实文档提供器对查询、打开、阻塞读取的取消响应，以及 ZIP 正在读取时并发关闭的具体表现，需设备测试。 |
| 7 | 峰值内存和性能 | 需测开书、首次建索引、逐章统计、LRU 淘汰、超限选择及多会话共存。2/4 MiB 输入、DOM 节点数和缓存权重，均不能直接换算成进程峰值。 |
| 8 | 真实 EPUB 和正文归属 | 尤其需要包含线性 Nav、未列入目录的后记、分页导航、纯分组、共享锚点及混合线性/非线性子树的出版物。最后一章延伸到 Spine 末尾是可见的推导策略，未列出的后记是否属于该章，仅凭 TOC 无法普遍判定。 |

## 5. 核心算法审查结果

| 项目 | 源码结论 |
|---|---|
| Spine 顺序 | 按 OPF `itemref.mapIndexed` 建位置，不依赖 ZIP、文件名或 Manifest 顺序。Manifest 重复 ID 会移除歧义映射。正式目录遇同路径多次出现拒绝猜测位置；Spine 备用目录用 `spine:index` 保留每次出现。缺失占位进入跨资源区间后能被识别。备用目录过滤问题见 P2-03。 |
| 锚点与最终偏移 | `id`、`xml:id`、旧式 `a name` 进入 pending 集合；输出待定空格/换行后，以 `StringBuilder.length` 绑定。末尾空锚点绑定最终长度，多个别名可共享位置；重复 ID 进入 `ambiguous` 并从有效映射删除。隐藏节点在登记前返回。绑定后没有全局 `trim` 或压缩正文。引用前缀的例外见 P2-04。 |
| 段内与 Unicode | `<p>上一章结尾。<span id="chapter2">第二章开始。</span>后续正文。</p>` 中，锚点落在“第”之前。位置、长度、切片一致使用 UTF-16；最终切片检查代理对边界。字素簇可能有多个码点，这是显示统计问题。 |
| 同一 XHTML 多章 | 正常不同起点对应 `[a,b)`、`[b,c)`、`[c,下一有效边界)`。分隔换行可留在前一切片；两章文字不重复。跳选第一和第三章不会自动补入第二章。共享起点发 `SHARED_START`，重复选择按位置合并。 |
| 跨文件章节 | `expand()` 生成起始资源后缀、中间资源和结束资源前缀；结束为下一资源偏移 0 时排除该资源。可读空资源不增加正文和分隔符。缺失、加密、不支持或不可读资源使有输出的选择成为部分成功；同时超限时见 P2-07。 |
| 父级章节 | `subtreeEnd` 是整棵子树后的前序序号，结束位置寻找更晚且属于子树外的正文边界。正常父章保留导言和子间正文；子章单选不包含父导言。父与首子共享起点时没有额外导言。子起点越过合理边界时回退到子范围并标部分。 |
| 纯分组与多级 | 无直接起点时递归合并各子范围，允许不连续并集；不会无条件填补最小和最大子起点之间的间隙。无效父有有效子可返回部分内容。目录构建和递归都受深度约束。已解析分组可显示 `AVAILABLE`，UI 应结合原节点 `initialStatus == GROUP` 判断身份。 |
| 异常目录 | 原显示树保留。对题设位置 `2、5、3、6`，输出按真实 Spine 排序，各章寻找物理位置上更晚的有效外部边界；相邻逆序可产生 `OUT_OF_ORDER`。该检查不能证明所有异常关系都被标记。无效边界传播是 P1-01。最后一章可取至 Spine 末尾并发 `INFERRED_END`。 |
| 区间合并 | `mergeRanges()` 按线性规则分组、按起点排序，再合并重叠或相邻区间。`expand()` 最后按 Spine 位置合并局部切片。题设父 `[0,30000)` 与两个子章合选只覆盖一次父范围；相同字符串位于不同位置时保留。非连续间隙不被填补，输出顺序与点击顺序无关。 |
| 非线性资源 | 普通线性跨章默认跳过 `linear="no"`；显式选中的辅助节点局限于该辅助资源，父节点可额外合入辅助子范围。不同辅助资源不会合成一个连续区间。 |
| 计数一致性 | `countSelection` 与 `extractSelection` 共用 `selection()`、`expand()`、分隔符和容量判断。计数模式不分配最终全文。对成功返回的文本，源码支持 `characters == text.length.toLong()`；显示字数见 P1-03。`Unknown`、`Empty`、`Failed`、`Counted` 可区分。 |

上述执行路径集中于 [位置及返回模型](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubModels.kt:64)、[正文生成器](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubText.kt:78) 和 [区间展开与输出](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubBookSession.kt:354)。

**结构化正文。** 代码逐文本节点生成正文，没有先取整个父元素 `.text()` 再递归输出子元素的普遍重复问题。段落、标题、嵌套 `div/section` 共用延迟段落分隔；`br` 请求换行。中文行内元素不会凭空添加空格，英文已有的可折叠空白得到保留。`pre/code` 的正文分支保留缩进和换行，普通内联 `code` 服从行内空白规则。有序列表支持 `start` 和项 `value`；表格按行和单元格输出；图注与相同 alt 有去重逻辑。普通 `aside` 和脚注保留，脚本、样式和 iframe 跳过。复杂表格不还原跨行跨列，MathML 主要保留文本，这属于本阶段可接受的降级。`nav` 在正文遍历中属于普通块，因此**如果 Nav 文档本身进入所选线性 Spine 范围，目录文字也可能进入正文**；这与目录解析正确排除 page-list、landmarks 是两个不同环节。[EpubText.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubText.kt:55)

**NCX、Nav 与未覆盖正文。** EPUB 2 优先 OPF 指定 NCX，EPUB 3 优先 Manifest `properties` 含 `nav` 的资源。NCX 取 `navMap`，Nav 按命名空间识别 `toc`，读取直接 label 并递归子列表。重复标题不作为身份，内部 ID 按来源及遍历次序生成，会话内稳定。NCX 会报告重复原始 ID；Nav 的内部 ID 不依赖原始 ID。部分坏节点一般随原树保留。正式目录与整套 Spine 备用目录不会同时叠加。`uncoveredLinearText()` 计算**已推导范围在线性资源上的补集**，能找到首个锚点之前的前言和实际间隙；已被末章推导范围包含的后记不会再出现。它不识别“前言/后记”的语义，也没有将补充条目与多个正式章节一起计数、去重和提取的公共入口。[EpubDirectory.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubDirectory.kt:11) · [补充正文扫描](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubBookSession.kt:94)

## 6. 安全专项审查结果

### 容量常量及实际生效位置

| 对象 | 实际默认上限 | 执行位置与边界 |
|---|---:|---|
| 原始 EPUB | 100 MiB | `openFile` 检查文件长度，中央目录检查再次读取长度；SAF 复制按实读字节限制，不依赖提供器报告大小 |
| ZIP 条目 | 20,000 | EOCD 声明、中央记录实际遍历、`ZipFile.size()` 分层检查 |
| ZIP 中央目录 | 12 MiB | 构造 `ZipFile` 前检查；只分配最多 65,557 字节尾区和固定中央头缓冲 |
| 单元数据/目录 | 2 MiB | container、OPF、NCX、encryption、Nav 均通过有界 `archive.read()`；mimetype 更严，为 256 字节 |
| 单 XHTML | 4 MiB | `index()` 在 DOM 前有界读取，先检查声明长度，再限制实读量 |
| 单任务累计解压 | 128 MiB | 打开包和目录共用一个预算；每次公开计算另建一个预算。重复解压计费，缓存命中不计。它不代表跨会话或进程总额 |
| 目录节点、层级 | 10,000、64 | 正式目录分配节点时检查，Spine 备用节点另检查数量；不限制所有 OPF `itemref` 的数量为 10,000 |
| XML/DOM | 100,000、128 层 | SAX 创建元素前检查；HTML 先按 `<` 字节近似限制标记密度，Jsoup 设置最大开放元素深度 144，完成后迭代验证实际节点及 128 层 |
| 锚点 | 每资源 16,000 个不同名称 | `rememberAnchors()` 检查数量及名称单项 2,048 长度；重复名称进入歧义集合 |
| 单资源正文索引 | 4,000,000 UTF-16 单元 | 每次向正文生成器追加之前检查 |
| 正文缓存 | 32 项，估算权重 4,000,000 | 访问顺序 LRU；单项超过权重不入缓存，数量和权重均触发淘汰。权重单位不是堆字节，标题漏计见 P1-05 |
| 一次选择正文 | 2,000,000 UTF-16 单元 | 每次追加前累计片段和分隔符；越界即释放输出引用，继续计算长度，返回 `TOO_LARGE`、`text=null` |
| 单份编辑器 | 65,536 UTF-16 单元 | 使用第三阶段 `DocumentCapacity.fitsEditor()`；建议切分阈值另为 20,000 |

定义与实际读取、输出位置见 [EpubLimits](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubModels.kt:5)、[分块读取与预算](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubArchive.kt:16)、[正文容量](/root/codex/AIReader/app/src/main/java/me/aireader/app/DocumentImport.kt:30)。

**ZIP。** EOCD 检查注释长度与文件末尾吻合；普通单卷字段、目录起点加长度、各中央记录长度、记录签名和实际条数均受检查。字段以 `Long` 读取，既有限值下未见此处整数溢出。中央检查在 `ZipFile` 分配索引之前。规范化路径冲突和同名条目拒绝；读到的资源校验实际长度和 CRC，只支持 STORED/DEFLATED，没有在 EPUB 生产路径发现无界 `readBytes()`。未读取的条目不会预先验证全部压缩数据及 CRC。EOCD 的 ZIP64 哨兵和多卷格式有拒绝逻辑；代码没有完整解析每项 ZIP64 extra、局部文件头或交叉验证全部局部偏移，不能据此声称验证了 ZIP 的所有变体。[EpubArchive.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubArchive.kt:113)

**路径。** OPF 以包文档、NCX/Nav 以各自目录文档为相对基准；container 和加密引用从归档根解释。先分离片段，再进行一次严格 UTF-8 百分号解码。`+` 保持原义，Unicode、大小写保持，合法 `./` 和根内 `../` 可用。绝对路径、外部 scheme、越过根、反斜杠、路径中编码的斜杠和非法百分号均有拒绝路径。ZIP 原始条目名称不做 URL 解码；规范化后的重名会拒绝。`xml:base` 被继承检测，Nav 的 HTML base 也会使相关定位不可用，不会默默按错误目录拼接。未发现路径导致向设备文件系统解包写入的路径。[EpubPath.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubPath.kt:11)

**XML。** 先按 BOM、UTF-16 字节特征或编码声明解码，再在字符上检查 DOCTYPE，因此 UTF-16 不会仅因零字节间隔跳过检查。简单跨行声明可匹配；内部子集和超出允许形式的引号内容拒绝。SAX 接收 `StringReader`，两项外部实体 feature 必须设为 `false` 并回读成功，resolver 主动拒绝，跳过的实体也报错。XInclude 设置为关闭；仅在不支持 setter 时继续，同时在元素回调拒绝 XInclude 命名空间。没有单独设置 `load-external-dtd`，外部 DTD 防护依赖前置声明处理与 resolver 等组合。未发现已经成立的任意文件、网络实体读取或内部实体展开路径。上下文误判见 P2-05；不能拿 JVM 单测代替 Android 平台验证。[EpubXml.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubXml.kt:89)

**Jsoup。** 只解析从受限归档读出的内存流，未见 `Jsoup.connect`、主动加载图片/样式或执行脚本。预扫描限制的是标记密度，`setMaxDepth` 限制解析器的开放元素栈；实际 DOM 节点数和深度在建树**之后**才精确检查。因而 100,000 节点不能当作建树期间的严格堆分配上限。建树后先做迭代深度检查，再进行受限递归正文遍历，这降低了应用层遍历栈风险。[EpubText.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubText.kt:15) · [Jsoup `setMaxDepth` 定义](https://raw.githubusercontent.com/jhy/jsoup/jsoup-1.24.1/src/main/java/org/jsoup/parser/Parser.java)

**加密和字体混淆。** 在读取包文档前读取 `encryption.xml`。未知算法仍将声明的路径列为加密；只有字体媒体类型和已知混淆算法同时符合时，警告才分类为字体混淆。目录加密可转下一候选，正文在解析前被阻止，OPF 加密不能正常打开。损坏 XML、缺少唯一 `CipherReference`、非法 URI 或重复目标有拒绝路径。识别依据是声明中的引用，代码不会检测“声明遗漏了某个本应加密的资源”；也没有 DRM 解密实现。[EpubPackage.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubPackage.kt:64)

**资源、并发和取消。** `openFile` 不取得调用方文件所有权；`openStream` 使用独立临时文件，失败同步清理。ZIP、输入流、输出流和游标有关闭路径；成功取得 archive 后切换 dispatcher 时也保留了清理引用。`close()` 幂等，清缓存并关闭 ZIP；临时文件删除为尽力而为，过期清理在以后 `reserve()` 时运行。没有发现正常路径错误删除原始 EPUB。一个会话所有计算共用 `Mutex`，**包含锁内的 IO**；其他计算挂起等待，不能靠并发启动多个计数任务提速。`close()` 使用独立锁，可与实际读 ZIP 重叠；任务有关闭检查和异常归一，仍需设备验证竞争窗口。不同会话有独立预算和缓存，没有进程级总限额。[EpubParser.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubParser.kt:17) · [AndroidEpubSource.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/AndroidEpubSource.kt:21) · [会话关闭及执行](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubBookSession.kt:130)

取消在复制分块、ZIP 分块、DOM 后遍历、定位循环、切片之间生效；`CancellationException` 有显式重抛。同步 Jsoup 建树、单次提供器读取、部分字符串扫描、排序、递归收集子节点和 OPF fallback 遍历不能保证立即中断。缓存写入前再次检查任务；取消前已完成的有效缓存可以保留。DOM 和原始字节没有被挂到会话缓存上，父子章节也没有分别长期保存全文。解析时字节缓冲、复制出的字节数组、DOM、生成器、最终字符串仍有重叠生命周期，不能仅按输出上限估计峰值。

## 7. 测试代码审查结果

实际共有 **20 个 `@Test`**。`EpubChaptersTest` 6 个、`EpubContainerTest` 6 个、`EpubPathAndXmlTest` 4 个、`EpubTextTest` 4 个。`EpubFixture` 是生成合成 EPUB 的辅助代码，没有测试方法。

| 已覆盖 | 断言质量及边界 |
|---|---|
| 章节与输出 | 直接调用生产解析器。对同文件第二章、跳选第一和第三章、相同正文位于不同位置、反向点击顺序、父子合选和跨文件前后缀均有完整字符串断言。 |
| 父子与异常 | 已覆盖父级独立导言及其精确 `ChapterRange`、三级结构、父子共享起点、无链接分组、父起点晚于子节点、部分坏节点和跨文件缺失中间资源。不能把这些一概列为未测。 |
| 正文和锚点 | 有完整的结构化正文期望，检查 `id`、`xml:id`、旧式 name、段内多个别名、Emoji 起点、尾部空锚点、重复 ID、隐藏元素。段内锚点仍缺通过公开会话接口提取前后两章的端到端断言。 |
| 容器与安全 | 真实创建 ZIP，检查规范化路径冲突、无效容器、多个 rootfile、mimetype 告警、版本目录优先级、字体与正文加密、加密 Nav 回退、多个低阈值。 |
| 生命周期 | 覆盖两个会话的私有文件隔离、重复关闭、关闭后访问、复制失败、流主动抛 `CancellationException` 时关闭和清理。没有验证真实 Job 取消与并发关闭竞态。 |
| 大小与统计 | 有低 `selectionChars` 的 `TOO_LARGE`、`text=null`、长度断言。现有 `.length` 期望适合作为容量断言，不能证明用户可见字数正确。 |

**建议优先补的回归。**

1. 好章后接坏锚点、父子树后接坏锚点，只选好章；同时断言正文、状态、原因。这比再增加一个“坏章自身不可选”测试更重要。
2. 选父后取消一个子章，保留导言；全部子章单独选择；四层父子、不可用子章和显式辅助子章。三态显示、统计和最终正文使用同一选择样例。
3. 引用起点、段内锚点、空锚点跨待输出换行、同一起点和文末空章；断言精确切片、相邻章全文及联合全文。
4. 单章同时部分成功和超限；65,536 与 2,000,000 各自边界的前一位、等值、后一位；资源分隔符刚好越界；大书中单独选取短章。
5. 用字节级 fixture 补 UTF-8 BOM、UTF-16 BE、UTF-16 元数据 XML、BOM/声明冲突、未知编码、非法字节和合法 CDATA。现在的 ZIP fixture 默认用 `toByteArray()` 写字符串，现有 UTF-16 测试直接调用正文索引器。
6. 重复原始 ZIP 名、损坏中央目录、条数/长度/CRC 不一致、解压读取中途失败。现有规范化别名冲突测试与原始重名不是同一种输入。
7. 正式目录全部坏锚点、Spine 备用目录带不支持媒体、末尾后记、跨资源空正文、正式章节和补充条目混选、跨会话误用补充项。
8. 真实 LRU 超额淘汰及重建、长标题权重、成批逐章统计、等待互斥锁时取消、执行中取消和关闭。`cacheEntries=0` 验证了重新生成的结果稳定，未验证真实 LRU 淘汰顺序。

**对现有预期的判断。** 没有发现足以据静态证据判定为错误的正常章节全文期望。需要修正的是测试所能证明的结论：长度相等只证明 UTF-16 输出一致；750 个稳定 ID 不证明 750 次统计成本可接受；主动抛取消异常也不证明真实 SAF 读取可以即时取消。[章节测试](/root/codex/AIReader/app/src/test/java/me/aireader/app/epub/EpubChaptersTest.kt:12) · [容器测试](/root/codex/AIReader/app/src/test/java/me/aireader/app/epub/EpubContainerTest.kt:129) · [正文测试](/root/codex/AIReader/app/src/test/java/me/aireader/app/epub/EpubTextTest.kt:7) · [路径与 XML 测试](/root/codex/AIReader/app/src/test/java/me/aireader/app/epub/EpubPathAndXmlTest.kt:60)

## 8. 第五阶段接口适用性

### 实际公共方法

| 方法签名 | 输入、返回和状态变化 |
|---|---|
| `suspend fun resolveChapters(ids: Set<String>? = null): List<EpubResolvedChapter>` | `null` 解析全目录；子集按请求 ID 解析。返回标题、状态、范围、可选导言、警告及长度状态。未知 ID 返回无效节点。可能读取资源、更新 LRU。 |
| `suspend fun countChapter(id: String): EpubResolvedChapter` | 返回单章范围和计数状态。未知、空、失败可区分；同时超限与部分失败见 P2-07。 |
| `suspend fun countSelection(ids: Set<String>): EpubSelection` | 返回所选 ID、实际切片、UTF-16 长度、总状态、不可用映射、警告和单编辑器容量判断。计算去重后的并集，不构造最终全文。 |
| `suspend fun extractSelection(ids: Set<String>): EpubExtraction` | 返回同一选择模型及可空 `text`。部分成功可以有正文；超限或无正文时 `text` 可为空。调用方不能只检查 `text != null`。 |
| `suspend fun uncoveredLinearText(): List<EpubSupplement>` | 返回未覆盖线性切片及标题。没有扫描完整性、独立选择 ID 或会话身份。 |
| `suspend fun extractSupplement(supplement: EpubSupplement): EpubExtraction` | 另有这个公开方法，提取一个补充切片并检查边界和输出容量；不能直接充当多条补充正文与正式章节的联合选择入口。 |

共同约束是保持会话打开、按协程取消、内部串行、允许重复调用。公共计算可抛 `EpubException`，携带 `EpubError` 和可选资源；部分局部资源错误转为 `ChapterStatus`、`EpubWarning` 或选择状态。任务级预算耗尽可直接抛 `LIMIT`。警告带 code、可选资源和章节 ID，适合映射本地化文案。结果使用值对象和 Kotlin 只读集合，正常只读消费可以跨线程交付；类型没有提供深度不可变保证，会话公开的树和 Spine 也应只读使用。[EpubBookSession.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubBookSession.kt:53) · [EpubModels.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/epub/EpubModels.kt:77)

**可直接使用的 UI 数据。** `metadata.title` 可用于书名；`chapters` 保留原始树、标题、稳定 ID、子节点和初始状态，可支持 ModalBottomSheet、搜索、展开折叠。父关系可由树建立。加载中属于调用方任务状态；未计算、失败和真实零已有不同的 `ChapterLength` 表示。

**三态框的约束。** 可根据子节点显示全选、半选和未选。半选父节点绝不能自动加入提取 ID。纯分组可通过子范围并集处理；有独立正文的父节点必须能表达“显式选父”和“仅选若干子”的区别。存在不可用子节点时，应保留其状态，不能把“所有可用子节点都勾上”解释成“完整父章可导入”。P1-02 是这里的接口前置条件。

**后台统计调度。** 同会话宜采用一个可取消队列，优先可见节点；合计请求只保留最新选择，结果按会话和选择版本核对。普通平坦多文件目录不必每次都展开整棵树或解析全书；同文件大量锚点、嵌套父章、跨大范围选择会产生明显不同的成本。父章检查后代，纯分组递归合并子范围，统计与提取还需遍历涉及的资源。每次选中变化不会在计数模式生成全文，但会重新计算范围和切片。先解决 P1-04，再以批量或渐进方式加载。增加同会话并发数只会增加排队和过期工作。

## 9. 第六阶段接口适用性

`EpubExtraction` 已足以把**可信且完整的普通选择**交给第三阶段容量分级。`text` 提供实际正文，`characters` 提供 UTF-16 容量，可结合 `canUseSingleEditor`、`TOO_LARGE`、`unavailable` 和警告决定下一步。第三阶段已有 20,000 建议切分、65,536 单份编辑器限制、切分后逐份容量检查、替换确认和 `expected` 文档身份检查。[DocumentImport.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/DocumentImport.kt:30) · [ReaderViewModel.kt](/root/codex/AIReader/app/src/main/java/me/aireader/app/ReaderViewModel.kt:589)

| 提取结果 | 第六阶段能采取的动作 |
|---|---|
| `COMPLETE` 且容量合适 | 经过现有替换保护，直接导入或按阈值建议切分 |
| 超过单份编辑器、未超过总容量 | 已有完整正文，可交给现有切分器；提交前复核每份容量 |
| `TOO_LARGE` | 得到长度，`text=null`；可提示缩小章节选择。当前接口不能对超过总上限的正文直接流式切分导入 |
| `PARTIAL` | 可获得已提取部分、不可用章节和警告；不能自动作为完整报告原文提交 |
| `NO_TEXT` / `UNAVAILABLE` | 可分别反馈无正文或不可用，保留原文章 |
| 显示实际字数 | 需 P1-03；现有数值可以直接用于容量判断 |

现有 `DocumentFormat` 只有 `TXT`、`MARKDOWN`，第三阶段的准备对象和导入状态也带已有 `DocumentSource`。因此，第六阶段仍需在**导入层**适配 EPUB 来源和章节选择，再走原有状态提交与替换保护。解析器无需依赖 `ArticleDocument` 或阅读页。

**重选生命周期。** 保持同一 `EpubBookSession` 打开，可复用原 archive、稳定章节树及仍在 LRU 的正文索引；逐任务 `resolved`、边界、计数和选择结果不会跨调用自动复用。关闭后，SAF 私有副本会被释放；重新打开属于新会话，不能沿用旧切片。保留会话期间，`openFile` 的调用方必须保证原文件稳定。换书、关闭、取消或编辑原文章后，应按会话身份及 `expected` 文档快照舍弃过期结果。

## 10. 修复优先级建议

| 顺序 | 项目 |
|---|---|
| **A．必须在第五阶段之前修复** | P1-01 失效边界传播；P1-02 父级独立正文和排除选择；P1-03 显示字数与 UTF-16 容量契约；P1-04 同资源边界批量复用。优先为前三项确定可以由完整正文断言验证的行为。 |
| **B．建议在第五阶段之前修复** | P1-05 标题缓存权重；P2-02 全坏目录回退；P2-03 备用目录不可用位置；P2-05 合法 XML 文本保留；P2-06 编码错误处理；P2-07 部分失败与超限并存。若第五阶段显示备用正文，将 P2-01 一并提前。 |
| **C．可在第五、六阶段联动处理** | P2-01 补充正文选择与会话归属，如第五阶段尚未暴露该入口；P2-04 引用前缀归属；EPUB 来源与现有导入状态适配。 |
| **D．第七阶段兼容性及性能优化** | P2-08 OPF fallback 复用与取消粒度；真实书的线性 Nav/后记策略、设备性能和缓存权重校准。 |

## 11. 最终建议

**结论 B：修复指定问题后，可以进入第五阶段。**

建议以三个用户操作作为进入第五阶段的验收依据：**只选坏锚点前的一章，不带入下一章；选父后取消中间子章，导言和其余子章均保留；对同一选择，章节列表显示、去重合计和实际导入正文遵循同一口径。** 另以同一 XHTML 中的大量章节验证后台统计能复用边界索引。现有 Spine 位置模型、区间合并和会话所有权设计可以继续使用。

## 12. 工作区及验证状态

- 本次没有修改、新建或删除任何项目文件，没有提交 Git。审查结束后再次检查，分支、已修改文件和未跟踪目录与开始时一致；暂存区无差异。
- `git diff --check HEAD` 未报告已跟踪差异的格式问题。新增 EPUB 源码和测试仍未跟踪，已直接逐文件读取；该 Git 命令本身不覆盖这些文件。
- 第四阶段差异中没有 TXT/Markdown 导入、自动与手动编码切换、文件来源状态条、长文切分、`ArticleDocument`、通用切分算法、恢复全文、文章菜单、输入框、防遮挡、AI 请求、阅读报告、聊天、历史或底部导航栏的源码修改。新增依赖和 desugaring 对整模块构建仍有间接影响。
- **没有执行本地编译、本地单元测试或设备测试，没有触发 GitHub Actions。** 本报告中的算法结果来自源码追踪和纸面推演；20 是测试方法数，不是通过数。Debug、Release、R8、最低版本设备、真实 SAF、峰值内存和真实书表现仍待后续 Actions 或真机验证。
