# AIReader Full — Codex 开发任务书

## App 桌面图标更换

**项目：** AIReader Full  
**技术栈：** Android / Kotlin / Jetpack Compose / Material 3  
**任务类型：** Android Launcher Icon 资源更新  
**开发原则：** 最小必要修改、严格使用指定图标资源、保持应用其他功能不变

---

# 一、开发目标

将 AIReader Full 当前深蓝色背景的桌面图标，更换为用户新设计的白色背景书本图标。

新图标由以下元素组成：

- 纯白色背景。
- 蓝色左侧书页轮廓。
- 绿色右侧书页轮廓及中缝。
- 深蓝灰色书页文字线条。
- 绿色丝带流线。

普通桌面图标和圆形桌面图标统一使用新的设计。

**本次只更新 Android App 桌面图标，不涉及 App 内部 UI 和业务功能修改。**

---

# 二、现有图标资源结构

目前已通过本地项目源码确认，桌面图标资源位于：

`app/src/main/res/`

具体文件如下：

| 文件 | 用途 |
|---|---|
| `mipmap-anydpi-v26/ic_launcher.xml` | 普通自适应桌面图标 |
| `mipmap-anydpi-v26/ic_launcher_round.xml` | 圆形自适应桌面图标 |
| `drawable/ic_launcher_foreground.xml` | 两种图标共用的前景矢量资源 |
| `values/colors.xml` | 桌面图标背景颜色定义 |

现有桌面图标背景颜色为：

`#193A5B`

定义位于：

`app/src/main/res/values/colors.xml`

当前颜色资源：

```xml
<color name="ic_launcher_background">#193A5B</color>
```

普通桌面图标与圆形桌面图标均通过以下资源引用使用该背景：

```xml
<background
    android:drawable="@color/ic_launcher_background" />
```

本次继续保留现有 Adaptive Icon 资源组织方式。

---

# 三、开发前检查

开始修改前，请先阅读现有 `AGENTS.md`，并检查以下文件：

1. `app/src/main/res/drawable/ic_launcher_foreground.xml`
2. `app/src/main/res/values/colors.xml`
3. `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`
4. `app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml`
5. `app/src/main/AndroidManifest.xml`

同时检查：

- 普通图标与圆形图标是否确实共用同一个前景资源。
- 是否存在其他 Android 版本对应的桌面图标资源。
- 是否存在不同构建变体或 product flavor 的图标覆盖资源。
- 是否存在 Android 主题图标所使用的 `monochrome` 资源。
- 快捷阅读通知是否使用独立的小图标资源。
- `ic_launcher_background` 是否还被其他非桌面图标组件引用。

以上检查用于确保新图标正确生效，并避免误修改其他功能。

---

# 四、任务 01：替换桌面图标前景矢量资源

## 4.1 目标文件

`app/src/main/res/drawable/ic_launcher_foreground.xml`

## 4.2 修改方式

将该文件的原有内容完整替换为用户提供的新 VectorDrawable XML。

以下内容是本次桌面图标前景资源的唯一有效版本。

## 4.3 新前景矢量图完整 XML

