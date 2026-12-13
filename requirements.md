# AIReader Full — 设置页面图标替换

目前设置页面的「关于」和「语言」两个菜单均使用 Compose 内置的 `Icons.Outlined.Info` 图标。

现在已经准备好两个独立的 Vector Drawable XML 图标资源，并放入项目对应目录。

## 1. 关于图标

资源文件：

`app/src/main/res/drawable/ic_about.xml`

将设置页面「关于」菜单的图标由 `Icons.Outlined.Info` 替换为 `R.drawable.ic_about`，通过 `painterResource` 加载。

## 2. 语言图标

资源文件：

`app/src/main/res/drawable/ic_language.xml`

将设置页面「语言」菜单的图标由 `Icons.Outlined.Info` 替换为 `R.drawable.ic_language`，通过 `painterResource` 加载。

## 3. 开发要求

- 参考现有「夜间模式」「阅读历史」等设置菜单加载 XML 图标资源的实现方式。
- 优先复用现有图标组件及资源加载机制。
- 保持原有图标显示尺寸、颜色、透明度、位置、对齐方式及间距不变。
- 保留现有 Material 3 主题颜色及 tint 机制，正确适配浅色和深色模式。
- 完整保留两个新 XML 文件的内容，不修改 pathData、坐标、尺寸或图形造型。
- 不修改设置菜单的卡片布局、标题、副标题、右侧箭头及点击行为。
- 不影响其他使用 `Icons.Outlined.Info` 的页面或组件。
- 如果相关 import 已经不再使用，可以清理。
- 不修改底部导航栏图标及其他设置菜单图标。
- 不修改 AGENTS.md。

请先检查现有设置菜单组件及图标加载方式，进行最小必要修改，完成后进行编译检查，并报告修改内容及编译结果。
