# AIReader Full F6-01 最终专项修复报告

**F6-01 源码修复及专项回归用例已完成，静态检查通过。实际编译和测试待 GitHub Actions 验证。**

## 1. 开发基线

完整阅读了 `AGENTS.md`、`requirements.md` 和 `report500.md`。开发分支为 `fulltest`，开发前 `HEAD` 与本地 `origin/fulltest` 指向 `d144abbe088193e67677716c0bdc0b74c0d98684`，Git tree 为 `7ebb485d9c45f330636ec0abd5836c06c9a50f03`。开发前已跟踪文件和暂存区均无改动，未跟踪的任务书和两份历史报告已保留。 [基线 Actions #51488911614](https://github.com/fate-think/AIReader/actions/runs/51488911614)

## 2. 根因与修复

原先每个 `PendingEpubImport` 都有独立的三个打开许可，多个工作区累计可打开超过三本 EPUB。现将 `Semaphore(3)` 移至协调器的 `companion object`，同一应用进程内所有生产实例共用一个许可池。会话及正文仍由各自工作区持有。 [共享许可池](/root/codex/AIReader/app/src/main/java/me/aireader/app/PendingEpubImport.kt:810)

三个许可占满时，第四个请求在调用实际打开逻辑前挂起。原进度面板显示「正在等待 EPUB 资源释放」，沿用现有取消入口。获得许可后才显示打开进度，其他工作区的正式来源继续保留。 [打开流程](/root/codex/AIReader/app/src/main/java/me/aireader/app/PendingEpubImport.kt:231) · [等待反馈](/root/codex/AIReader/app/src/main/java/me/aireader/app/EpubSelectionSheet.kt:160)

## 3. 许可生命周期

- 等待可取消。挂起获取由协程信号量处理取消竞争，获得许可后由 `ensureActive()` 和当前 `Slot` 校验拦截失效请求。打开失败时由 `finally` 归还许可，已打开但尚未登记的资源先执行关闭清理。 [获取与清理](/root/codex/AIReader/app/src/main/java/me/aireader/app/PendingEpubImport.kt:231) · [协程信号量 1.10.2](https://github.com/Kotlin/kotlinx.coroutines/blob/1.10.2/kotlinx-coroutines-core/common/src/sync/Semaphore.kt)
- 登记后，许可随会话转移给现有所有者。重选只借用原会话，继续使用原许可。`release()` 通过原子标记保证关闭至多执行一次，等当前访问退出和后台关闭操作结束后才归还许可。关闭异常仍进入原清理路径。 [会话释放](/root/codex/AIReader/app/src/main/java/me/aireader/app/PendingEpubImport.kt:170)
- 获取许可时未持有会话访问锁，关闭无需获取新许可，也不依赖新导入完成。销毁工作区沿用原后台清理路径，只释放该工作区拥有的资源。

## 4. 专项测试

四项新增测试均走生产默认构造及打开路径，使用可控测试书籍验证底层 `close()` 的调用时机和次数。两个独立协调器累计占满三个许可后，原实例级实现会让第四个请求进入打开流程，第一项测试可据此识别缺陷。 [EpubSharedOpenPermitsTest.kt](/root/codex/AIReader/app/src/test/java/me/aireader/app/EpubSharedOpenPermitsTest.kt)

| 新增测试 | 覆盖 |
|---|---|
| `fourthOpenWaitsAcrossCoordinatorsUntilActualCloseCompletes` | 底层关闭尚未完成时第四个请求继续等待，关闭结束后才打开 |
| `cancelledWaiterNeverOpensAndNewRequestUsesReturnedPermit` | 已取消请求不会迟到打开，后续请求可使用归还的许可 |
| `failedOpenReturnsPermitToAnotherCoordinator` | 打开失败归还许可，另一协调器可继续打开，原正式来源保持有效 |
| `borrowAtCapacityAndDestroyingOneOwnerPreserveTheOtherFormalSession` | 满额时仍可重选，销毁一个所有者只清理其资源，重复释放不会重复关闭 |

另在 `PendingEpubImportTest.kt` 将一个已接管会话的释放放进 `finally`，避免断言失败时占用共享许可，原有断言全部保留。最终 **JVM 测试声明 357 项，Android 设备测试声明 40 项**。 [既有测试清理](/root/codex/AIReader/app/src/test/java/me/aireader/app/PendingEpubImportTest.kt:146)

## 5. 修改范围与验证

新增 `EpubSharedOpenPermitsTest.kt`，修改 `PendingEpubImport.kt`、`EpubSelectionSheet.kt`、`PendingEpubImportTest.kt` 及四套 `strings.xml`，合计 **8 个文件，新增 246 行、删除 10 行**。`git diff --check`、新增文件空白检查和四套 XML 检查均通过。第四阶段解析器及其测试目录相对冻结提交差异为空，原 280 项 JVM 基线测试所在文件未改动。第五阶段交互核心和选择调度、第六阶段会话交接与其他正式导入业务均保留。

## 6. 待验证与执行声明

进程级共享、可取消等待、实际关闭后归还许可及跨协调器测试均已完成源码交付。AndroidManifest、依赖和 GitHub Actions 工作流均未修改。未执行本地编译、JVM 测试、APK 构建或设备测试，未触发 CI，未暂存、提交或推送。

本轮静态核查未发现其他明确阻断项。待用户提交后运行 GitHub Actions，并进行一次有限差异核查。人工补验可集中在双工作区满额后等待、取消以及旧会话关闭后继续打开。**第六阶段最终冻结仍待 CI 验证。**
