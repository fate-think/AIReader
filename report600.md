# AIReader 阅读模式选择面板紧急专项修复报告

**列表滚动与外层弹窗拖动手势隔离**

已完整阅读 `AGENTS.md` 和 `requirements.md`，完成本次专项源码修复、回归测试源码编写及静态检查。

本次仅修改阅读模式选择面板相关代码，未扩大开发范围。

---

## 1. 最终结论

| 项目 | 实际结果 |
|---|---|
| 是否定位实际手势冲突根因 | ✅ 已通过项目及依赖源码定位 |
| 列表手势隔离修复 | ✅ 已实现独立 Compose 输入根 |
| 列表顶部及底部保护 | ✅ 已实现 |
| 短列表保护 | ✅ 已实现 |
| 快速反向滑动保护 | ✅ 已实现 |
| 惯性滚动保护 | ✅ 保留原生滚动机制并隔离外层 |
| 顶部手柄原有拖动能力 | ✅ 保留原有实现 |
| 阅读模式业务保护 | ✅ 原有业务逻辑未修改 |
| EPUB 冻结成果保护 | ✅ 完整保留 |
| 是否新增回归测试 | ✅ 新增 6 个 Android 设备测试 |
| 是否存在剩余问题 | 暂未发现明确的源码问题，实际运行效果待验证 |
| 是否建议进入 CI 验证 | **建议进入** |

**当前状态为源码修复完成、静态检查通过，尚未进行实际编译及真机验证。**

---

## 2. 实际开发基线

### 2.1 Git 状态

| 项目 | 实际结果 |
|---|---|
| 当前分支 | `fulltest` |
| 远程跟踪分支 | `origin/fulltest` |
| 本地与远程跟踪分支差异 | 领先 0，落后 0 |
| 修复前已跟踪工作区 | 干净 |
| 修复前暂存区 | 干净 |
| 原有未跟踪文件 | `requirements.md` |
| 是否切换分支 | 否 |
| 是否回退提交 | 否 |

修复前 HEAD：

```text
a57cd9225f656f26a1ec827cdfda59f209740334
```

Git tree：

```text
6bae357fa05ed89f5146948597dfcaa3cc28533d
```

### 2.2 与第六阶段冻结基线的关系

第六阶段冻结提交：

```text
035e6a4b1fa9bbafe8c659a8beb400fa5935622b
```

当前 HEAD 与冻结提交之间存在以下差异。

| 文件 | 差异 |
|---|---|
| `README.md` | 文档更新 |
| `README_zh.md` | 文档更新 |
| `app/build.gradle.kts` | 版本号更新 |

版本变化如下。

| 配置 | 第六阶段冻结版本 | 当前版本 |
|---|---:|---:|
| versionCode | 56 | 58 |
| versionName | 2.9.0 | 2.9.2 |

上述差异合计增加 129 行、删除 413 行。

本次以当前 `fulltest` 分支的实际源码为开发基础，完整保留冻结提交之后的修改。

原有未跟踪文件 `requirements.md` 保持不变。

---

## 3. 实际问题根因

### 3.1 阅读模式面板真实源码结构

已确认以下调用关系。

| 功能 | 实际源码位置 |
|---|---|
| 阅读页面阅读模式入口 | `MainActivity.kt` 第 944–945 行 |
| 阅读模式弹窗调用 | `MainActivity.kt` 第 1305–1311 行 |
| 阅读模式选择面板 | `ReaderConfigurationSheets.kt` 中的 `ReaderModeSheet` |
| 三种主要分类 | `ReaderModeTab` |
| 高级分类及模式归属 | `AdvancedPromptRegistry.kt` |
| 阅读模式列表 | `LazyColumn` |
| 列表滚动状态 | `rememberLazyListState()` |
| 外层弹窗 | `ModalBottomSheet` |
| 阅读模式保存 | `ReaderViewModel.selectMode()` |

修复前的实际结构为：