```xml
<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">

    <!-- 左侧书页轮廓（蓝色） -->
    <path
        android:pathData="M49.76,44.34 C43.1,40.27 34.59,38.42 28.3,38.42 Q25.34,38.42 25.34,41.38 L25.34,69.87 Q25.34,72.83 28.3,72.83 C35.33,72.83 43.1,74.68 49.76,78.38"
        android:strokeColor="#FF2E7FC2"
        android:strokeLineCap="round"
        android:strokeLineJoin="round"
        android:strokeWidth="3.7" />

    <!-- 右侧书页轮廓与中缝（绿色） -->
    <path
        android:pathData="M49.76,44.34 L49.76,78.38 C56.42,74.68 64.19,72.83 71.22,72.83 Q74.18,72.83 74.18,69.87 L74.18,41.38 Q74.18,38.42 71.22,38.42 C64.93,38.42 56.42,40.27 49.76,44.34 Z"
        android:strokeColor="#FF2E9E4F"
        android:strokeLineCap="round"
        android:strokeLineJoin="round"
        android:strokeWidth="3.7" />

    <!-- 左侧书页文字线条（深蓝灰） -->
    <path
        android:pathData="M31.63,48.78 Q37.55,49.52 43.47,51.0 M31.63,56.18 Q37.55,56.92 43.47,58.4 M31.63,63.58 Q37.55,64.32 43.47,65.8"
        android:strokeColor="#FF1E2538"
        android:strokeLineCap="round"
        android:strokeLineJoin="round"
        android:strokeWidth="3.7" />

    <!-- 右侧书页上下文字线条（深蓝灰） -->
    <path
        android:pathData="M56.05,51.0 Q61.97,49.52 67.89,48.78 M56.05,65.8 Q61.97,64.32 67.89,63.58"
        android:strokeColor="#FF1E2538"
        android:strokeLineCap="round"
        android:strokeLineJoin="round"
        android:strokeWidth="3.7" />

    <!-- 顶部飘出并环绕穿入右侧中段高亮文字的丝带流线（绿色） -->
    <path
        android:pathData="M41.62,29.54 C47.17,36.57 55.31,35.09 64.56,32.13 C75.29,28.8 83.06,33.61 82.69,43.23 C82.32,52.11 73.81,55.81 63.82,56.92 Q59.75,57.29 56.05,58.4"
        android:strokeColor="#FF2E9E4F"
        android:strokeLineCap="round"
        android:strokeLineJoin="round"
        android:strokeWidth="3.7" />

</vector>
```

## 4.4 严格保护用户指定的设计

必须完整保留：

- `android:width="108dp"`
- `android:height="108dp"`
- `android:viewportWidth="108"`
- `android:viewportHeight="108"`
- 全部五个 path 元素。
- 全部 pathData 坐标。
- 全部 strokeColor 颜色值。
- `android:strokeWidth="3.7"`
- 圆形线条端点。
- 圆形线条连接方式。
- 原有 XML 注释。

不得擅自：

- 修改图标比例。
- 修改图案位置。
- 修改书页轮廓。
- 修改丝带流线。
- 调整线条粗细。
- 修改颜色。
- 增加填充颜色。
- 增加阴影、渐变或其他装饰。
- 添加额外文字。
- 增加外层缩放或平移变换。
- 将用户提供的矢量资源转换为 PNG 或其他位图作为主要前景资源。

本次任务是替换指定设计，而不是重新设计图标。

---

# 五、任务 02：桌面图标背景颜色改为纯白色

## 5.1 目标文件

`app/src/main/res/values/colors.xml`

## 5.2 原有背景颜色

```xml
<color name="ic_launcher_background">#193A5B</color>
```

## 5.3 修改后的背景颜色

```xml
<color name="ic_launcher_background">#FFFFFF</color>
```

## 5.4 最终颜色要求

背景颜色必须是：

**纯白色 #FFFFFF**

不得替换为：

- 米白色。
- 浅灰色。
- 浅蓝色。
- Material 3 surface 背景色。
- Material 3 动态主题颜色。
- 透明背景。
- 其他接近白色的颜色。

本次桌面图标的背景色属于用户指定的固定品牌设计颜色，不属于 App 内部动态主题配色。

在 App 自身浅色或深色模式下，普通彩色桌面图标均应继续使用指定的白色背景。

Android 系统主题图标模式允许由系统进行相应着色，不属于本次彩色图标背景修改范围。

## 5.5 保护 colors.xml 其他资源

只修改 `ic_launcher_background` 对应的颜色值。

不得直接覆盖整个 `colors.xml` 文件而删除其中可能存在的其他颜色资源。

如果发现该颜色资源还被非桌面图标功能使用，应检查实际影响，避免无关 UI 颜色发生变化。

---

# 六、新图标的完整设计颜色规范

| 图标元素 | 指定颜色 |
|---|---|
| 桌面图标背景 | `#FFFFFF` |
| 左侧书页轮廓 | `#FF2E7FC2` |
| 右侧书页轮廓及中缝 | `#FF2E9E4F` |
| 左侧书页文字线条 | `#FF1E2538` |
| 右侧书页文字线条 | `#FF1E2538` |
| 顶部丝带流线 | `#FF2E9E4F` |

全部前景线条粗细：

`3.7`

全部线条端点及连接方式：

`round`

以上参数严格以用户提供的 XML 为准。

---

