# AIReader Full — 新增 arm64-v8a Release 编译工作流

## 1. 开发目标

完整保留现有两个工作流：

- `.github/workflows/build-apk.yml`
- `.github/workflows/release.yml`

新增：

- `.github/workflows/release-v8a.yml`

新增工作流专门用于编译仅包含 arm64-v8a 架构的签名 Release APK。

原有两个 YAML 文件禁止进行任何修改，包括格式、注释和缩进。

## 2. 修改 app/build.gradle.kts

当前项目没有配置 abiFilters，也没有配置 ABI Splits。

在 plugins 与 android 之间增加可选 Gradle 参数：

```kotlin
val arm64Only = providers.gradleProperty("arm64Only")
    .map { it.toBoolean() }
    .orElse(false)
    .get()
```

在现有 android.defaultConfig 中增加：

```kotlin
if (arm64Only) {
    ndk {
        abiFilters.add("arm64-v8a")
    }
}
```

不传入参数时，保持原有 Universal 编译行为。

仅在传入 `-Parm64Only=true` 时限制 ABI 为 arm64-v8a。

不新增 Product Flavor 或 Build Type，不修改其他 Gradle 配置。

## 3. 新增 release-v8a.yml

以现有 release.yml 为唯一模板，完整复制现有工作流。

工作流名称改为：

```yaml
name: Build signed Release APK (arm64-v8a)
```

将 Release 编译命令改为：

```bash
./gradlew assembleRelease --no-daemon -Parm64Only=true
```

除架构过滤、ABI 校验、工作流显示名称及产物命名外，其余机制必须与原有 release.yml 完全一致。

包括但不限于：

- workflow_dispatch 手动触发。
- contents: read 权限。
- branch-check Job。
- main 分支及可信版本标签校验。
- checked_sha 检查及传递。
- 原有固定 Actions commit SHA。
- ubuntu-24.04。
- JDK 17。
- Gradle 缓存。
- Android SDK 35。
- build-tools 35.0.0。
- 原有单元测试命令。
- release Environment。
- 原有签名 Secrets 和 Variables。
- 临时 Keystore 安全保护及清理。
- 原有 APK metadata 校验。
- Application ID、版本号及版本标签校验。
- 原有签名证书 SHA-256 指纹校验。
- 原有 APK V1/V2/V3/V4 签名方案校验。
- R8 Mapping 存在及非空检查。
- APK SHA-256 校验文件生成。
- APK 与 Mapping 分开上传。
- if-no-files-found: error。
- retention-days: 90。

不得简化或降低任何原有安全检查。

## 4. 增加实际 APK ABI 校验

在新增工作流的 Verify signature and prepare artifacts 步骤中，使用 Python 3 标准库 zipfile 检查实际 APK 内部 lib/ 目录下的 .so 文件。

实际 ABI 集合必须严格等于 arm64-v8a。

不得包含其他 ABI，也不得为空。

如果检查失败，应终止工作流，不上传错误产物。

## 5. ARM64 产物命名

APK 文件名：

```bash
apk_name="AIReader-v${version}-release-arm64-v8a.apk"
```

Mapping 文件名：

```bash
mapping_name="AIReader-v${version}-${GITHUB_RUN_ID}-${GITHUB_RUN_ATTEMPT}-mapping-arm64-v8a.txt"
```

临时产物目录：

```bash
stage="$RUNNER_TEMP/aireader-release-v8a-artifacts"
```

APK SHA-256 文件继续使用原有生成方式：

```bash
(cd "$stage" && sha256sum "$apk_name" > "$apk_name.sha256")
```

APK 与 SHA-256 Artifact 名称：

```yaml
name: AIReader-v${{ steps.verify.outputs.version }}-release-arm64-v8a-${{ github.run_id }}-${{ github.run_attempt }}
```

Mapping Artifact 名称：

```yaml
name: AIReader-v${{ steps.verify.outputs.version }}-mapping-arm64-v8a-${{ github.run_id }}-${{ github.run_attempt }}
```

保留原有 Artifact 上传方式及 90 天保留期限。

Mapping 文件必须来自本次 ARM64 Release 构建，并独立归档。

不增加 GitHub Releases 自动发布逻辑，不创建 Git Tag，不扩大 GitHub Actions 权限。

## 6. 保持应用配置不变

ARM64 Release 与同一源码提交构建的 Universal Release 必须保持一致的：

- Application ID。
- versionCode。
- versionName。
- minSdk、targetSdk、compileSdk。
- 签名密钥及证书。
- APK 签名方案。
- R8 混淆及资源压缩规则。
- 业务功能及用户数据结构。

唯一预期的功能性构建差异是原生库 ABI 打包范围。

在兼容 ARM64 设备上，两个 Release 版本应能够正常相互覆盖安装并保留用户数据。

## 7. 修改范围

仅允许修改：

- `app/build.gradle.kts`

仅允许新增：

- `.github/workflows/release-v8a.yml`

禁止修改：

- `.github/workflows/release.yml`
- `.github/workflows/build-apk.yml`
- `AGENTS.md`
- Kotlin 业务代码
- AndroidManifest.xml
- 应用版本号
- 依赖版本
- R8 混淆规则
- 签名配置
- 其他无关文件

## 8. 测试及完成报告

开发前阅读现有 AGENTS.md。

开发完成后：

- 检查 Gradle 配置及 YAML 语法。
- 执行必要的单元测试及构建验证。
- 验证默认编译仍保留原有四种 ABI。
- 验证 ARM64 编译仅包含 arm64-v8a。
- 检查新增工作流与原有 release.yml 的具体差异。
- 通过 Git Diff 确认原有两个 YAML 完全未修改。
- 检查 APK、SHA-256、Mapping 文件及 Artifact 命名。
- 报告实际修改文件、构建命令、测试结果及尚未验证的事项。

如果本地缺少正式 Release 签名密钥，可以通过本地 Debug 构建验证 ABI 过滤机制，但不得将其视为正式签名 Release 工作流已经验证成功。

请进行最小必要修改，不重新设计原有构建及安全机制。
