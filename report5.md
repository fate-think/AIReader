# AIReader EPUB Phase 4.2 开发报告

**第二次补充修复源码已完成，回归测试代码已编写，待限定范围独立复审及 GitHub Actions 验证。**

## 1. 开发基线

当前分支为 `epubtest`，HEAD 为 `57a3205846bd206988e1ef0bda223debbf347da9`。Phase 4.1 的实际源码提交为 `1b5ca575dd7133e0cd1c6f18b4a8733d0c490f97`。其后的提交仅清理历史报告和任务书，EPUB 源码及测试一致。任务书记录了 Phase 4.1 的 CI 成功日志，未能独立核实对应的 Actions run 和测试报告。

开发前工作区仅有用户提供的未跟踪 `requirements.md`，暂存区为空。本轮修改了 3 个生产文件和 8 个测试文件，未新增源码文件。三个生产文件是 [EpubBookSession.kt](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt)、[EpubEncoding.kt](app/src/main/java/me/aireader/app/epub/EpubEncoding.kt) 和 [EpubModels.kt](app/src/main/java/me/aireader/app/epub/EpubModels.kt)。

## 2. 逐项处理结果

| 编号 | 实际根因 | 修复方式 | 文件及函数 | 回归测试 | 当前状态 |
|---|---|---|---|---|---|
| R1 | 结束边界按别名自身的目录顺序查找，后续别名可能跳过坏节点 | 从共享起点的首个目录引用检查夹在别名之间的异常，保留各节点的子树边界 | `EpubBookSession.endOf` | 多别名、纯分组、末尾坏节点、共享起点父子、较早可信边界 | 源码完成 |
| R2 | 歧义目标使用第一个 Spine 位置，可能忽略后续线性出现位置 | 保留全部出现位置，按线性属性及父级实际范围查找最早受影响位置，向祖先关联警告 | `DirectoryState`、`firstPossibleChild`、`resolve` | 混合线性顺序、多个候选、候选全在范围外、五层目录、排除坏子章 | 源码完成 |
| R3 | 首个坏锚点的保护止于目标资源，后续未知正文可能进入补充扫描 | 从最早可能位置覆盖到下一可信外部锚点，补充扫描按切片扣除未知区间 | `scanSupplements`、`expand` | 跨多个 XHTML、下一文件中段锚点、首项重复锚点、末尾坏章、章节与补充正文混选 | 源码完成 |
| R4 | 单章和批量统计反复复制整套全局警告 | 会话和目录各自保存全局诊断，统计只收集相关定位、边界、子树和读取警告 | `DirectoryState`、`countChapter`、`selection` | 600 个异常位置，校验全局可查、局部警告数量及单章与批量一致性 | 源码完成 |
| R5 | 正文索引只能短期复用，跨资源别名反复消耗解压预算 | 单次统计任务缓存规范化范围的长度和失败信息，独立计算各节点的警告、身份及完整性 | `Work.measure`、`selection` | 三个 XHTML、18 个别名、低预算、缓存禁用与淘汰、读取失败、取消后重试 | 源码完成 |
| R6 | 旧字符串选择缺少会话身份，结果缺少原始单元集合 | 移除字符串正式选择重载，统计和提取结果携带不可变的原始请求 | `countSelection`、`extractSelection`、`fromUnits`、`EpubUnitSelection` | 同名跨会话章节、旧目录、混入外部单元、未知 ID、关闭前后快照 | 源码完成 |
| R7 | XML 1.1 与序言扫描采用不同换行规则 | XML 解码阶段显式拒绝 1.1 及其他非法或不支持的版本 | `EpubEncoding.decode`、`readXmlDeclaration` | XML metadata 各入口、XHTML、Nav/NCX 回退、UTF‑16、特殊换行及空内部子集 | 源码完成 |
| R8 | 原始文本结束标记按名称前缀匹配 | 校验完整标签名、ASCII 大小写、合法分隔符及窗口内结束符 | `EpubEncoding.rawTextEnd` | `script`、`style`、`title`、`textarea`、注释和 1,024 字节窗口边缘 | 源码完成 |
| R9 | 缓存集合和选择集合可经底层可变集合修改 | 防御性复制并使用不可修改包装，覆盖补充单元的嵌套范围和结果身份集合 | `scanSupplements`、`EpubUnitSelection` | 修改缓存条目、范围、警告、失败资源、未知位置及原始传入集合 | 源码完成 |
| C1 | 两个 `internal` 主构造函数通过生成的 `copy()` 暴露 | 为 `EpubDirectoryVersion` 和 `EpubTextUnitId` 局部添加 `@ConsistentCopyVisibility`，静态检查未发现受影响的现有 `copy()` 调用 | `EpubModels.kt` | 版本化选择和身份校验回归 | 源码完成，待 CI 核对警告 |

## 3. 正文可信度

普通章节和共享起点别名共用结束边界判断。正常别名保有各自的单元 ID，混选时按实际正文位置去重。父节点和子节点共享起点时，仍各自按子树范围解析。

父级独立正文先检查所有可能影响范围的 Spine 出现位置，再扣除可信子章节及未知范围。重复资源的线性和非线性出现位置各自保留。候选全在父级范围之外时，可以保留有证据支持的父级正文。正常非线性辅助章节仍可独立选择。