# 七、任务 03：检查普通图标及圆形图标的资源引用

## 7.1 普通自适应桌面图标

文件：

`app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`

检查其背景及前景资源引用是否仍为：

```xml
<background
    android:drawable="@color/ic_launcher_background" />

<foreground
    android:drawable="@drawable/ic_launcher_foreground" />
```

如果现有引用正确，则保持文件不变。

## 7.2 圆形自适应桌面图标

文件：

`app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml`

同样检查其是否使用：

```xml
<background
    android:drawable="@color/ic_launcher_background" />

<foreground
    android:drawable="@drawable/ic_launcher_foreground" />
```

如果现有引用正确，则保持文件不变。

## 7.3 保留已有 Adaptive Icon 结构

普通图标和圆形图标继续共用：

- 同一个前景矢量资源。
- 同一个纯白色背景资源。

不需要单独制作两套图案。

如果现有 XML 包含 Android 主题图标相关的 `monochrome` 定义，不得直接删除。

应检查其是否引用本次替换的资源，以及是否存在仍显示旧图案的问题。

如果需要同步更新其他主题图标资源，应根据现有实现进行最小必要处理，并在最终报告中明确说明。

不得借此擅自引入新的桌面图标功能或重新设计主题图标。

---

# 八、任务 04：检查 AndroidManifest.xml

检查：

`app/src/main/AndroidManifest.xml`

确认应用图标仍然指向现有资源，例如：

```xml
android:icon="@mipmap/ic_launcher"
android:roundIcon="@mipmap/ic_launcher_round"
```

如果当前引用已经正确，则无需修改 AndroidManifest.xml。

本次不改变：

- Application ID。
- Package Name。
- 应用名称。
- Activity 注册。
- Intent Filter。
- 权限声明。
- 深度链接。
- 快捷阅读通知入口。

不得通过更改应用包名或安装身份实现桌面图标更新。

---

# 九、Android 自适应图标兼容性检查

## 9.1 图标遮罩检查

需要验证新前景图案在不同 Android Launcher 遮罩下的显示效果。

包括：

- 圆形图标。
- 圆角方形图标。
- 常见自适应图标遮罩。

重点检查：

- 左侧书页轮廓是否完整。
- 右侧书页轮廓是否完整。
- 书本底部是否完整。
- 顶部绿色丝带流线是否完整。
- 丝带右侧延伸部分是否被裁切。
- 图标整体是否清晰。
- 图标比例是否正常。

## 9.2 不擅自调整原始矢量路径

如果发现某种特殊桌面遮罩导致图案裁切：

先记录具体设备、Launcher、遮罩类型及实际显示问题。

不得未经用户确认直接修改用户提供的：

- pathData。
- viewport。
- 图案大小。
- 图案位置。
- 线条粗细。

用户提供的新 XML 已经确定，本次优先按照原始设计实施。

## 9.3 旧版本资源检查

检查项目是否包含其他目录下的旧桌面图标，例如：

- `mipmap-mdpi`
- `mipmap-hdpi`
- `mipmap-xhdpi`
- `mipmap-xxhdpi`
- `mipmap-xxxhdpi`
- 其他版本限定资源目录。

如果这些目录中存在桌面图标备用资源，并且当前项目支持的 Android 版本或构建变体会实际使用它们，应检查是否需要同步更新。

避免出现：

- 新版 Android 显示新图标。
- 其他受支持的 Android 版本仍显示旧图标。

不要求为项目不支持的 Android 版本增加额外兼容资源。

---

# 十、桌面图标与其他图标的修改边界

## 10.1 不修改 App 内部图标

本次桌面图标更换不得影响：

- 阅读 Tab 图标。
- 提示词 Tab 图标。
- 历史 Tab 图标。
- 设置 Tab 图标。
- 模型与思考配置芯片图标。
- 阅读模式选择漏斗图标。
- 展开及折叠箭头。
- 返回图标。
- 其他功能按钮图标。

## 10.2 不修改快捷阅读通知的小图标

保留 Android 通知栏现有小图标资源及相关调用逻辑。

不得将新的彩色书本桌面图标直接作为 Android 通知栏小图标使用。

如果通知的大图标或系统启动画面已经引用 Launcher Icon，则检查资源替换后的自然影响，并在交付报告中说明。

