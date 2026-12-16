# VS Code 编辑器用例对照

参考 [Microsoft VS Code 的编辑器源码](https://github.com/microsoft/vscode/tree/8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0/src/vs/editor/)，固定到提交 `8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0`。该版本的 `src/vs/editor` 包含 211 个 `.test.ts` 文件，涉及模型、视图和各类命令。下表列出本次选取的行为。每个链接指向对应的上游测试文件。

本地 [ReferenceEditorTest.kt](../desktopApp/src/test/kotlin/com/helloluckyhuang/mytextediter/ReferenceEditorTest.kt) 使用项目自己的文档、字节偏移和 Skia 渲染器。像素用例在同一次运行内比较选区变化前后的离屏图像，避免对本机字体文件和 DPI 建立固定截图依赖。它不能验证真实窗口的连续帧、输入法或鼠标事件。

| 参考文件 | 本地检查目标 | Kotlin 用例 |
| --- | --- | --- |
| [viewLineRenderer](https://github.com/microsoft/vscode/blob/8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0/src/vs/editor/test/common/viewLayout/viewLineRenderer.test.ts) | Tab 对齐、命中位置、选区撤销后的像素一致性 | tabStopsAndHitTesting、repaintRestoresPixelsAfterSelection |
| [monospaceLineBreaksComputer](https://github.com/microsoft/vscode/blob/8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0/src/vs/editor/test/common/viewModel/monospaceLineBreaksComputer.test.ts) | 软换行沿用逻辑行的制表位，避免拆分字素 | wrappingPreservesTabStopsAndClusters |
| [cursor](https://github.com/microsoft/vscode/blob/8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0/src/vs/editor/test/browser/controller/cursor.test.ts) | 智能 Home、组合音标、旗帜和带 ZWJ 的表情 | smartHomeAndWordDeletion、graphemeEditing |
| [wordOperations](https://github.com/microsoft/vscode/blob/8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0/src/vs/editor/contrib/wordOperations/test/browser/wordOperations.test.ts) | 按标识符移动和删除，保留下划线 | smartHomeAndWordDeletion |
| [clipboardUtils](https://github.com/microsoft/vscode/blob/8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0/src/vs/editor/test/browser/controller/clipboardUtils.test.ts) | 无选区时剪切和粘贴没有末尾换行的整行 | clipboardOnUnterminatedLine |
| [linesOperations](https://github.com/microsoft/vscode/blob/8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0/src/vs/editor/contrib/linesOperations/test/browser/linesOperations.test.ts) | 排序、去重、反转、合并、命名转换 | selectedRowsExcludeNextLineAndUndoOnce、cleaningAndJoining、blockAndIdentifierSelection |
| [copyLinesCommand](https://github.com/microsoft/vscode/blob/8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0/src/vs/editor/contrib/linesOperations/test/browser/copyLinesCommand.test.ts) | 向上复制、选区方向、继承缩进 | copyUpAndInsertWithTabs |
| [trimTrailingWhitespaceCommand](https://github.com/microsoft/vscode/blob/8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0/src/vs/editor/test/browser/commands/trimTrailingWhitespaceCommand.test.ts) | 清除行尾空格与 Tab，保留换行 | cleaningAndJoining |
| [blockCommentCommand](https://github.com/microsoft/vscode/blob/8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0/src/vs/editor/contrib/comment/test/browser/blockCommentCommand.test.ts) | 包裹和解除块注释时保留内部选区 | blockAndIdentifierSelection |
| [textModelSearch](https://github.com/microsoft/vscode/blob/8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0/src/vs/editor/test/common/model/textModelSearch.test.ts) | 反向字面匹配和跨块 UTF-8 字符 | previousMatchCrossesReadBlock |

[查找控制器](https://github.com/microsoft/vscode/blob/8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0/src/vs/editor/contrib/find/test/browser/findController.test.ts) 还用于参考查找框的选区行为。本地用例只覆盖搜索模型。双击仍按本项目约定选中整行，Ctrl+D 仍向下复制行。

## 多光标与查找替换的行为参考

本轮按上游场景实现功能。以下条目记录设计依据，未在本地执行测试。

| 上游文件 | 本地实现 |
| --- | --- |
| [multicursor](https://github.com/microsoft/vscode/blob/8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0/src/vs/editor/contrib/multicursor/test/browser/multicursor.test.ts) | 保留主光标、合并重叠区间、保留相邻选区、按文档顺序粘贴、从正则匹配创建选区 |
| [columnSelectionPaste](https://github.com/microsoft/vscode/blob/8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0/src/vs/editor/test/browser/controller/columnSelectionPaste.test.ts) | 按可见行矩形拖选，从单个插入点或单行选区起点逐行粘贴 |
| [replacePattern](https://github.com/microsoft/vscode/blob/8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0/src/vs/editor/contrib/find/test/browser/replacePattern.test.ts) | 编号分组、未匹配的分组按空串处理、美元符号转义、大小写修饰 |
| [findModel](https://github.com/microsoft/vscode/blob/8791bb7b117c5cb6c4c7a55e51668ed14a0f6dc0/src/vs/editor/contrib/find/test/browser/findModel.test.ts) | 匹配计数、双向跳转、替换及全部选中 |

本项目使用 JVM 正则引擎。多光标和矩形选区通过已有的文档版本、字节位置及 Skia 绘制处理。具体限制见 [操作说明](../README.md)。

仅编译用例可使用 `.\gradlew.bat :desktopApp:compileTestKotlin`。执行上表用例可使用 `.\gradlew.bat :desktopApp:test --tests "*ReferenceEditorTest"`。