```text
ModalBottomSheet
└── Column
    ├── 选择阅读模式标题
    ├── 当前阅读模式
    ├── 分类切换组件
    └── LazyColumn
        ├── 阅读模式选项
        ├── 自定义模式
        └── 高级分类及子项
```

外层弹窗和内部列表处于同一个 Compose 输入根，内部列表没有独立的手势隔离机制。

### 3.2 Material 3 实际版本及手势实现

通过项目依赖配置和现有本地依赖源码、BOM 文件核对，确认：

| 依赖 | 版本 |
|---|---|
| Compose BOM | `2025.04.01` |
| Material 3 | `1.3.2` |

检查了以下依赖源码。

- `ModalBottomSheet.kt`
- `SheetDefaults.kt`
- `PointerInteropFilter.android.kt`
- `AndroidView.android.kt`
- `AndroidViewHolder.android.kt`

确认存在两条手势竞争路径。

#### 路径一：嵌套滚动竞争

Material 3 的 `ModalBottomSheet.kt` 第 224–232 行安装了外层嵌套滚动连接。

`SheetDefaults.kt` 第 349–385 行实现了相应的滚动处理。

| 回调 | 实际行为及影响 |
|---|---|
| `onPreScroll` | 半展开时，外层弹窗可以优先消费向上的滑动量 |
| `onPostScroll` | 列表无法消费的剩余滑动量可以继续传给弹窗 |
| `onPreFling` | 满足条件时，外层可以接管惯性滚动 |
| `onPostFling` | 将剩余速度传给弹窗的状态调整逻辑 |

这能够解释以下真机现象。

- 半展开时向上滑动列表，弹窗同时展开。
- 列表到达顶部后继续下拉，弹窗被拖动。
- 列表到达边界后，剩余滑动量影响外层位置。
- 快速滑动结束时，弹窗可能进入状态调整动画。

#### 路径二：外层直接拖动竞争

Material 3 的 `ModalBottomSheet.kt` 第 263–269 行还存在独立的 `draggable`。

其中包含：

```kotlin
enabled = sheetState.isVisible
startDragImmediately = sheetState.anchoredDraggableState.isAnimationRunning
onDragStopped = { settleToDismiss(it) }
```

当弹窗处于动画过程中，外层拖动识别器可能立即参与下一次手势。

因此，仅增加嵌套滚动剩余量拦截，仍然存在快速连续滑动、反向滑动期间的直接拖动竞争风险。

当前使用的 Material 3 版本也没有提供适合本次需求的列表区域专用拖动关闭参数。

### 3.3 与 EPUB F5.1-06 的关系

已阅读当前 `EpubSelectionSheet.kt` 中的以下实现。

- `EpubSheetInputRoot`
- `EpubSheetScrollBoundary`
- `AbstractComposeView`
- `AndroidView`
- `dispatchTouchEvent`
- `rememberUpdatedState`
- 稳定 View ID

同时阅读了现有 `EpubSelectionSheetGestureTest.kt` 设备测试，并检查了与第五阶段冻结提交相关的源码差异。

两者具有相同的底层手势竞争机制，但交互要求存在区别。

| 项目 | EPUB 章节选择面板 | 阅读模式选择面板 |
|---|---|---|
| 独立输入根 | 已采用 | 本次采用 |
| 隔离范围 | 面板主要内容区域 | 仅阅读模式列表 |
| 半展开状态 | 跳过 | 必须保留 |
| 顶部拖动手柄 | 不显示 | 必须保留 |
| 关闭行为 | 专门控制 | 保持原有机制 |
| 列表原生滚动 | 保留 | 保留 |

因此，本次采用 EPUB 已有的输入隔离机制，并将隔离范围限制在阅读模式列表内部。

---

## 4. 最终修复实现

### 4.1 修复后的结构

修改文件：

`app/src/main/java/me/aireader/app/ReaderConfigurationSheets.kt`

新增两个局部实现。

```kotlin
ReaderModeScrollBoundary
ReaderModeList
```

修复后结构如下。