不主动重新设计通知界面或启动画面。

## 10.3 不修改 Material 3 主题

桌面图标背景由深蓝色改为纯白色，不代表修改 AIReader 的内部主题。

继续保留：

- Material 3 当前主题。
- 原有紫色主题配色。
- 浅色模式。
- 深色模式。
- 全局 TTF 字体。
- 页面背景。
- 胶囊提示规范。
- 底部导航栏样式。

桌面图标固定颜色不应被应用内部主题覆盖。

---

# 十一、用户数据与应用身份保护

本次仅为图标资源更新。

必须保留：

- Application ID。
- 应用签名配置。
- 应用名称。
- 用户 API 配置。
- 全局思考深度。
- 自定义提示词。
- 阅读历史。
- AI 聊天历史。
- Markdown 阅读字号。
- 文章预处理设置。
- 快捷阅读通知设置。
- 其他现有用户数据。

不得进行：

- 数据库重建。
- 数据库迁移。
- 清空应用数据。
- 重置用户设置。
- 修改应用包名。
- 修改应用签名。
- 无关依赖升级。

本次不主动调整 versionCode 或 versionName，除非项目现有发布流程明确要求。

---

# 十二、建议开发顺序

## 阶段 A：检查当前资源

检查：

1. AGENTS.md。
2. 前景矢量资源。
3. 背景颜色资源。
4. 普通自适应图标。
5. 圆形自适应图标。
6. AndroidManifest.xml。
7. 其他可能实际使用的桌面图标资源。

## 阶段 B：替换前景矢量资源

将 `ic_launcher_foreground.xml` 完整替换为本任务书提供的新 XML。

逐项检查路径、颜色和尺寸是否与用户原文一致。

## 阶段 C：修改背景颜色

将 `ic_launcher_background` 从：

`#193A5B`

改为：

`#FFFFFF`

保留 colors.xml 中的其他内容。

## 阶段 D：检查图标引用

确认普通桌面图标和圆形桌面图标均使用新的前景与背景。

引用已经正确的文件无需修改。

## 阶段 E：编译与视觉验证

使用项目现有 Gradle 构建流程进行必要的 Android 编译及资源检查。

如项目支持，可执行：

```bash
./gradlew :app:assembleDebug
```

具体构建命令以当前项目环境、构建变体及 AGENTS.md 为准。

如果具备真实设备或模拟器条件，应安装构建后的 APK，检查桌面图标实际显示效果。

优先使用覆盖安装方式验证，保留现有应用数据。

---

# 十三、完整验收清单

## 13.1 前景矢量资源

- [ ] 已替换 `ic_launcher_foreground.xml`。
- [ ] XML 与用户提供的新版本一致。
- [ ] 保留 108dp × 108dp 尺寸。
- [ ] 保留 108 × 108 viewport。
- [ ] 五个 path 元素完整。
- [ ] 所有 pathData 坐标保持不变。
- [ ] 左侧书页轮廓为指定蓝色。
- [ ] 右侧书页轮廓为指定绿色。
- [ ] 书页文字线条为指定深蓝灰色。
- [ ] 顶部丝带流线为指定绿色。
- [ ] 全部线条粗细为 3.7。
- [ ] 圆形线条端点保持不变。
- [ ] 圆形线条连接方式保持不变。
- [ ] 没有增加额外变换或装饰。

## 13.2 背景颜色

- [ ] `ic_launcher_background` 已从 #193A5B 改为 #FFFFFF。
- [ ] 背景为纯白色。
- [ ] 没有使用接近白色的其他颜色。
- [ ] colors.xml 其他颜色资源保持不变。
- [ ] 普通彩色桌面图标背景不受 App 内部主题切换影响。

## 13.3 普通图标与圆形图标

- [ ] 普通桌面图标使用新前景资源。
- [ ] 普通桌面图标使用纯白色背景。
- [ ] 圆形桌面图标使用新前景资源。
- [ ] 圆形桌面图标使用纯白色背景。
- [ ] 两者共用同一份前景矢量资源。
- [ ] Adaptive Icon 结构正常。
- [ ] AndroidManifest.xml 图标引用正确。
- [ ] 已检查其他可能生效的旧图标资源。
- [ ] 已检查现有主题图标资源。

