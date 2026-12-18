# AIReader Full 第四阶段 EPUB 解析器独立源码复审报告

**复审结论：C。仍存在重要核心算法或公共接口缺陷，暂不建议进入第五阶段。**

本轮补充修复解决了原有问题中的大部分常规场景，统一正文单元、目录版本、容量状态、缓存权重及 fallback 复用等实现具有实际效果。

但通过追踪生产代码及构造最小反例，仍然发现以下关键问题：

- 不可靠章节边界可以通过部分共享起点别名重新取得完整正文。
- 重复 Spine 资源同时具有线性和非线性位置时，未知正文可能进入父级独立正文。
- 首个失效章节跨文件延伸的未知正文可能成为可正常导入的补充正文。
- 批量统计存在重复读取及全书警告重复保存问题。
- 旧章节选择接口和已经返回的提取结果，尚未形成完整的会话失效保护。

前三项直接影响用户实际导入的正文内容，不能仅依靠第五阶段 UI 规避。

本报告全部依据当前工作区源码、Git 差异、静态执行路径及必要的官方技术资料。**未修改任何文件，未执行本地编译及测试。**

---

# 1. 审查基线

## 1.1 Git 状态

| 项目 | 实际检查结果 |
|---|---|
| 当前目录 | `/root/codex/AIReader` |
| 当前分支 | `epubtest` |
| 当前 HEAD | `7a993341bcab9d0e54876c130ffbdbd4e70f5f46` |
| 指定比较基线 | `7a993341bcab9d0e54876c130ffbdbd4e70f5f46` |
| HEAD 提交说明 | `Fixed APK build error` |
| 已修改跟踪文件 | 9 个 |
| 新增源码及测试文件 | 5 个，尚未跟踪 |
| 其他未跟踪文件 | `requirements.md`、`report2.md` |
| 暂存区 | 无变更 |
| 补充修复提交状态 | 尚未提交 |
| `git diff --check HEAD` | 未发现空白字符错误 |

当前 HEAD 与开发报告所述修复前基线完全一致。本次补充修复全部位于工作区。

因此实际审查对象为 **HEAD 与当前工作区之间的差异，以及新增未跟踪源码文件的完整内容**。

## 1.2 实际审查范围

### 生产源码

目录为 `app/src/main/java/me/aireader/app/epub/`。

| 文件 | 当前行数 | 状态 |
|---|---:|---|
| EpubBookSession.kt | 845 | 修改 |
| EpubDirectory.kt | 163 | 修改 |
| EpubModels.kt | 152 | 修改 |
| EpubPackage.kt | 191 | 修改 |
| EpubText.kt | 227 | 修改 |
| EpubXml.kt | 126 | 修改 |
| EpubEncoding.kt | 134 | 新增 |

### 测试源码

目录为 `app/src/test/java/me/aireader/app/epub/`。

| 文件 | 当前行数 | 状态 |
|---|---:|---|
| EpubChaptersTest.kt | 133 | 修改 |
| EpubFixture.kt | 71 | 修改 |
| EpubPathAndXmlTest.kt | 79 | 修改 |
| EpubSelectionRegressionTest.kt | 258 | 新增 |
| EpubDirectoryRegressionTest.kt | 210 | 新增 |
| EpubFormatRegressionTest.kt | 125 | 新增 |
| EpubCapacityRegressionTest.kt | 58 | 新增 |

同时检查了以下关联代码：

- `EpubArchive.kt`
- `EpubParser.kt`
- `EpubPath.kt`
- `AndroidEpubSource.kt`
- `EpubContainerTest.kt`
- `EpubTextTest.kt`
- `DocumentImport.kt`
- `DocumentImportUi.kt`
- `MainActivity.kt`
- 项目 Gradle 配置及 GitHub Actions 工作流中的相关配置

已完整阅读 `AGENTS.md`、`requirements.md`，并对照 `report2.md` 中的开发报告逐项核实。

## 1.3 修改范围合规性

9 个已跟踪文件的差异合计为新增 886 行、删除 397 行。另有 5 个新增 Kotlin 文件。

生产和测试修改均限定在 EPUB 模块。

未发现擅自修改以下功能或配置：

- TXT、Markdown 导入及编码选择 UI。
- `ArticleDocument`、通用文章切分及恢复全文。
- 阅读首页、固定文章操作菜单及输入框防遮挡。
- AI 请求、阅读报告、聊天及历史记录。
- Gradle 依赖、Android 工具链及 GitHub Actions 工作流。

**修改范围符合本轮补充修复要求。**

---

# 2. 原有13项问题逐项复审

下表中的源码行号均对应当前工作区。

为方便阅读，表中 `Session`、`Models` 等分别表示对应的 `EpubBookSession.kt`、`EpubModels.kt`。

| 编号 | 原始问题 | 实际修复 | 源码证据 | 回归覆盖 | 复审结论 |
|---|---|---|---|---|---|
| P1-01 | 章节边界可信度不足 | 增加坏锚点、不可定位节点及安全终点判断 | Session 283–384、431–482 | 同文件缺失、重复、末尾、跨文件父级 | 基本修复，但存在残余问题 |
| P1-02 | 缺少统一正文选择模型 | 拆分父级独立正文和子树单元，统一按区间合并 | Session 413–525、553–595、651–673 | 父级排除、分组、别名、非线性、差集 | 基本修复，但存在残余问题 |
| P1-03 | 显示字数与 UTF-16 容量混淆 | 独立长度模型，共用最终输出计数 | Models 97–104、131–141，Session 694–782 | 中文、Emoji、组合字符、分隔符、容量边界 | 已正确修复 |
| P1-04 | 边界反复构建及批量统计成本过高 | 目录级定位表、任务级最近正文索引、批量统计 | Session 57–90、105–110、234–261、283–319 | 240 个锚点、禁用缓存、超权重、取消 | 基本修复，但存在残余问题 |
| P1-05 | 正文缓存遗漏标题权重 | 将标题、路径、正文、锚点纳入 Long 权重 | Session 206–231、804–825 | 长标题、LRU、超权重、重新读取 | 已正确修复 |
| P2-01 | 补充正文缺少统一选择和失败状态 | 增加扫描结果、补充单元及版本校验 | Models 146–149，Session 598–648 | 混选、次序、会话、关闭、容量、未知归属 | 基本修复，但存在残余问题 |
| P2-02 | 正式目录全部失效后无法回退 | 延迟验证候选目录，按版本切换 Nav、NCX、Spine | Directory 16–76，Session 168–196、387–411 | 全坏回退、早停、旧版本拒绝 | 已正确修复 |
| P2-03 | Spine 备用目录遗漏不可用位置 | 保留线性位置及具体失败原因 | Package 118–145，Directory 58–76，Session 697–709、779–795 | 未映射、缺失、不支持、fallback、加密、重复位置 | 已正确修复 |
| P2-04 | 引用前缀错误归入上一章节 | 在输出引用前缀之前绑定锚点 | Text 182–191 | 首段、嵌套引用、段内锚点、列表及空锚点 | 已正确修复 |
| P2-05 | DOCTYPE 合法文本被误删 | 仅扫描 XML 序言并移除简单声明 | Xml 20–59、86–124 | 注释、CDATA、PI、UTF-16、内部子集、XInclude | 基本修复，但存在残余问题 |
| P2-06 | 编码处理不严格 | 增加显式声明识别、严格解码及策略缓存键 | Encoding 8–134，Text 13–46，Session 206–217 | BOM、声明、冲突、非法字节、合法替换字符、策略隔离 | 基本修复，但存在残余问题 |
| P2-07 | 完整性与容量状态相互覆盖 | 两个独立状态，超限停止构造正文并保留计数 | Models 115–145，Session 718–782 | 部分且超限、分隔符、默认容量临界值 | 已正确修复 |
| P2-08 | OPF fallback 链反复遍历 | 迭代遍历、共享结果记忆、循环检测及取消检查 | Package 148–191 | 长链、访问次数、循环、错误终点、取消 | 已正确修复 |

### 分类汇总

| 复审状态 | 数量 |
|---|---:|
| 已正确修复 | 7 |
| 基本修复，但存在残余问题 | 6 |
| 尚未正确修复 | 0 |
| 修复引入新的问题 | 0 |
| 静态证据不足，必须运行验证 | 0 |
| 合计 | 13 |

这里的分类针对原始13项问题本身。修复关联代码中新发现的独立问题另列于第3节，避免重复统计。

## 2.1 P1-01 章节边界可信度

核心实现位于 [EpubBookSession.kt:335–384](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L335)。

### 关键分支实际推演

| 目录结构 | 当前返回范围 | 完整性及警告 | 判断 |
|---|---|---|---|
| 同文件 A → B → C，全部有效 | A 起点至 B 起点 | `COMPLETE` | 正确 |
| 同文件 A → 缺失锚点 → C | A 无可信范围 | `UNRELIABLE_BOUNDARY`，关联坏节点 | 正确 |
| 同文件 A → 重复锚点 → C | A 无可信范围 | `UNRELIABLE_BOUNDARY`，重复锚点警告 | 正确 |
| 同文件 A → 末尾坏锚点 | A 不扩展至书末 | `UNRELIABLE_BOUNDARY` | 正确 |
| A 文件 → B 文件坏锚点 | 截止 B 文件开头 | 有已知正文时为 `PARTIAL` | 正确 |
| 父级及子树后出现坏锚点 | 父级及依赖该边界的子级受到限制 | 传播关联警告 | 常规情况正确 |
| 无后续边界且无异常 | 线性范围至书末 | `INFERRED_END` | 合理 |
| 共享起点之间存在不可定位节点 | 后一个别名可能恢复整段正文 | 可能重新返回 `COMPLETE` | 存在缺陷 |