```text
ModalBottomSheet
├── 原有顶部拖动手柄
└── Column
    ├── 选择阅读模式标题
    ├── 当前阅读模式
    ├── 分类切换组件
    └── ReaderModeList
        └── AndroidView
            └── AbstractComposeView
                └── LazyColumn
                    ├── 信息提取
                    ├── 常用总结
                    ├── 高级分类
                    └── 自定义模式
```

列表拥有独立 Compose 输入根，外层标题、当前模式、分类切换组件和顶部手柄继续使用原有输入根。

### 4.2 独立触摸事件分发

在独立 `AbstractComposeView` 中实现：

```kotlin
override fun dispatchTouchEvent(event: MotionEvent): Boolean {
    val handled = super.dispatchTouchEvent(event)
    if (handled && event.actionMasked == MotionEvent.ACTION_DOWN) {
        parent?.requestDisallowInterceptTouchEvent(true)
    }
    return handled
}
```

列表接收到有效的触摸按下事件后，向父级请求禁止拦截。

根据当前 Compose 的 `PointerInteropFilter` 实现，后续移动事件可以在 `Initial` 阶段交给内部 View 处理，避免外层弹窗在普通拖动识别阶段接管手势。

该处理具有以下特点。

- 保留列表点击事件。
- 保留原生滑动识别。
- 保留原生惯性滚动。
- 不依赖固定滑动距离。
- 不根据列表是否可以继续滚动决定是否隔离。
- 手指移出列表区域后，继续沿原有触摸事件序列处理。

### 4.3 列表顶部及底部边界

新增局部滚动边界：

```kotlin
private object ReaderModeScrollBoundary : NestedScrollConnection {
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource
    ) = Offset(0f, available.y)

    override suspend fun onPostFling(
        consumed: Velocity,
        available: Velocity
    ) = Velocity(0f, available.y)
}
```

由列表优先完成自身滚动，随后处理剩余纵向位移及剩余速度。

同时，独立输入根没有建立返回外层弹窗的嵌套滚动桥接。

这使外层弹窗无法通过原来的列表嵌套滚动路径优先消费上滑，也避免列表边界剩余量及惯性结束事件继续进入外层状态调整逻辑。

### 4.4 短列表保护

在列表修饰符中保留独立命中区域：

```kotlin
.pointerInput(Unit) {}
.nestedScroll(ReaderModeScrollBoundary)
```

覆盖列表内部的选项间距和底部留白。

即使内容较少、列表没有可用滚动范围，也继续使用同一套输入隔离机制。

没有无条件消费全部 pointer 事件。

### 4.5 快速反向滑动及惯性滚动

继续使用原有：

```kotlin
LazyColumn
rememberLazyListState()
```

没有替换 Compose 原生滚动物理机制，也没有自行计算滑动速度。

独立输入根将列表的滚动、惯性及再次触摸处理限制在列表内部，降低外层弹窗 `settle` 和直接拖动识别器参与后续手势的风险。

### 4.6 手势取消

触摸事件继续由原生 View 和 Compose 输入系统分发。

已核对当前 `PointerInteropFilter.android.kt` 中的取消及重置逻辑。

正常抬起或触摸取消后，框架会重置当前事件序列对应的拦截状态。

本次没有额外创建长期保存的拖动标志，也没有增加需要手动复位的业务状态。

### 4.7 顶部手柄及弹窗行为

以下原有实现均保留。

- 默认顶部拖动手柄。
- 半展开状态。
- 完全展开状态。
- 原有最大高度 `0.82f`。
- 原有 `weight(1f, fill = false)`。
- 原有关闭回调。
- 原有返回键处理。
- 原有非列表区域拖动能力。

没有调用 `expand()` 强制恢复位置，没有增加延迟回弹，也没有修改弹窗高度规避冲突。

### 4.8 稳定 View ID

新增资源文件：

`app/src/main/res/values/reader_mode_sheet.xml`

```xml
<resources>
    <item name="reader_mode_sheet_input_root" type="id" />
</resources>
```