## 13.4 实际视觉效果

- [ ] 桌面显示新图标。
- [ ] 应用抽屉显示新图标。
- [ ] 书本轮廓完整。
- [ ] 文字线条完整。
- [ ] 绿色丝带流线完整。
- [ ] 圆形遮罩下没有明显裁切。
- [ ] 圆角方形遮罩下没有明显裁切。
- [ ] 图标没有明显变形。
- [ ] 图标背景显示正确。

如果系统 Launcher 存在旧图标缓存，应区分资源更新失败与 Launcher 缓存问题。

不得以清除 AIReader 应用数据或卸载用户现有应用作为默认解决方式。

## 13.5 全局回归

- [ ] App 正常启动。
- [ ] 应用包名保持不变。
- [ ] 签名配置保持不变。
- [ ] 应用名称保持不变。
- [ ] 快捷阅读通知小图标保持正常。
- [ ] App 内部功能图标保持不变。
- [ ] 底部导航栏图标保持不变。
- [ ] 原有 Material 3 主题保持不变。
- [ ] 已有用户配置不丢失。
- [ ] 已有阅读历史不丢失。
- [ ] 已有聊天历史不丢失。
- [ ] Android 项目编译成功。

---

# 十四、AGENTS.md 处理要求

本次属于一次性桌面图标资源更换任务。

开发前需要阅读现有 `AGENTS.md`。

原则上无需修改 `AGENTS.md`。

不得：

- 将完整图标 XML 写入 AGENTS.md。
- 将本次一次性资源替换步骤写入长期规范。
- 删除已有开发规范。
- 重写整个 AGENTS.md。

---

# 十五、最终交付报告

完成后请明确报告：

1. 桌面图标是否已经完成更新。
2. 实际修改的文件列表。
3. 新前景 XML 是否与用户提供的版本一致。
4. 背景颜色是否已修改为 #FFFFFF。
5. 普通图标及圆形图标是否继续共用前景资源。
6. 两个 Adaptive Icon XML 是否需要修改。
7. AndroidManifest.xml 是否需要修改。
8. 是否发现其他旧版或构建变体图标资源。
9. 是否发现主题图标资源仍使用旧设计。
10. 是否存在自适应遮罩裁切问题。
11. 是否影响快捷阅读通知图标或系统启动画面。
12. 是否修改 AGENTS.md。
13. 实际执行的 Gradle 构建命令。
14. Android 编译结果。
15. 是否进行了设备或模拟器视觉验证。
16. 尚未验证的事项及已知限制。

必须区分：

- 已完成资源修改。
- 已通过编译。
- 已通过真实设备或模拟器验证。
- 尚未验证。

如果没有实际设备或模拟器，不得声称已经确认所有桌面遮罩的显示效果。

---

# 十六、最终不可违反的要求

1. 严格使用用户提供的新前景矢量 XML。
2. 不擅自修改任何 pathData 坐标。
3. 不修改指定颜色及线条粗细。
4. 保留 108dp × 108dp 的原始尺寸。
5. 保留 108 × 108 的 viewport。
6. 桌面图标背景必须为纯白色 #FFFFFF。
7. 普通图标和圆形图标统一使用新设计。
8. 优先保留现有 Adaptive Icon 资源结构。
9. 已经正确引用资源的文件无需重复修改。
10. 不修改 App 内部功能图标。
11. 不重新设计快捷阅读通知图标。
12. 不修改 Material 3 内部主题。
13. 不修改应用包名、应用名称或签名。
14. 不影响用户已有数据。
15. 不进行无关代码重构。
16. 不未经确认自行修改新图标设计。
17. 必须进行必要的编译检查并如实报告结果。

---

# 最终开发目标

将 AIReader Full 原有深蓝色背景桌面图标，更新为用户指定的纯白色背景、蓝绿双色书本轮廓及绿色丝带流线的新桌面图标。

普通桌面图标与圆形桌面图标继续共用相同的前景矢量资源及背景颜色资源。

**本次只更换桌面图标，保留 AIReader Full 现有全部内部功能、界面样式、应用身份及用户数据。**

请先检查实际项目资源，再严格按照本任务书完成修改、编译和必要的视觉验证，最后提交明确的开发完成报告。