新实现已经消除了原来直接跳过同文件坏锚点的主要错误。

跨文件情况下，只有能够确定坏边界所属资源位置时，才使用该资源开头作为安全截止点。这个处理具有明确依据。

残余问题主要集中在不可定位边界与共享起点的组合，详见问题 R1。

## 2.2 P1-02 统一正文选择模型

当前执行流程为：

```text
resolve
  ├─ 递归解析直接子节点
  ├─ 合并子树范围
  ├─ 判断父级可信范围
  ├─ subtractChildRanges
  └─ 生成父级独立范围

chapterUnits
  └─ 返回本级及指定子树的正文单元

fromUnits
  └─ 根据会话内 ID 重新取得单元

selection
  ├─ expand
  ├─ 按实际位置合并
  ├─ 按 Spine 顺序读取
  └─ 统一统计或提取
```

### 正常层级行为

对于四层目录：

```text
P
├─ A
│  ├─ A1
│  │  └─ A11
│  └─ A2
└─ B
```

当所有节点起点按正文顺序排列且边界可靠时：

- `chapterUnits(P)` 可以获得整棵子树。
- `chapterUnits(P, false)` 可以取得 P 的独立正文。
- 排除 A1 时，可以同时排除 A11。
- 单独选中 A、B 不会自动添加 P 的独立正文。
- 纯分组通过 `GROUP` 状态及空独立范围处理。
- 多层递归产生的子树范围通过 `mergeRanges` 归并。
- 非线性子资源可以独立加入和移除。

正常多层路径成立，不存在固定三层限制。

### 异常父子关系

`resolve` 在第450–460行判断兼容范围、越界冲突及缺失子节点。

子范围早于父级起点，或者越过可靠父级终点时，父级不会继续无条件扩大自身范围。这部分符合保守处理原则。

但 `firstPossibleChild` 对重复 Spine 资源的处理顺序存在漏洞，可能使未知子正文重新落入父级独立范围，详见 R2。

### 共享起点及重叠范围

当前采用以下语义：

- 不同目录节点具有不同单元 ID。
- 不同单元允许引用同一正文区间。
- 最终按实际位置合并。
- 取消一个别名时，另一个已选别名仍保留该正文。

这是合理且可用于第五阶段的选择语义。

## 2.3 P1-03 显示字数与容量

已经核实阅读首页。