各面板使用独立资源 ID。

| 面板 | 稳定 View ID |
|---|---|
| EPUB | `R.id.epub_sheet_input_root` |
| 阅读模式 | `R.id.reader_mode_sheet_input_root` |

两个 ID 相互独立。

已静态检查新增资源定义及引用，未发现重复声明。

### 4.9 Composition 生命周期、主题及状态更新

采用与现有 EPUB 输入根一致的承载方式。

| 项目 | 处理方式 |
|---|---|
| 父级 CompositionContext | 通过 `AndroidView` 的宿主机制继承 |
| MaterialTheme | 沿父级 Composition 传递 |
| 自定义 TTF | 继续使用现有主题及文字组件 |
| 字号及 Density | 继续使用 Compose 环境配置 |
| 多语言 | 继续使用现有 `UiText` |
| LifecycleOwner | 由 AndroidView 宿主关联 |
| SavedStateRegistryOwner | 由 AndroidView 宿主关联 |
| 状态注册 | 使用独立稳定 View ID |
| Composition 释放 | 使用 `AbstractComposeView` 默认脱离窗口释放机制 |
| 最新列表内容及回调 | 使用 `rememberUpdatedState` |

原有 `listState` 继续由 `ReaderModeSheet` 持有。

分类状态、展开状态、当前阅读模式及选择回调仍然沿用原有来源，没有创建第二套业务选择状态，也没有额外长期持有 Activity 或 ViewModel。

上述为源码机制核查结果，实际配置重建和主题显示仍需设备验证。

---

## 5. 回归测试

### 5.1 新增测试文件

```text
app/src/androidTest/java/me/aireader/app/
ReaderModeSheetGestureTest.kt
```

新增 **6 个 Android 设备测试**。

| 测试名称 | 主要验证内容 |
|---|---|
| `partialSheetKeepsBothEdgesAndListScrollIndependent` | 半展开状态、正常滚动、顶部下拉、底部上推 |
| `expandedListRetainsMomentumAndAcceptsImmediateReversals` | 完全展开、惯性滚动、快速连续反向滑动 |
| `leavingListReversingAndCancellingStillAllowsHandleDrag` | 手指移出列表、中途反向、取消手势、恢复手柄拖动 |
| `shortListStaysFixedAndTapClosesThenReopens` | 短列表、选项点击、关闭及重新打开 |
| `tabsAndAdvancedGroupsUpdateTheHostedList` | 三种分类切换、高级分类展开折叠、切换后滚动 |
| `recreationWithOpenListAllowsAnotherRegistration` | 打开面板期间 Activity 重建及再次注册输入根 |

### 5.2 T01–T15 覆盖情况

| 编号 | 场景 | 测试源码覆盖 |
|---|---|---|
| T01 | 列表正常向上滑动 | ✅ |
| T02 | 列表正常向下滑动 | ✅ |
| T03 | 快速滑动及惯性滚动 | ✅ |
| T04 | 快速连续反向滑动 | ✅ |
| T05 | 列表顶部继续下拉 | ✅ |
| T06 | 列表底部继续上推 | ✅ |
| T07 | 短内容或不可滚动列表 | ✅ |
| T08 | 惯性滚动期间再次触摸 | ✅ |
| T09 | 手势中途取消 | ✅ |
| T10 | 点击阅读模式 | ✅ |
| T11 | 高级分类展开折叠 | ✅ |
| T12 | 切换三种主要分类 | ✅ |
| T13 | 主动拖动顶部手柄 | ✅ |
| T14 | 关闭后重新打开面板 | ✅ |
| T15 | 配置重建 | ✅ Activity 重建及重新注册 |

以上表示已编写对应测试源码，尚未执行设备测试。

### 5.3 测试有效性

专项测试参考了 EPUB 的实际触摸注入方式。

#### 从外层弹窗注入触摸

测试通过外层弹窗节点执行：

```kotlin
sheet.performTouchInput { ... }
```