补充扫描按资源内切片扣除正式覆盖和未知覆盖，并跳过读取失败的资源。坏首项与下一可信锚点之间的中间文件及下一文件前缀均受保护。未知区间之前仍可独立证明归属的前言可以与正常章节混选。

## 4. 统计及警告

容器和 OPF 警告可从 `book.packageWarnings` 获取，目录级警告在 `directorySnapshot.warnings`，会话汇总仍可从 `book.warnings` 获取。单章统计及正式选择结果保留与当前范围和依赖边界有关的警告。600 异常位置的回归测试断言批量结果所持警告总数最多为 604，并单独校验无关正常章节的警告为空。

统计复用限于一次 `Work`，最多保留 **1,024 项**，按条目、范围和失败引用计量的总权重上限为 **8,192**。缓存内容是长度和读取结果。跨资源回归测试断言 18 个别名只产生一项统计和 17 次命中，检查 `contentReads`、`boundaryBuilds`、分隔符长度及失败状态。128 MiB 解压预算、正文 LRU 和 UTF‑16 字数口径沿用原配置。

## 5. 公共接口及生命周期

正式选择入口使用以下签名。`countChapter`、`countChapters` 和 `chapterUnits` 仍使用当前目录的章节 ID。

```kotlin
suspend fun validateDirectory(): EpubDirectorySnapshot
suspend fun chapterUnits(chapterId: String, includeDescendants: Boolean = true): List<EpubTextUnit>
suspend fun countSelection(selection: EpubUnitSelection): EpubSelection
suspend fun extractSelection(selection: EpubUnitSelection): EpubExtraction
```

```kotlin
val directory = book.validateDirectory()
val units = book.chapterUnits(chapterId)
val request = EpubUnitSelection(directory.version, units.map { it.id }.toSet())
val result = book.extractSelection(request)
val source = result.selection.request
val text = result.completeText
```

会话校验 UUID、目录 revision 和每个单元 ID。关闭会话后，新操作返回 `CLOSED`，此前交付的正文和请求身份仍可读取。`completeText` 只有在正文完整、非空、实际长度与统计一致且符合总容量时才返回正文。超过单编辑器容量但符合总容量时可用于切分导入。

第五阶段需结合活动会话、目录版本和最新请求序号取消旧任务、过滤迟到结果。第六阶段需在提交前重新验证这些条件，并检查原文章变化、替换确认及当前容量，再原子更新文章和来源状态。

## 6. 格式与编译兼容性

`container.xml`、OPF、NCX、`encryption.xml` 在进入 SAX 前检查版本。标准 XHTML 和 XML 格式 Nav 在进入 Jsoup 前经过同一检查。XML 1.0、无声明 XML、受控旧式 DOCTYPE、实体及 XInclude 防护沿用现有路径。R7 处理的是解析规则差异，尚无证据表明 Android 上实际发生了安全漏洞。 [W3C XML 1.1 规范](https://www.w3.org/TR/xml11/)

兼容 HTML 仍扫描前 1,024 字节，名称前缀、注释和窗口内未完成的标签均无法提供编码声明。两处 `copy()` 的处理限定在对应数据类。Kotlin、AGP、Gradle 及依赖版本沿用项目配置。 [Kotlin 可见性注解文档](https://kotlinlang.org/api/core/kotlin-stdlib/kotlin/-consistent-copy-visibility/)

## 7. 回归测试及验证

- 原有 **260** 个单元测试声明，其中 EPUB **45** 个。本轮新增 **14** 个 EPUB 测试，调整 **27** 个既有用例，当前共 **274** 个单元测试声明，其中 EPUB **59** 个。原有用例均保留，旧接口的过期和未知 ID 断言迁移到了版本化契约。
- 测试文件涉及 `EpubCapacityRegressionTest`、`EpubChaptersTest`、`EpubContainerTest`、`EpubDirectoryRegressionTest`、`EpubFixture`、`EpubFormatRegressionTest`、`EpubPathAndXmlTest` 和 `EpubSelectionRegressionTest`。核心用例可见 [选择回归](app/src/test/java/me/aireader/app/epub/EpubSelectionRegressionTest.kt)、[批量统计与目录回归](app/src/test/java/me/aireader/app/epub/EpubDirectoryRegressionTest.kt) 和 [格式回归](app/src/test/java/me/aireader/app/epub/EpubFormatRegressionTest.kt)。
- `git diff --check` 通过。已静态检查 Kotlin 调用关系、Java/Android 集合 API、异常传播、容量、缓存、取消和关闭路径。完成源码修复时，工作区唯一未跟踪文件是用户提供的 `requirements.md`。
- 本地编译、单元测试、APK 构建和设备测试均未执行。Gradle、工作流、无关模块、任务书及已有报告均未修改。Git 提交和推送均未执行。

实际编译、回归执行、两条指定 Kotlin 警告及 APK 构建仍待 GitHub Actions 验证。真实 EPUB 中多种目录异常同时出现的兼容性，以及 Android SAX、SAF 和大文件的运行表现，仍需第七阶段样本或真机验证。
