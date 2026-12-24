## 两轮报错

两轮 Actions 都构建了提交 `ba011898e651a928f63f384520a85bccbb7724de`，均运行 353 项 JVM 测试、失败 3 项。第二轮仍使用同一提交，因此复现了全部失败。 [第一轮 #51440125175](https://github.com/fate-think/AIReader/actions/runs/51440125175) · [第二轮 #51447306652](https://github.com/fate-think/AIReader/actions/runs/51447306652)

| 两轮均失败的测试 | 失败原因 |
|---|---|
| `EpubDocumentImportTest.finalSplitMustRespectCapacityAndReconstructEveryUtf16UnitInOrder` | 测试正文由相同段落反复拼接。反转分段后仍能拼回相同正文，触发第 61 行的 `AssertionError`。 |
| `EpubSchedulingLifecycleTest.replacingReadyBookDuringProofClosesOnlyOldBookAndRejectsLateResult` | 测试先等待旧会话关闭，再放行暂停的章节证明任务。会话关闭又需要等该任务退出，双方互等导致超时。 |
| `EpubSchedulingLifecycleTest.cancellingOwningScopeDuringValidationCleansRegisteredBookExactlyOnce` | 测试取消作用域后，先等待资源关闭，再放行暂停的目录验证。关闭需要等验证退出，因此同样超时。 |

## 修复与业务保护

三项失败都源于**测试数据或测试等待顺序**。修复提交只修改了两个 JVM 测试文件，生产源码和 Actions 工作流均无差异。

- [EpubDocumentImportTest.kt](/root/codex/AIReader/app/src/test/java/me/aireader/app/EpubDocumentImportTest.kt:56) 给测试正文加入唯一开头标记，确保反转分段确实改变正文顺序。原有断言全部保留。
- [EpubSchedulingLifecycleTest.kt](/root/codex/AIReader/app/src/test/java/me/aireader/app/EpubSchedulingLifecycleTest.kt:268) 调整两项测试的等待顺序，新增断言验证旧任务暂停时资源仍未关闭，以及放行旧任务后新选区保持稳定。原有的新会话有效、旧会话只关闭一次及取消后回到空闲状态等保护均保留。

## 最终成功构建

**JVM 测试声明为 353 项，修复前后数量一致。** 最终 Actions 的 `Run unit tests`、`Assemble Debug APK` 和 `Upload Debug APK` 均成功。结合两轮失败日志各执行 353 项、修复提交只调整这三项测试，可以推定最终 **353 项通过、0 项失败**。公开任务页面只显示步骤结论，成功日志需要登录，实际通过总数未能从成功日志直接核实。 [构建任务](https://github.com/fate-think/AIReader/actions/runs/51488911614/job/159119568754)

| 项目 | 已核实值 |
|---|---|
| Commit SHA | `d144abbe088193e67677716c0bdc0b74c0d98684` |
| Git tree | `7ebb485d9c45f330636ec0abd5836c06c9a50f03` |
| Run ID | [`51488911614`](https://github.com/fate-think/AIReader/actions/runs/51488911614) |
| Artifact ID | [`17729270613`](https://github.com/fate-think/AIReader/actions/runs/51488911614/artifacts/17729270613)，`AIReader-debug-apk` |