根据列表在窗口中的实际位置计算触摸坐标，覆盖外层 Compose、AndroidView 和内部 Compose 输入根之间的分发路径。

#### 手指尚未抬起时检查位置

每次分段移动后推进测试时钟，并执行：

```kotlin
assertEquals(expectedTop, top(), 0f)
```

因此，如果面板在拖动过程中发生位移，即使之后恢复原位，也会触发位置断言失败。

#### 确认列表真实滚动

通过：

```kotlin
SemanticsProperties.VerticalScrollAxisRange
```

读取列表实际滚动位置。

验证项目包括：

- 向上滑动后滚动位置增加。
- 向下滑动后滚动位置减小。
- 惯性期间滚动位置继续变化。
- 到达顶部及底部后位置保持。
- 短列表确实没有滚动范围。

#### 验证顶部手柄

从原有手柄所在区域注入向上拖动，在手指抬起前及动画结束后分别检查面板位置变化。

用于防止通过禁用整个弹窗拖动能力造成错误通过。

### 5.4 修复前后实际测试声明数量

已分别根据修复前 HEAD 和修复后的工作区源码重新统计 `@Test` 声明。

| 测试类型 | 修复前 | 修复后 | 增量 |
|---|---:|---:|---:|
| JVM 测试 | 357 | 357 | 0 |
| Android 设备测试 | 40 | 46 | +6 |
| **合计** | **397** | **403** | **+6** |

没有删除或跳过已有测试，没有修改原有测试断言，没有增加超时时间。

### 5.5 尚需人工验证的场景

以下项目仍建议实际真机确认。

- 不同屏幕尺寸及字体缩放下的触摸区域。
- 高频连续反向滑动时的视觉稳定性。
- 惯性滚动过程中再次触摸的实际手感。
- 真实阅读模式保存及成功反馈。
- 返回键与原有关闭机制。
- 深色主题、自定义 TTF 和多语言显示。
- 实际屏幕旋转及配置重建。

新增设备测试以竖屏手机、默认字号及关闭软键盘为运行条件。

---

## 6. 修改范围及冻结保护

### 6.1 实际修改文件清单

本次共涉及 **3 个文件**。

| 文件 | 状态 | 新增 | 删除 |
|---|---|---:|---:|
| `ReaderConfigurationSheets.kt` | 修改 | 64 | 4 |
| `reader_mode_sheet.xml` | 新增 | 3 | 0 |
| `ReaderModeSheetGestureTest.kt` | 新增 | 203 | 0 |
| **合计** | | **270** | **4** |

其中生产 Kotlin 源码净增加 60 行。

新增资源和测试仍处于未跟踪状态，已独立计入上述统计。

### 6.2 静态检查结果

| 检查项目 | 结果 |
|---|---|
| `git diff --check` | ✅ 通过 |
| `git diff --cached --check` | ✅ 通过 |
| 新增 XML 解析 | ✅ 通过 |
| 新增 View ID 定义及引用检查 | ✅ 通过 |
| EPUB 与阅读模式 ID 独立性 | ✅ 通过 |
| 修改文件括号及基础结构检查 | ✅ 通过 |
| 新增文件尾部空白检查 | ✅ 通过 |
| 测试声明数量重新统计 | ✅ 完成 |
| 暂存区检查 | ✅ 为空 |

静态检查不包含 Kotlin 编译、Android 构建及设备运行。

### 6.3 冻结成果保护