[MainActivity.kt:933](app/src/main/java/me/aireader/app/MainActivity.kt#L933) 实际传入：

```kotlin
ArticleImportHeader(state.article.length, ...)
```

[DocumentImportUi.kt:35](app/src/main/java/me/aireader/app/DocumentImportUi.kt#L35) 实际显示：

```kotlin
UiText("$length 字", ...)
```

所以当前产品的显示字数确实采用 Kotlin `String.length` 口径。

`EpubTextLength` 中：

```kotlin
val utf16Length: Long
val displayCharacterCount: Long
```

字段具有独立业务含义，当前数值相同符合产品要求。

| 正文 | 当前统计值 |
|---|---:|
| `中文` | 2 |
| `ABC` | 3 |
| `😀` | 2 |
| `e` 加组合重音 | 2 |
| `🇨🇳` | 4 |
| `👩‍💻` | 5 |
| 两个换行符 | 2 |

统计和提取共用 `selection()`，均包含实际插入的分隔符。

`ChapterLength.Unknown`、`Empty`、`Counted`、`Partial`、`Failed` 也已区分。

**本项可通过源码复审。**

## 2.4 P1-04 边界索引及批量统计

已经确认以下改进真实生效：

- `DirectoryState.locations` 按 Spine 位置保存定位结果。
- 每个目录节点只建立一次相应位置记录。
- 同资源多锚点共用定位表。
- 单个任务保留最近一次正文索引。
- 正文超过 LRU 权重时，仍可以在任务内部复用最近索引。
- 目录切换时清除旧定位表。
- 会话关闭时清除长期索引及缓存。

240 个同资源锚点的测试确实检查了实际读取次数和边界构建次数。

但仍有两个独立问题：

1. 多个跨资源章节或别名会反复交替读取同一批正文。
2. 批量统计会为每章保存重复的全书警告集合。

详见 R4、R5。

因此原有的重复构建边界表问题已经解决，批量统计整体资源成本仍未完全解决。

## 2.5 P1-05 缓存权重

实际权重算法位于 [EpubBookSession.kt:824–825](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L824)。

```kotlin
64L + path.length + text.length +
    (title?.length ?: 0) +
    anchors.keys.sumOf { it.length + 32L } +
    ambiguous.sumOf { it.length + 32L }
```

检查结果：

| 检查项 | 结果 |
|---|---|
| 正文权重 | 已计算 |
| 标题权重 | 已计算 |
| 缓存路径 | 已计算 |
| 普通锚点 | 已计算 |
| 重复锚点 | 已计算 |
| Long 累计 | 正确 |
| 超权重单项拒绝长期缓存 | 正确 |
| LRU 访问顺序 | 正确 |
| 替换旧记录扣减 | 正确 |
| 淘汰扣减 | 正确 |
| 关闭清零 | 正确 |
| 轻量索引标题截断保护 | 已实现，最多256个 UTF-16 单元 |

目录切换后，正文 LRU 可以继续复用同一会话、同一路径、同一解码策略的正文索引。目录专属定位表独立失效，这一设计合理。

**本项可通过源码复审。**

## 2.6 P2-01 至 P2-08 补充说明

### P2-01 补充正文

`EpubSupplementScan` 已经能表达：

- 无补充正文且扫描成功。
- 存在补充正文。
- 资源读取失败。
- 正文归属不明确。
- 扫描不完整。

正式章节及补充正文最终使用同一个 `selection()`，按 Spine 位置合并并统一计算容量。

但首个坏章节跨文件的未知区间未完整传播，详见 R3。

### P2-02 正式目录回退

`loadDirectory()` 根据 EPUB 版本建立候选顺序。

`validateDirectory()` 使用 `hasSelectableChapter()` 检查当前目录，失败后重新建立 `DirectoryState` 并增加版本号。

已确认：

- 全坏 Nav 可以继续尝试 NCX。
- Nav、NCX 均失效时可以回退 Spine。
- 存在可信正文的混合目录能够保留。
- 纯分组下的有效叶节点能够参与验证。
- 新旧候选目录节点 ID 已包含候选编号。
- 新旧目录定位表不会混用。

验证在找到可信正文后可以提前结束。最坏情况下仍需检查大量 XHTML，这属于实际调用成本，后文单独评价。

### P2-03 Spine 备用目录

已经保留以下原因：

| 异常 | 当前表达 |
|---|---|
| 未映射 idref | `UNMAPPED_ID` |
| ZIP 资源缺失 | `MISSING_RESOURCE` |
| 不支持媒体类型 | `UNSUPPORTED_MEDIA` |
| fallback 失败 | `BROKEN_FALLBACK` |
| fallback 循环 | `FALLBACK_CYCLE` |
| 加密正文 | `ENCRYPTED` |
| 正文解析失败 | `EpubResourceFailure` |
| 正常 fallback | 实际终点资源 |
| 重复 Spine 出现位置 | 各自独立 index |

`coversAllLinearPositions` 额外区分了“所选内容完整”和“覆盖全书所有线性位置”。

只选可用条目时，即使提取的选中正文为 `COMPLETE`，仍能表达全书存在未覆盖的不可用资源。

### P2-04 引用前缀

当前 `beforeText()` 执行顺序为：

1. 结算前一块的换行或空格。
2. 清除待输出分隔状态。
3. 绑定锚点。
4. 输出引用前缀。
5. 输出实际正文。

因此引用首段锚点现在包含 `> `，段内锚点不会被统一提前到引用起点。

列表项的锚点仍在列表编号输出前登记。空锚点在后续正文开始或构建结束时绑定。

该修复符合预期。

### P2-05 XML DOCTYPE

常规 XML 序言识别、CDATA、注释、处理指令、旧式外部标识声明及内部子集拒绝已经得到明显改善。

仍存在 XML 1.1 换行规则与手写序言扫描器不一致的问题，详见 R7。

### P2-06 严格编码

已完整审查新增的 `EpubEncoding.kt`。

| 检查项 | 审查结果 |
|---|---|
| UTF-8 BOM | 正确 |
| UTF-16LE、BE BOM | 正确 |
| 无 BOM 的常见 UTF-16 字节特征 | 已支持 |
| XML declaration | 从文档起始位置严格识别 |
| 未知编码 | 转换为业务错误 |
| BOM 与声明冲突 | 已拒绝 |
| 不合法字节 | 严格解码失败 |
| 合法 U+FFFD | 保留 |
| 无声明默认值 | UTF-8 |
| XML/XHTML 与 HTML 分流 | 已实现 |
| Jsoup 隐式二次编码判断 | 已消除 |
| 同路径不同解码策略缓存 | 已隔离 |
| 前1024字节 HTML 元数据 | 有明确范围，存在边缘误匹配 |

HTML 元数据扫描的边缘问题详见 R8。

### P2-07 完整性与容量

当前逻辑允许以下状态组合：

| 完整性 | 容量 | 正式正文 |
|---|---|---|
| `COMPLETE` | `FITS_EDITOR` | 可取得 |
| `COMPLETE` | `NEEDS_SPLIT` | 可取得 |
| `COMPLETE` | `EXCEEDS_TOTAL` | null |
| `PARTIAL` | `UNKNOWN` | null |
| `PARTIAL` | `EXCEEDS_TOTAL` | null |
| `UNAVAILABLE` | `UNKNOWN` | null |
| `UNRELIABLE_BOUNDARY` | `UNKNOWN` | null |
| `NO_TEXT` | `FITS_EDITOR` | null |

超过总容量时，第719行将输出构造器置为 null，后续继续累计长度及失败状态。

不会持续构造无限增长的最终字符串，也不会把截断后的部分正文冒充完整结果。

**完整性与容量拆分本身已经正确实现。**

### P2-08 OPF fallback

`EpubFallbacks.resolve()` 使用迭代方式遍历 fallback 链。

- 共享有效终点可以复用。
- 环形引用通过 `chain.add()` 失败终止。
- 不支持资源与缺失资源具有独立原因。
- 上游 fallback 失败与直接终点缺失进行区分。
- 每次 Spine 出现仍独立生成 `EpubSpineItem`。
- 长链遍历及结果记忆阶段均存在取消检查。

新增长链测试检查了实际存在性探测次数及取消检查次数，具备验证价值。

---

# 3. 新发现的问题

以下问题按照独立根因统计。

| 编号 | 严重程度 | 问题 | 证据性质 | 阻断第五阶段 |
|---|---|---|---|---|
| R1 | P1 | 不可定位边界可被共享起点别名绕过 | 源码确认 | 是 |
| R2 | P1 | 重复 Spine 混合线性属性导致未知正文进入父级独立单元 | 源码确认 | 是 |
| R3 | P1 | 首个坏章节的跨文件未知正文进入补充正文 | 源码确认 | 是 |
| R4 | P1 | 批量统计重复保存全书警告，产生平方级引用数量 | 源码确认，实际峰值待测 | 是 |
| R5 | P2 | 跨资源批量统计重复读取同一正文 | 源码确认 | 建议提前修复 |
| R6 | P2 | 兼容接口及已返回结果缺少完整会话失效保护 | 源码确认 | 接口约定需提前明确 |
| R7 | P2 | XML 1.1 序言换行规则可能绕过手写 DTD 扫描 | 有具体依据的运行风险 | 建议提前消除 |
| R8 | P3 | HTML 原始文本元素结束标记识别不严格 | 源码确认 | 否 |
| R9 | P3 | 缓存的补充扫描结果集合缺少防御性不可变保护 | 源码确认 | 否 |

**未发现 P0 问题。**

---

## R1 · P1　共享起点别名可以绕过不可定位边界

### 源码位置

- [EpubBookSession.kt:69–83](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L69)
- [EpubBookSession.kt:342–379](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L342)
- [EpubBookSession.kt:431–482](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L431)

### 最小触发条件

同一个 XHTML 包含：

```html
<p id="a">A</p>
<p>Unknown</p>
<p id="c">C</p>
```

目录顺序为：

```text
A         → a.xhtml#a
Broken    → 无法定位的目标
Alias A   → a.xhtml#a
C         → a.xhtml#c
```

其中 Broken 可以是没有有效目标的目录叶节点，或者使用当前解析器拒绝的 `xml:base` 目标。

### 实际执行路径

Broken 会进入：

```kotlin
directory.unplaced
```

解析第一个 A 时：

```kotlin
directory.unplaced.ceilingEntry(entry.subtreeEnd)
```

能够发现 Broken，A 的范围受到限制。

但是解析 Alias A 时，Broken 的目录顺序已经位于 Alias A 之前。

此时：

- `unplaced.ceilingEntry()` 不会返回 Broken。
- Broken 没有可靠 Spine 位置。
- 因而不会进入当前资源的 `table.bad`。
- `badBefore` 对共享起点的保护无法发现它。
- C 成为 Alias A 的正常终点。

### 当前可能返回

| 选择 | 返回结果 |
|---|---|
| A | `UNRELIABLE_BOUNDARY` |
| Alias A | `COMPLETE` |
| Alias A 的 `completeText` | `A\n\nUnknown\n\n` |

两个指向完全相同起点的条目，对同一段未知正文产生了不一致的可信度结论。

### 预期行为

同一实际起点对应的未知边界不能通过选择另一个别名恢复为可信完整正文。

### 用户影响

用户可能通过另一个目录名称导入本应被排除的正文，且界面显示提取成功。

### 最小修复建议

- 将共享起点最早目录顺序纳入不可定位边界检查。
- 普通坏锚点和 `unplaced` 使用一致的共享起点保护逻辑。
- 保留不同别名的独立选择身份。

### 建议回归测试

增加同一资源、共享起点、不可定位节点、后续有效边界的组合测试，分别验证：

- 两个别名的范围。
- `countChapter()`。
- `countSelection()`。
- `extractSelection()`。
- `completeText`。
- 关联警告及责任章节。

**阻断第五阶段。**

---

## R2 · P1　重复 Spine 混合线性属性可能污染父级独立正文

这是本次复审发现的一个重要父级范围问题。

### 源码位置

- [EpubBookSession.kt:70–81](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L70)
- [EpubBookSession.kt:450–475](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L450)
- [EpubBookSession.kt:509–524](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L509)
- [EpubDirectory.kt:144–151](app/src/main/java/me/aireader/app/epub/EpubDirectory.kt#L144)

### 最小触发条件

Spine：

| index | 资源 | linear |
|---:|---|---|
| 0 | x.xhtml | no |
| 1 | parent.xhtml | yes |
| 2 | x.xhtml | yes |
| 3 | next.xhtml | yes |

目录：

```text
Parent → parent.xhtml
└─ Child → x.xhtml
Next → next.xhtml
```

正文：

```text
parent.xhtml = Parent
x.xhtml      = Unknown child text
next.xhtml   = Next
```

### 实际执行路径

由于 x.xhtml 出现两次，`DirectoryBuilder.node()` 将 Child 标记为 `INVALID_TARGET`。

`DirectoryState` 仍然给该节点记录第一个匹配的 Spine 位置：

```kotlin
refs.firstOrNull()?.index
```

因此：

```text
Child.spineIndex = 0
Child.ambiguous = true
```

父级解析发现子节点不可用，进入：

```kotlin
firstPossibleChild(...)
```

其中第516行先执行：

```kotlin
if (at != null && spine[at].linear != linear) continue
```

第一个匹配位置属于非线性资源，父级属于线性资源，因此直接跳过 Child。

随后原本用于处理歧义的判断：

```kotlin
at == null || child.ambiguous -> start
```

没有机会执行。

最终父级的可信范围可能保持为：

```text
[BookPosition(1, 0), BookPosition(3, 0))
```

该范围包含 index 2 的 x.xhtml。

由于没有可靠子范围可以扣除，父级独立正文会包含未知子正文。

第470–475行还允许存在缺失子节点但独立范围非空的父级单元被标记为 `AVAILABLE`。

### 当前可能返回

选择完整父节点时，结果可能为 `PARTIAL`。

但如果第五阶段使用：

```kotlin
book.chapterUnits(parentId, false)
```

单独选择父级本级正文，则可能得到：

```text
Parent

Unknown child text
```

同时：

```text
completeness = COMPLETE
completeText != null
```

### 预期行为

歧义子资源存在任何可能落入父级线性范围的位置时，均不能直接忽略其对父级独立正文的影响。

### 用户影响

用户明确取消子章节后，仍可能通过父级本级正文导入该章节内容。

这与第五阶段父子复选框的核心产品行为直接冲突。

### 最小修复建议

在判断线性属性之前先处理 `child.ambiguous`。

对于重复资源：

- 检查全部候选 Spine 位置。
- 不能仅依据第一个候选位置的线性属性排除整个节点。
- 无法确定归属时，限制父级独立范围并保留异常状态。

### 建议回归测试

至少覆盖：

1. 首次非线性、后次线性。
2. 首次线性、后次非线性。
3. 两个线性位置。
4. 歧义节点位于四层目录的末级。
5. 单独提取父级本级正文。
6. 选择整个父级后排除歧义子节点。

所有情况下必须明确断言未知正文没有重新加入。

**阻断第五阶段。**

---

## R3 · P1　首个坏章节跨文件的未知正文被当作补充正文

### 源码位置

- [EpubBookSession.kt:413–430](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L413)
- [EpubBookSession.kt:465–506](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L465)
- [EpubBookSession.kt:598–637](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L598)

### 最小触发条件

Spine：

```text
0  a.xhtml
1  b.xhtml
2  c.xhtml
```

目录只有：

```text
Broken → a.xhtml#missing
C      → c.xhtml#c
```

正文：

```text
a.xhtml = Broken chapter beginning
b.xhtml = Broken chapter continuation
c.xhtml = Unknown prefix + 有效章节 C
```

其中 C 具有可信正文，因此 Nav 可以通过目录验证并保留。

### 实际执行路径

Broken 起点无法定位：

```kotlin
val start = origin.start
```

得到 null。

`resolve()` 中用于增加未知区间的逻辑主要位于：

```kotlin
if (start != null) {
    ...
}
```

Broken 是无子节点的失效叶节点，因此不会生成覆盖后续资源的 `uncertain` 范围。

又因为它是目录首项，没有前一个章节通过 `endOf()` 将后续范围标记为不可靠。

扫描阶段主要依赖：

```kotlin
val unknown = expand(
    chapters.flatMap { it.uncertain }
)
```

以及：

```kotlin
for (path in badPaths)
    for (item in indices[path].orEmpty())
        unknown.add(item.index)
```

结果只会将 a.xhtml 的出现位置加入未知集合。

b.xhtml 以及 c.xhtml 中有效 C 起点以前的前缀仍然可能被识别为未覆盖正文。

### 当前可能返回

```text
scan.complete = false
scan.uncertainSpineIndices = {0}
```

但 `scan.entries` 中可能包含：

```text
Broken chapter continuation
Unknown prefix
```

这些补充正文单元被直接创建为：

```kotlin
ChapterStatus.AVAILABLE
```

单独提取它们时，仍可能取得非空 `completeText`。

### 预期行为

从坏章节最早可能开始的位置，到下一个可信章节边界之间的未知线性正文，应整体受到不可靠归属保护。

### 用户影响

通过补充正文入口，可以重新导入当前正式目录无法可靠确定归属的正文。

扫描结果虽然提示不完整，但被列出的具体补充条目仍然具有正常可选身份。

### 最小修复建议

为无法解析起点的正式目录节点建立未知覆盖范围。

当目标资源位置已知时，至少覆盖：

```text
该资源可能的最早位置
至
下一可信外部边界
```

当目标位置完全不可靠时，继续采用现有保守策略。

无需改变现有补充正文单元接口。

### 建议回归测试

增加以下组合：

- 首项坏锚点，后续隔一个资源才出现有效章节。
- 首项坏锚点，下一有效章节位于另一文件中部。
- 纯分组下首个子节点失效。
- 重复锚点作为目录首项。
- 同时验证扫描结果、单元身份及实际混选正文。

**阻断第五阶段。**

---

## R4 · P1　批量统计重复保存全书警告，产生平方级引用数量

### 源码位置

- [EpubBookSession.kt:105–110](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L105)
- [EpubBookSession.kt:532–550](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L532)
- [EpubBookSession.kt:675–690](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L675)
- [EpubBookSession.kt:779–782](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L779)
- [EpubModels.kt:152](app/src/main/java/me/aireader/app/epub/EpubModels.kt#L152)

### 最小触发条件

存在大量目录警告的 EPUB，例如 Spine 含有大量未映射位置。

随后调用：

```kotlin
book.countChapters(allChapterIds)
```

### 实际执行路径

`countChapters()` 对每个章节调用：

```kotlin
work.countChapter(it)
```

单章统计继续调用：

```kotlin
fromChapters(setOf(id), false)
```

每次进入 `selection()` 都会执行：

```kotlin
val notes =
    (book.warnings + directory.initial.warnings)
        .toMutableList()
```

完成后又调用：

```kotlin
warningsCopy(notes)
```

`warningsCopy()` 使用 `distinct()`，会产生新的结果集合。

最后单章统计将整个选择警告集合写入：

```kotlin
resolved.copy(warnings = count.warnings)
```

`countChapters()` 又同时保留全部章节结果。

### 静态规模分析

假设目录中有 N 个章节及 W 条互不相同的全局警告。

批量结果中的警告引用数量可能达到：

```text
N × W
```

| 章节数量 | 全局警告数量 | 可能保留的警告引用 |
|---:|---:|---:|
| 100 | 100 | 10,000 |
| 1,000 | 1,000 | 1,000,000 |
| 5,000 | 5,000 | 25,000,000 |
| 10,000 | 10,000 | 100,000,000 |

Spine 备用目录会为不可读位置生成带有不同章节 ID 的警告，因此这些警告不会全部被 `distinct()` 消除。

即使底层 `EpubWarning` 对象本身能够共享，集合仍然需要保存大量重复引用。

如果每个引用按4字节估算，一亿个引用就约为381 MiB，尚未计算集合对象、临时去重结构及其他解析数据。

这是静态规模估算，实际 Android 堆内存峰值尚未测量。

### 预期行为

- 全书警告保存一次。
- 单章结果保存与当前章节及相关边界有关的警告。
- 批量统计结果的长期保留成本不应因为全书警告而呈平方增长。

### 用户影响

异常目录的大规模批量统计可能产生明显内存压力、长时间卡顿，甚至在部分设备上耗尽应用堆内存。

同时，第五阶段展示单章警告时也可能混入大量无关章节信息。

### 最小修复建议

将全书警告与单章统计警告分离。

`countChapter()` 和 `countChapters()` 可以直接保留章节相关警告，全局警告继续通过 `book.warnings` 或共享目录结果取得。

不需要复制整套全书警告到每一个 `EpubResolvedChapter`。

### 建议回归测试

构造500至1000个具有独立异常位置的 Spine 条目，批量统计后检查：

- 每章警告归属。
- 总警告引用数量。
- 批量结果是否重复携带全书警告。
- 正常章节是否混入无关的失败警告。

建议采用稳定的集合规模断言，实际内存峰值留待设备测试。

**阻断第五阶段。**

---

## R5 · P2　跨资源批量统计仍会反复读取相同正文

### 源码位置

- [EpubBookSession.kt:105–110](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L105)
- [EpubBookSession.kt:234–261](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L234)
- [EpubBookSession.kt:532–535](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L532)
- [EpubBookSession.kt:701–726](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L701)

### 最小触发条件

两个正文资源：

```text
a.xhtml
b.xhtml
```

多个目录别名共同指向 a.xhtml 的同一个起点，范围连续覆盖 a.xhtml、b.xhtml。

关闭长期正文缓存，或者两个资源无法同时进入默认 LRU。

### 实际执行路径

`Work` 只保存：

```kotlin
private var previousKey: ContentKey?
private var previousIndex: IndexedEpubText?
```

因此每个跨资源别名统计可能产生以下访问序列：

```text
第一章  A → B
第二章  A → B
第三章  A → B
第四章  A → B
```

即使所有章节实际使用相同范围，前一章结束时保存的仍是 B，下一章开始时需要重新读取 A。

`countChapters()` 按起始 Spine 位置排序无法消除此类重复。

### 实际影响

例如两个约3 MiB 的 XHTML，在关闭正文缓存时，22个相同跨资源范围就可能产生约132 MiB 的正文读取需求。

这已经超过默认128 MiB 的单任务实际解压预算。

原有解压预算仍有效，因此最终会触发 `LIMIT`，不存在绕过预算的问题。但一次实际正文只有约6 MiB 的批量统计可能因此失败。

### 最小修复建议

优先复用任务内已计算的相同范围统计结果。

如果需要支持更大范围的重叠统计，可以进一步保存有界的轻量长度及首尾换行信息，避免重新解析完整正文。

无需扩大长期正文缓存上限。

### 建议回归测试

- 两个以上 XHTML。
- 多个共享起点的跨资源别名。
- `cacheEntries = 0`。
- 资源超过长期缓存权重。
- 检查 `contentReads`、`boundaryBuilds` 及最终长度。
- 使用较小的自定义任务预算验证重复读取不会导致不必要的失败。

**建议第五阶段前修复。该问题单独存在时可以通过限制批量任务范围缓解。**

---

## R6 · P2　兼容接口及已返回结果缺少完整会话失效保护

本问题包含两个相关的生命周期约束。

### ① 旧章节 ID 接口没有会话身份

源码位置：

- [EpubBookSession.kt:117–125](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L117)
- [EpubBookSession.kt:569–595](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L569)
- [EpubDirectory.kt:134–138](app/src/main/java/me/aireader/app/epub/EpubDirectory.kt#L134)

两个不同会话可能同时拥有：

```text
nav:1:1
```

或者：

```text
spine:0
```

如果从电子书 A 取得章节字符串 ID，再传入电子书 B：

```kotlin
val oldId = bookA.chapters.first().id
val result = bookB.extractSelection(setOf(oldId))
```

只要 B 存在相同字符串 ID，就会正常解析 B 的正文。

新 `EpubUnitSelection` 的 UUID 校验不会参与旧接口的执行。

这不是新正文单元身份校验失效。它是兼容入口缺少会话身份的独立问题。

### ② 已返回的 completeText 不会随会话关闭失效

源码位置：

- [EpubModels.kt:142–145](app/src/main/java/me/aireader/app/epub/EpubModels.kt#L142)
- [EpubBookSession.kt:155–166](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L155)

当前实现：

```kotlin
val completeText get() =
    text.takeIf {
        selection.completeness == EpubCompleteness.COMPLETE
    }
```

最小触发条件：

```kotlin
val result = book.extractSelection(request)
book.close()
val oldText = result.completeText
```

如果原提取结果完整，`oldText` 仍然可以取得原正文。

会话关闭会拒绝新的提取调用，但不会撤销已经返回的值对象。

同样，在同一目录版本内快速切换多次选择时，旧提取结果也不会自己判断是否仍对应最新选择。

### 用户影响

后续 UI 或导入流程如果只检查 `completeText != null`，可能提交已经过期的提取结果。

### 最小修复建议

- 第五、第六阶段正式选择统一使用 `EpubUnitSelection`。
- 对旧字符串接口限制可见性，或提供包含目录版本的兼容选择入口。
- 明确已返回结果属于不可变快照。
- 在正式导入时增加当前会话、目录版本及最新选择身份检查。

如果产品要求关闭后连旧结果的 `completeText` 属性也必须失效，则需提供由会话执行的最终导入校验接口。

不建议让所有结果对象直接长期持有整个 EPUB 会话。

### 建议回归测试

- 不同电子书具有相同字符串章节 ID。
- 相同 revision、不同 sessionId。
- 当前请求中混入其他会话签发的单元 ID。
- 关闭前取得结果，关闭后尝试正式导入。
- 连续选择 A、B，旧 A 统计结果晚于 B 返回。

**新单元选择接口本身可靠。兼容入口及正式导入的生命周期约定需要在第五阶段接入前明确。**

---

## R7 · P2　XML 1.1 序言换行规则存在保护缺口

**证据性质为源码逻辑差异及具有明确标准依据的运行风险。尚未确认 Android 平台存在实际安全漏洞。**

### 源码位置

- [EpubEncoding.kt:9–10](app/src/main/java/me/aireader/app/epub/EpubEncoding.kt#L9)
- [EpubXml.kt:26–54](app/src/main/java/me/aireader/app/epub/EpubXml.kt#L26)
- [EpubXml.kt:92–113](app/src/main/java/me/aireader/app/epub/EpubXml.kt#L92)

### 实际执行路径

XML 声明正则允许：

```text
version="1.0"
version="1.1"
```

但 `withoutLegacyDoctype()` 的序言空白识别仅接受：

```kotlin
" \t\r\n"
```

XML 1.1 还定义了 U+0085、U+2028 等换行处理规则，详见 [W3C XML 1.1 规范](https://www.w3.org/TR/xml11/#sec-line-ends)。

如果 XML 1.1 文档在声明后使用这些换行字符，手写扫描器可能提前结束序言检查。

一旦底层 SAX 实现接受并规范化这些换行，后续 DTD 可能交给 SAX 继续处理。

目前 SAX 已关闭外部普通实体和参数实体，保留拒绝实体解析的处理器，但没有独立启用全面禁止 DOCTYPE 的解析器特性。

依据 [Oracle JDK 17 JAXP 安全指南](https://docs.oracle.com/en/java/javase/17/security/java-api-xml-processing-jaxp-security-guide.html)，禁用 DTD 处理与关闭外部实体属于不同层次的保护。

### 预期行为

任何受支持的 XML 版本，都应在实际 SAX 解析前可靠拒绝不允许的内部子集。

### 当前风险

手写序言识别器与底层 XML 处理器可能对同一序言具有不同解释。

不能据此认定已经发生外部实体访问、外部 DTD 加载或其他实际攻击。

### 最小修复建议

二选一即可：

1. 如果本阶段只需要 XML 1.0，明确拒绝 XML 1.1。
2. 如果需要支持 XML 1.1，使序言换行处理与其规范保持一致，并在支持的平台增加独立 DTD 拒绝保护。

### 建议回归测试

- XML 1.0 普通换行。
- XML 1.1 不同换行形式。
- 简单旧式 DOCTYPE。
- 非允许的内部子集。
- 合法注释、CDATA、处理指令及 UTF-16 文档。
- Android SAX 和 JDK 17 SAX 分别验证。

**建议第五阶段前消除该识别差异。具体平台表现留待运行验证。**

---

## R8 · P3　HTML 原始文本元素结束标记识别不严格

### 源码位置

[EpubEncoding.kt:83–89](app/src/main/java/me/aireader/app/epub/EpubEncoding.kt#L83)

### 最小触发条件

兼容 HTML 的前1024字节内包含类似内容：

```html
<script>
const sample =
    "</scriptExample><meta charset='unknown-codec'>";
</script>
<p>Normal text</p>
```

### 实际执行路径

当前代码使用：

```kotlin
probe.indexOf("</$name", offset, ignoreCase = true)
```

因此可能把 `</scriptExample>` 的前缀当成真正的 `</script>`。

后面的伪 `meta` 字符串就有机会被当作正文编码声明。

HTML 的原始文本和脚本结束标签需要匹配正确的标签名称及后续分隔条件，参考 [WHATWG HTML 解析规范](https://html.spec.whatwg.org/multipage/parsing.html#script-data-end-tag-name-state)。

### 用户影响

少数实际编码正常的兼容 HTML 可能被拒绝，或者采用错误的声明编码。

### 最小修复建议

检查结束标签名称之后的有效分隔符，并继续搜索不匹配的结束标签前缀。

### 建议回归测试

覆盖：

- `script`、`style`、`title`、`textarea`。
- 与真实结束标签具有相同前缀的普通字符串。
- 注释中的伪编码声明。
- 1024字节扫描窗口边缘。

**不阻断第五阶段，可以留待第七阶段兼容性处理。**

---

## R9 · P3　补充扫描缓存结果集合缺少防御性不可变保护

### 源码位置

- [EpubBookSession.kt:598–599](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L598)
- [EpubBookSession.kt:639–647](app/src/main/java/me/aireader/app/epub/EpubBookSession.kt#L639)
- [EpubModels.kt:146–149](app/src/main/java/me/aireader/app/epub/EpubModels.kt#L146)

### 实际执行路径

扫描完成后：

```kotlin
directory.supplements = result
```

下一次扫描：

```kotlin
directory.supplements?.let { return it }
```

返回同一个缓存结果。

但 `entries` 使用普通 `toList()`，其他结果集合也主要使用 Kotlin 只读集合类型。

Kotlin 的 `List`、`Set` 接口只限制正常 Kotlin 调用中的写入操作，不能保证底层对象在 JVM 上完全不可修改。

包含多个条目的结果可能通过强制转换或者 Java 调用被修改。

### 用户影响

如果调用方错误修改返回的扫描集合，后续扫描可能继续取得已经被修改的缓存结果。

这不会直接允许调用者自行指定任意正文偏移，因为实际提取仍然通过会话内单元 ID 查找。

### 最小修复建议

对长期缓存并直接公开的结果集合应用不可修改包装，或者返回独立的防御性副本。

目录节点集合已经使用 `Collections.unmodifiableList`，可以复用相同原则。

### 建议回归测试

获取多条补充正文后尝试修改调用方可见集合，再重新扫描，确认会话内部结果保持稳定。

**不阻断第五阶段。**

---

# 4. 公共接口评价

## 4.1 实际公共接口及调用约束

以下为当前生产源码中的真实接口。

| 接口 | 返回类型 | 实际约束 |
|---|---|---|
| `directorySnapshot` | `EpubDirectorySnapshot` | 同步属性，可能尚未验证 |
| `validateDirectory()` | `EpubDirectorySnapshot` | 挂起调用，可能切换目录 |
| `resolveChapters(ids: Set<String>? = null)` | `List<EpubResolvedChapter>` | null 时解析全部目录 |
| `countChapter(id: String)` | `EpubResolvedChapter` | 包含实际统计结果 |
| `countChapters(ids: Set<String>)` | `List<EpubResolvedChapter>` | 同一任务批量执行 |
| `chapterUnits(chapterId: String, includeDescendants: Boolean = true)` | `List<EpubTextUnit>` | 默认取得完整子树 |
| `scanSupplements()` | `EpubSupplementScan` | 扫描线性资源，结果缓存 |
| `countSelection(selection: EpubUnitSelection)` | `EpubSelection` | 校验会话及目录版本 |
| `extractSelection(selection: EpubUnitSelection)` | `EpubExtraction` | 统一提取及容量判断 |
| `completeText` | `String?` | `EpubExtraction` 的计算属性 |
| `close()` | `Unit` | 同步、幂等关闭 |

还保留以下兼容入口：

```kotlin
countSelection(ids: Set<String>)
extractSelection(ids: Set<String>)
uncoveredLinearText()
extractSupplement(supplement: EpubSupplement)
```

## 4.2 统一正文单元选择

整体接口方向正确。

`EpubTextUnitId` 携带：

```kotlin
EpubDirectoryVersion(
    sessionId: UUID,
    revision: Int
)
```

正式选择请求：

```kotlin
EpubUnitSelection(
    version,
    unitIds
)
```

`fromUnits()` 实际校验：

1. 请求版本是否等于当前目录版本。
2. 每个单元 ID 的版本是否等于请求版本。
3. 补充单元是否存在于当前目录的单元表。
4. 普通单元是否能够通过当前目录节点重新生成。

未知单元 ID 会抛出 `STALE_SELECTION`。

调用方不需要计算正文偏移，更不需要将自定义正文范围交给解析器。

**这一设计可以继续保留。**

## 4.3 会话及目录版本身份

| 场景 | 当前行为 | 评价 |
|---|---|---|
| 两本书 revision 相同 | UUID 不同 | 正确拒绝跨会话单元 |
| 当前请求混入其他会话单元 | 逐个检查版本 | 正确拒绝 |
| 未知单元 ID | `STALE_SELECTION` | 正确 |
| 目录发生回退 | revision 增加 | 正确 |
| 旧目录版本请求 | `STALE_SELECTION` | 正确 |
| 旧候选章节字符串 ID | 一般为不可用章节 | 基本正确 |
| 关闭后再次提取 | `CLOSED` | 正确 |
| 关闭前已取得的结果 | 仍然保留原文本 | 需要调用约定 |
| 旧字符串 ID 跨会话 | 可能命中新书同名 ID | 存在缺口 |
| 同目录版本快速切换选择 | 不自动区分选择先后 | 需要 UI 管理 |

因此，新的版本化单元接口具有真实会话隔离能力。

仅使用目录版本号数字无法实现这种隔离，当前实现已经正确加入 UUID。

## 4.4 completeText 正式导入保护

当前 `completeText` 的直接条件只有：

```kotlin
selection.completeness == EpubCompleteness.COMPLETE
```

同时，生产提取流程负责以下额外约束：

- 超过总容量时，`text` 为 null。
- 无正文时，`text` 为 null。
- 部分正文及不可靠正文不满足完整性判断。
- 失效版本及关闭会话无法完成新的提取。

因此，正常生产执行路径中：

| 情况 | `completeText` |
|---|---|
| 完整且不超过65536 | 可以取得 |
| 完整且65537至2000000 | 可以取得，交给切分流程 |
| 超过2000000 | null |
| 正文缺失 | null |
| 边界不可靠 | null |
| 无可读正文 | null |
| 失效版本重新提取 | 抛出异常 |
| 已关闭会话重新提取 | 抛出异常 |

这部分没有错误阻止需要切分的长正文。

但仍有两个前置条件：

1. 上游必须正确判断正文归属及完整性，R1–R3 会影响这一基础。
2. 正式提交时必须确认结果属于当前有效会话和最新选择，详见 R6。

**当前 `completeText` 可以作为正文内容完整性的保护属性，尚不足以独立承担第六阶段全部正式导入校验。**

## 4.5 第五阶段实际调用成本

### 初始目录展示

`EpubParser.openFile()` 完成容器、OPF 及初始目录解析后即可返回会话。

正常 Nav、NCX 初始目录加载不需要提前解析全部正文 XHTML。

可以先使用：

```kotlin
book.directorySnapshot
```

获得暂定目录树。

当前新增测试也明确检查了初始正文读取次数为0。

### validateDirectory 的成本

`hasSelectableChapter()` 优先检查叶节点。

找到第一个具有可信正文的候选章节后即可停止。

在新增的8资源测试中，预期只读取两个正文资源。这与源码中的起点及下一边界定位流程一致。

但是以下情况可能增加实际成本：

- 前面大量锚点失效。
- 有效章节位于目录末尾。
- 没有可用叶节点，需要检查父级独立正文。
- Nav 与 NCX 均失效。
- 某个章节跨越多个正文为空的资源。

最坏情况下仍可能解析全部候选目录相关资源，并受到128 MiB 任务预算限制。

第五阶段可以先展示暂定目录，在后台完成验证后再确认最终目录版本和选择状态。

### 获取父级完整子树的成本

当前：

```kotlin
chapterUnits(parentId)
```

会执行完整子树的 `resolve()`。

即便调用：

```kotlin
chapterUnits(parentId, false)
```

为了计算父级独立正文，仍然需要解析子范围。

因此：

| 操作 | 可能成本 |
|---|---|
| 读取目录标题 | 低，不需要正文解析 |
| 展开目录树 | 可以只使用初始节点 |
| 搜索标题 | 可以直接基于目录树 |
| 解析单个普通叶节点 | 通常涉及当前及下一边界资源 |
| 取得父级独立正文 | 可能涉及整个子树 |
| 勾选大型父级 | 可能解析大量 XHTML |
| 扫描补充正文 | 可能遍历全部线性资源 |
| 全目录批量统计 | 受 R4、R5 影响 |

因此，第五阶段不能在 `LazyColumn` 每一行组合时直接调用 `chapterUnits()` 或 `countChapter()`。

### 父级三态复选框

当前统一正文单元足以表达正常三态。

例如：

```text
父级独立正文 P
子级 A
子级 B
子级 C
```

| 已选单元 | 父级状态 |
|---|---|
| 无 | 未选 |
| P | 半选 |
| A、B | 半选 |
| A、B、C | 半选，P 未选 |
| P、A、B、C | 全选 |

纯分组节点不包含独立正文时，选中所有可用子节点即可表示该分组全部可用正文被选中。

不可用节点应明确显示失败状态，不能将全部可用正文已选择等同于整本书已完整覆盖。

建议第五阶段明确区分：

- 全部可选单元是否已经勾选。
- 当前子树是否存在不可用正文。
- 实际合计是否完整。
- 是否真正覆盖全部线性 Spine 位置。

这些状态当前模型基本具备表达能力。

### 搜索、折叠及隐藏选择

可以直接使用完整目录树建立标题搜索结果。

已选内容通过独立的 `Set<EpubTextUnitId>` 保存，因此：

- 搜索结果变化不会强制丢失选择。
- 折叠目录不需要清除隐藏节点。
- 移除一个共享别名不会自动移除其他已选别名。
- 合计继续由底层统一执行位置去重。

### 批量统计及快速选择调度

建议第五阶段采用：

1. 优先统计当前可见的章节。
2. 对相邻章节进行有限批次的 `countChapters()`。
3. 大型子树由用户展开或选择后再解析。
4. 补充正文按用户需要单独扫描。
5. 新选择产生时取消旧合计任务。
6. 通过目录版本和选择请求序号过滤旧结果。
7. 关闭会话时取消关联任务。

当前 `Mutex` 保证单会话串行执行，协程取消可以使等待中的任务退出。

单会话串行意味着大量后台统计可能阻塞用户新发起的选择合计，因此第五阶段仍需安排任务优先级。

### 是否需要额外公共接口

目前无需重新设计整体模型。

建议重点完善：

- 当前有效选择的正式提交校验。
- 单章结果与全书警告分离。
- 批量统计的重叠资源复用。
- 父级单元异常状态及未知范围处理。

渐进式子树单元加载属于后续可考虑的性能优化，暂时无需强制新增复杂分页接口。

---

# 5. 回归测试评价

## 5.1 实际测试数量

使用 HEAD 中的测试源码与当前工作区 `app/src/test` 中的 `@Test` 声明进行静态统计。

| 范围 | 修复前 HEAD | 当前工作区 | 增量 |
|---|---:|---:|---:|
| 全部单元测试 | 235 | 260 | +25 |
| EPUB 单元测试 | 20 | 45 | +25 |
| 非 EPUB 单元测试 | 215 | 215 | 0 |

新增测试数量与开发报告一致。

未发现新增的 `@Ignore` 标记。

**260 是源码中的测试声明数量，没有对应当前工作区版本的真实 CI 成功报告。**

## 5.2 EPUB 测试文件数量

| 测试文件 | 测试数量 |
|---|---:|
| EpubChaptersTest | 6 |
| EpubContainerTest | 6 |
| EpubPathAndXmlTest | 4 |
| EpubTextTest | 4 |
| EpubSelectionRegressionTest | 9 |
| EpubDirectoryRegressionTest | 8 |
| EpubFormatRegressionTest | 5 |
| EpubCapacityRegressionTest | 3 |
| 合计 | **45** |

## 5.3 新增25个回归测试有效性

### EpubSelectionRegressionTest，9个

| 源码行 | 测试场景 | 评价 |
|---|---|---|
| 12 | 缺失、重复及末尾坏边界 | 有效，检查范围、完整性及关联警告 |
| 43 | 父级跨文件坏边界 | 有效，检查实际安全前缀及禁止完整导入 |
| 64 | 父级独立正文、嵌套单元及排除中间章节 | 有效，正文和切片断言较完整 |
| 101 | 无效子节点不能变成父级正文 | 有效，缺少混合重复 Spine 情况 |
| 117 | 非线性子章节独立包含与排除 | 有效 |
| 141 | 同范围别名的独立选择 | 有效，缺少别名之间不可定位节点 |
| 162 | 补充正文混选、跨会话、关闭及容量 | 有效 |
| 196 | 部分正文缺失且已知正文超限 | 有效，检查两个独立状态及失败位置 |
| 225 | Unicode、引用前缀、段内锚点及联合提取 | 有效 |

该文件整体质量较高，大部分测试直接使用构造的 EPUB 文件进入生产解析、选择及提取流程，并检查最终正文内容。

### EpubDirectoryRegressionTest，8个

| 源码行 | 测试场景 | 评价 |
|---|---|---|
| 19 | 全坏 Nav 回退 NCX 或 Spine | 有效，含旧版本拒绝及缓存状态 |
| 46 | 纯分组目录提前停止验证 | 有效，检查实际读取和构建次数 |
| 61 | 不可用 Spine 位置及正常 fallback | 有效，包含实际重复出现位置 |
| 92 | 长 fallback 链、循环及取消 | 有效，直接测试生产解析器并检查访问次数 |
| 124 | 仅存在不可用线性位置 | 有效 |
| 138 | 批量及单章边界复用 | 有效，但仅覆盖单一正文资源 |
| 159 | 标题权重及 LRU 淘汰 | 有效，检查实际读取次数 |
| 182 | 等待统计任务取消 | 有价值，存在少量调度时序依赖 |

第182行的取消测试使用 `async`、`yield()` 及工作量计数判断任务进度。

它能够验证取消后会话继续可用，但不能完全确保所有运行环境下取消目标都处于确定的 Mutex 等待阶段。

以后可以通过可控同步点提高测试确定性，现阶段不必因此否定该测试。

### EpubFormatRegressionTest，5个

| 源码行 | 测试场景 | 评价 |
|---|---|---|
| 12 | DOCTYPE、合法文本、内部子集及 XML 限制 | 有效 |
| 41 | 严格 XML/HTML 编码及冲突 | 有效 |
| 68 | OPF、Nav、NCX、正文实际字节编码 | 有效，端到端测试 |
| 97 | 引用、列表、空锚点及最终偏移 | 有效 |
| 110 | 同一个资源采用不同解码策略 | 有效，验证实际缓存隔离 |

需要补充 XML 1.1 换行形式及 HTML 原始文本伪声明场景。

### EpubCapacityRegressionTest，3个

| 源码行 | 测试场景 | 评价 |
|---|---|---|
| 12 | 默认编辑器及总容量临界值 | 有效，采用真实默认容量 |
| 33 | 最终分隔符、零正文及短章节 | 有效 |
| 53 | 父级非连续区间差集 | 辅助算法测试有效，尚未覆盖完整 EPUB 流程 |

### 总体评价

25个新增测试均实际调用生产代码或生产辅助算法。

未发现仅重复验证测试自身逻辑、完全没有经过对应生产实现的空壳测试。

不过，测试覆盖尚不足以证明所有组合场景可靠。

## 5.4 两个既有测试调整专项评价

### 调整一：NCX 坏锚点移到后一个资源

位置为 [EpubChaptersTest.kt:62–85](app/src/test/java/me/aireader/app/epub/EpubChaptersTest.kt#L62)。

原测试同时覆盖：

- 纯分组。
- 共享起点。
- 重复目录 ID。
- 非连续的 A、C 选择。
- 乱序的 B。
- 同资源末尾坏锚点。

修复后的边界可信度规则会使同资源坏锚点影响前面的可信范围，因此原有测试继续期待完整 Gamma 正文已经不符合新的保守边界处理。

将坏锚点移到后一个资源，可以让 Gamma 具有安全的跨文件前缀。

修改后仍然保留：

```kotlin
assertEquals("Alpha\n\nGamma", ...)
```

以及：

- 单独选择别名的完整正文断言。
- 缺失章节不可用状态断言。
- 缺失锚点警告断言。
- 重复目录 ID 警告断言。

同时，新增的 `missingAndDuplicateBoundariesNeverExtendThePreviousChapter()` 已经覆盖了原来同文件末尾坏锚点的核心失败场景。

**评价：调整合理，没有单纯降低原有正文验证强度。**

需要注意，原 NCX 中“乱序、分组、别名、同文件末尾坏锚点”全部同时存在的组合，没有以完全相同的形式保留。建议后续单独补充组合测试。

### 调整二：补充正文数量改为未知归属及扫描不完整

位置为 [EpubPathAndXmlTest.kt:41–61](app/src/test/java/me/aireader/app/epub/EpubPathAndXmlTest.kt#L41)。

旧断言：

```kotlin
assertEquals(2, book.uncoveredLinearText().size)
```

新断言：

```kotlin
assertFalse(scan.complete)
assertTrue(scan.entries.isEmpty())
assertTrue(
    scan.uncertainSpineIndices.containsAll(listOf(0, 1))
)
```

原样本本身包含重复 Spine 位置以及无法可靠处理的 `xml:base` 目录目标。

这些正文缺少可靠归属，继续作为普通补充正文提供选择存在风险。

新断言同时验证了：

- 扫描不完整。
- 没有错误提供正常补充正文。
- 保留具体未知 Spine 位置。

另外，新补充正文混选测试已覆盖正常情况下产生两个补充条目的行为。

**评价：调整合理，针对异常场景的验证强度有所提高。**

## 5.5 非连续父级独立正文端到端样本

目前 [EpubCapacityRegressionTest.kt:53–57](app/src/test/java/me/aireader/app/epub/EpubCapacityRegressionTest.kt#L53) 验证了：

```text
父级范围 [0,25)

子级范围 [5,10)
         [15,20)

父级独立范围
[0,5)
[10,15)
[20,25)
```

这个测试能够证明差集辅助算法在给定有序子范围时保留多个独立区间。

但没有验证：

- 实际 Nav/NCX 是否产生对应范围。
- `resolve()` 是否保留这些范围。
- `chapterUnits()` 是否完整返回。
- 排除子章节后是否按预期合并实际正文。
- 最终统计与实际导入是否一致。

考虑到常规 EPUB 章节范围通常由连续起点推导，真实合法样本的独立区间形成条件相对特殊。

**缺少这一真实端到端样本本身不构成第五阶段阻断问题，可以留待第七阶段。**

不过 R2 的歧义父级污染问题必须单独补充可构造的端到端回归样本。

## 5.6 建议优先补充的回归场景

按优先级排列：

1. 不可定位节点夹在同一起点的两个别名之间。
2. 首次非线性、后次线性的重复 Spine 子节点。
3. 四层父级树中末级歧义节点的未知正文传播。
4. 目录首项失效，后续一个或多个资源属于未知区间。
5. 大量不可用 Spine 位置的批量统计警告规模。
6. 多个跨文件共享范围的实际读取次数。
7. 跨会话相同字符串章节 ID。
8. 混合当前会话与其他会话单元 ID。
9. 未知单元 ID、已关闭会话的旧提取结果。
10. XML 1.1 换行及 HTML 原始文本伪声明。

---

# 6. 安全及资源管理评价

## 6.1 此前两个 CI 失败修复

已经直接比较基线提交 `7a99334` 的实际差异。

### 章节反向选择集合

[EpubChaptersTest.kt:24–28](app/src/test/java/me/aireader/app/epub/EpubChaptersTest.kt#L24) 仍显式构造：

```kotlin
linkedSetOf(ids[2], ids[0])
```

以及：

```kotlin
linkedSetOf(ids[0], ids[2])
```

没有恢复此前不兼容的 `selected.reversed()` 调用。

### SAX 包装异常

[EpubXml.kt:115–121](app/src/main/java/me/aireader/app/epub/EpubXml.kt#L115) 仍保留：

```kotlin
val epubFailure = generateSequence(failure.cause) {
    it.cause
}.filterIsInstance<EpubException>()
    .firstOrNull()
```

发现原始 `EpubException` 时继续抛出原始业务错误。

**两个此前 CI 修复均已保留。**

## 6.2 ZIP、路径及实际解压保护

| 机制 | 源码位置 | 本轮评价 |
|---|---|---|
| ZIP 文件总大小限制 | Archive 79–84 | 保留 |
| 中央目录预检查 | Archive 113–153 | 保留 |
| 实际目录记录数量检查 | Archive 138–151 | 保留 |
| ZIP 条目数量限制 | Archive 90–103 | 保留 |
| 重复规范路径拒绝 | Archive 98–100 | 保留 |
| 单资源实际字节限制 | Archive 25–40、48–64 | 保留 |
| 单任务实际解压预算 | Archive 16–23、31–36 | 保留 |
| CRC 校验 | Archive 58–63 | 保留 |
| 内部路径规范化 | Path 11–64 | 保留 |
| 百分号解码及非法路径拒绝 | Path 38–62 | 保留 |
| 加密正文拒绝 | Session 206–212 | 保留 |

本轮没有修改 `EpubArchive.kt` 和 `EpubPath.kt`。

新选择、统计及扫描路径仍通过 `archive.read()` 使用同一个任务预算。

`tryIndex()` 遇到没有资源标识的任务级 `LIMIT` 时会重新抛出，不会将整个任务预算耗尽错误静默降级为一个普通资源失败。

R5 会造成重复消耗预算，但没有绕过预算。

## 6.3 XML 安全

已经保留：

- 非验证模式。
- 外部普通实体关闭。
- 外部参数实体关闭。
- 设置后回读验证。
- 安全功能设置失败时抛出 `UNSAFE_XML`。
- 外部实体解析拒绝。
- `skippedEntity` 拒绝。
- XInclude 命名空间拒绝。
- XML 节点总量限制。
- XML 深度限制。
- SAX 包装异常原始错误码恢复。

常规简单旧式 DOCTYPE 在实际 SAX 解析前被移除，不需要访问外部 DTD。

未发现新增的明确外部实体访问路径。

R7 所述 XML 1.1 处理差异需要补齐，不应据此直接宣称 Android 已存在可利用的外部实体漏洞。

## 6.4 HTML、XHTML 及 DOM 限制

[EpubText.kt:13–46](app/src/main/java/me/aireader/app/epub/EpubText.kt#L13) 继续执行：

1. 严格解码。
2. DOM 构建前标记数量检查。
3. Jsoup 最大深度配置。
4. 实际 DOM 节点数量检查。
5. 实际 DOM 深度检查。
6. 正文及锚点容量检查。

`Jsoup.parse(decoded, "", parser)` 使用已经解码完成的字符串，避免再次隐式探测源字节编码。

需要保留的运行风险：

- 解码后的字符串与原始 ByteArray 在一定时间内同时存在。
- Jsoup 建树阶段可能早于事后 DOM 数量检查发生分配。
- 单次 CharsetDecoder 及 Jsoup 内部操作不能保证立即响应协程取消。

这些属于第七阶段内存、兼容性和运行时行为验证范围。

## 6.5 默认容量参数

通过对照 HEAD 中的 `EpubLimits` 与当前源码，默认限制及其允许上限保持一致。

| 参数 | 当前默认值 | 评价 |
|---|---:|---|
| archiveBytes | 100 MiB | 未改变 |
| entries | 20,000 | 未改变 |
| centralDirectoryBytes | 12 MiB | 未改变 |
| metadataBytes | 2 MiB | 未改变 |
| contentBytes | 4 MiB | 未改变 |
| taskBytes | 128 MiB | 未改变 |
| chapters | 10,000 | 未改变 |
| directoryDepth | 64 | 未改变 |
| nodes | 100,000 | 未改变 |
| domDepth | 128 | 未改变 |
| anchors | 16,000 | 未改变 |
| indexChars | 4,000,000 | 未改变 |
| cacheWeight | 4,000,000 | 未改变 |
| cacheEntries | 32 | 未改变 |
| selectionChars | 2,000,000 | 未改变 |
| 单份编辑器容量 | 65,536 | 未改变 |

实际编辑器和一次导入总容量继续来自 [DocumentImport.kt:30–40](app/src/main/java/me/aireader/app/DocumentImport.kt#L30)。

没有擅自扩大正文、缓存或导入容量。

## 6.6 缓存、取消及关闭

### 正文缓存

LRU 条目数量与权重双重限制有效。

轻量定位表通过目录节点数量受到约束，标题最长256个 UTF-16 单元。长期定位表没有保存全部 XHTML 正文。

`Resolution`、完整父子范围及任务最近正文索引主要由单次 `Work` 持有，不会全部长期保存在会话目录状态中。

R4 的批量统计结果需要单独解决。

### 协程取消

`task()` 使用：

```kotlin
withContext(Dispatchers.Default)
mutex.withLock
context.ensureActive()
```

解析、资源读取、范围遍历、fallback 遍历等主要循环保留取消检查。

取消异常被单独重新抛出。

取消后已经完整建立的可靠定位表可以继续复用；从源码看，没有将尚未完全构建的定位表直接写入会话缓存。

### 会话关闭

`close()` 使用 `closeLock` 和 `closed` 状态，继续保持幂等。

关闭时清除：

- 正文 LRU。
- 缓存累计权重。
- 目录定位表。
- 补充扫描结果。
- 补充正文单元表。
- ZIP 归档资源。

等待中的新任务在取得执行机会后会检查关闭状态。

`openFile()` 继续保持调用方文件所有权。

`openStream()` 创建的临时文件依然由解析器负责释放，正常关闭、异常和取消路径均保留相应处理。

R6 中已经返回的结果对象生命周期需要单独约定，不影响 ZIP 文件本身的资源释放。

## 6.7 Android minSdk 及 JDK 17 静态兼容性

已核实实际配置：

| 配置 | 当前值 |
|---|---|
| minSdk | 26 |
| Kotlin | 2.1.20 |
| Java sourceCompatibility | 17 |
| Java targetCompatibility | 17 |
| Kotlin jvmTarget | 17 |
| JUnit | 4.13.2 |
| Jsoup | 1.24.1 |
| Coroutines | 1.10.2 |
| GitHub Actions Java | 17 |

新增主要使用：

- `UUID.randomUUID()`
- `Collections.unmodifiableList()`
- `Collections.unmodifiableMap()`
- `TreeMap.ceilingEntry()`
- `TreeMap.higherEntry()`
- `TreeMap.tailMap()`
- `Map.putIfAbsent()`
- `CharsetDecoder`
- Kotlin 标准库集合及正则表达式接口

结合现有配置与 Android 官方 [TreeMap API](https://developer.android.com/reference/java/util/TreeMap)、[Map API](https://developer.android.com/reference/java/util/Map) 检查，未发现明显要求高于 minSdk 26 的新增 Java API 调用。

也未发现重新引入此前不兼容的集合 `reversed()` 使用方式。

**这是静态兼容性评价，不能代替 GitHub Actions 编译、单元测试及 Android 设备运行。**

---

# 7. 是否需要继续修复

## 7.1 第五阶段前必须修复

建议限定为以下四个明确根因：

| 优先级 | 修复内容 | 验收标准 |
|---|---|---|
| P1 | R1 共享起点绕过不可定位边界 | 同起点别名不能恢复不可信正文 |
| P1 | R2 混合线性重复 Spine 子节点 | 取消子节点后，未知正文不能进入父级独立单元 |
| P1 | R3 首个坏章节跨文件未知归属 | 未知后续资源及前缀不能成为正常补充正文 |
| P1 | R4 全书警告重复保存 | 批量统计不产生 N×W 级长期警告引用 |

这四项均有具体执行路径及可构造的回归场景。

无需重新开发整个 EPUB 解析器。

另外建议在同一轮修复中处理：

- R5 跨资源重复读取。
- R7 XML 1.1 序言识别差异。
- 明确 R6 新旧接口及提交校验的使用边界。

## 7.2 第五阶段联动时可以处理

以下内容属于底层与界面的协作约定：

- 暂定目录展示与最终目录验证切换。
- 目录版本变化后清除旧选择和旧统计状态。
- 优先统计可见章节。
- 父级子树异步加载。
- 不可用节点及部分正文的展示方式。
- 共享正文别名的选择提示。
- 搜索、折叠及隐藏节点的选择保留。
- 快速选择产生的旧任务取消和请求序号过滤。
- 只使用版本化正文单元作为正式选择来源。
- R9 缓存结果集合不可变保护。

这些工作不需要提前实现第五阶段 UI。

## 7.3 第七阶段兼容性及性能测试时处理

建议继续按原计划保留：

- 真实 EPUB 2、EPUB 3 出版物兼容性。
- 非连续父级独立正文的真实样本。
- Android SAX 实现差异。
- Android `ZipFile` 表现。
- SAF 提供器读取及取消。
- Jsoup 建树内存峰值。
- 大型目录首次验证耗时。
- 多层、超长、复杂正文的实际性能。
- 大文件缓存命中率。
- 极端编码及 HTML 元数据兼容性，包括 R8。
- Debug、Release 及 R8 后的 Android 运行表现。

## 7.4 不需要立即处理的可选优化

以下内容不构成本轮缺陷：

- 将显示字数改为字素簇数量。
- 将所有章节正文提前解析完毕。
- 为每个目录节点永久保存完整子树正文范围。
- 通过扩大默认缓存上限解决统计性能。
- 将正文缓存权重设计成精确堆内存字节数。
- 改为多会话或单会话并行解析。
- 重写当前整个正文单元选择模型。
- 提前开发第五、第六阶段 UI。

现有整体架构可以继续使用。

---

# 8. 最终结论

## **结论 C：仍存在重要核心算法或公共接口缺陷，暂不建议进入第五阶段。**

作出此结论的主要依据如下。

### 第一，正文边界保护尚未覆盖全部选择入口

同文件坏锚点、末尾坏锚点、重复锚点和普通跨文件安全前缀已经得到有效修复。

但共享起点、混合线性重复 Spine 和首个坏章节跨文件归属仍然存在能够取得不可靠完整正文的路径。

这些问题涉及用户最终实际导入的内容。

### 第二，父级独立正文仍存在明确污染反例

第五阶段计划支持父级本级正文、排除子章节及多层三态复选框。

R2 中的执行路径会使用户已经取消的未知子正文通过父级单元重新出现，并可能被判定为完整。

这一问题必须由 EPUB 底层解决。

### 第三，批量统计存在新的高内存成本

原有同资源重复构建边界表已经得到解决。

但批量返回每章的整套全书警告，将在异常目录中造成平方级集合引用数量，不符合当前大型目录场景及移动端资源目标。

### 第四，正式导入保护还需要明确生命周期约束

新单元 ID 具备可靠的会话身份和目录版本。

但旧字符串选择入口以及已经取得的旧提取结果，仍需明确正式导入时的有效性检查。

---

**当前修复成果应当保留。建议继续进行一轮范围有限的针对性补充修复。**

优先解决 R1–R4，并补齐相应回归测试。完成后再次进行限定范围的源码复审和 GitHub Actions 验证。

无需重新进行无范围限制的全面 EPUB 审查，也无需推翻现有解析器架构。

---

# 9. 工作区及验证状态

## 9.1 工作区状态

本轮复审开始与结束时，Git 状态一致。

| 操作 | 实际执行情况 |
|---|---|
| 阅读 AGENTS.md | 已完成 |
| 完整阅读 requirements.md | 已完成 |
| 检查实际 Git 基线 | 已完成 |
| 检查源码及 Git Diff | 已完成 |
| 阅读新增未跟踪 Kotlin 文件 | 已完成 |
| 静态核对测试数量 | 已完成 |
| 逐项追踪生产执行路径 | 已完成 |
| 构造最小反例并静态推演 | 已完成 |
| `git diff --check HEAD` | 已完成，未发现错误 |
| 修改生产代码 | 未执行 |
| 修改测试代码 | 未执行 |
| 修改项目配置 | 未执行 |
| 修改 AGENTS.md | 未执行 |
| 修改 requirements.md | 未执行 |
| 创建或修改报告文件 | 未执行 |
| Git 提交或推送 | 未执行 |
| 本地 Gradle 编译 | 未执行 |
| 本地单元测试 | 未执行 |
| 安装 JDK、Gradle、Android SDK | 未执行 |
| 搭建临时 JVM 环境 | 未执行 |
| GitHub Actions 构建 | 未执行 |
| 第五、第六阶段开发 | 未执行 |

## 9.2 最终验证声明

- 当前源码共有 **260 个单元测试，其中 EPUB 45 个**。
- 本次补充修复新增 **25 个回归测试**，调整 **2 个既有测试**。
- 此前两个 CI 修复均已保留。
- 未取得当前工作区版本的 GitHub Actions 成功报告。
- 未验证当前版本编译成功。
- 未验证260个单元测试全部通过。
- 未进行 Android 真机安全、内存或性能验证。
- 本报告中的反例属于源码执行路径静态推演，没有伪装成实际运行结果。

**本轮独立源码复审已完成。工作区保持原状，未修改任何项目文件。**