| 保护对象 | 实际结果 |
|---|---|
| EPUB 解析器 | ✅ 未修改 |
| EPUB 章节选择面板 | ✅ 未修改 |
| F5.1-06 手势隔离实现 | ✅ 未修改 |
| P3-01 稳定 View ID | ✅ 未修改 |
| EPUB 正式正文导入及切分 | ✅ 未修改 |
| EPUB 重选章节及会话生命周期 | ✅ 未修改 |
| F6-01 应用进程级共享许可 | ✅ 未修改 |
| TXT、Markdown 文档导入 | ✅ 未修改 |
| 文章切分核心逻辑 | ✅ 未修改 |
| AI 阅读及 AI 对话 | ✅ 未修改 |
| 全部提示词及阅读模式内容 | ✅ 未修改 |
| 阅读模式分类规则及顺序 | ✅ 未修改 |
| 阅读模式选择及保存逻辑 | ✅ 未修改 |
| Room、DataStore、API 配置 | ✅ 未修改 |
| AndroidManifest | ✅ 未修改 |
| Gradle 依赖及构建配置 | ✅ 未修改 |
| GitHub Actions | ✅ 未修改 |
| README | ✅ 未修改 |
| EPUB 原有设备测试 | ✅ 未修改 |
| 第四阶段解析器测试 | ✅ 未修改 |

### 6.4 最终工作区状态

```text
 M app/src/main/java/me/aireader/app/ReaderConfigurationSheets.kt
?? app/src/androidTest/java/me/aireader/app/ReaderModeSheetGestureTest.kt
?? app/src/main/res/values/reader_mode_sheet.xml
?? requirements.md
```

`requirements.md` 为任务开始前已经存在的用户文件。

未创建额外报告文件。

---

## 7. 用户真机验收建议

本次建议仅进行以下专项验收，无需重新执行第一至第六阶段完整验收。

| 步骤 | 操作 | 预期结果 |
|---|---|---|
| 1 | 打开阅读模式面板，在半展开状态上下滑动列表 | 列表滚动，弹窗高度保持不变 |
| 2 | 拖动顶部手柄完全展开，再滑动列表 | 列表正常滚动，弹窗不移动 |
| 3 | 快速连续上下滑动，惯性期间立即反向滑动 | 滚动自然，弹窗没有短暂位移或回弹 |
| 4 | 滚动至顶部继续下拉，滚动至底部继续上推 | 弹窗不展开、不收起、不关闭 |
| 5 | 切换至内容较少的分类并滑动 | 即使列表不可滚动，弹窗仍保持稳定 |
| 6 | 切换三种分类，展开折叠高级分类并选择模式 | 分类、选择、保存和关闭行为正常 |
| 7 | 主动上下拖动顶部手柄 | 原有展开及收起能力正常 |
| 8 | 关闭、重新打开面板，再尝试旋转屏幕 | 当前模式正常，无崩溃及异常状态 |
| 9 | 打开 EPUB 章节选择面板并快速滑动 | 原有章节列表手势隔离效果保持 |

**验收时请重点观察手指尚未抬起期间的弹窗顶部位置。**

如果出现任何由列表滑动引起的外层位移，即使随后自动恢复，也应判定为未通过。

---

## 8. 最终执行声明

| 执行事项 | 实际状态 |
|---|---|
| 完整阅读 AGENTS.md | ✅ 已完成 |
| 完整阅读 requirements.md | ✅ 已完成 |
| 实际修改生产源码 | ✅ 已完成 |
| 新增稳定 View ID | ✅ 已完成 |
| 新增专项设备测试源码 | ✅ 已完成 |
| 静态源码检查 | ✅ 已完成 |
| 本地 Gradle 编译 | 未执行 |
| 本地 JVM 测试 | 未执行 |
| Android 设备测试 | 未执行 |
| 本地 APK 构建 | 未执行 |
| 安装开发工具链 | 未执行 |
| 触发 GitHub Actions | 未执行 |
| 修改构建配置 | 未执行 |
| 执行 `git add` | 未执行 |
| 创建 Git Commit | 未执行 |
| 推送远程分支 | 未执行 |
| 切换分支或回退提交 | 未执行 |
| 创建额外报告文件 | 未执行 |
| 重新开启第七阶段 | 否 |

**最终结论：本次紧急专项修复的源码实现及必要回归测试源码已完成，未发现尚需继续修改的明确源码事项。**

建议进入现有 GitHub Actions 编译验证及真机专项验收。

实际编译结果、设备测试结果和最终手势隔离效果仍待验证，当前不作编译通过或真机验收通过的声明。

本次任务到此停止。
