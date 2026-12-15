# MyTextEditer

Windows x64 桌面文本编辑器。项目用 Kotlin、Compose Desktop 和 Swing，Windows Shell 直接启动 MyTextEditer.exe。每次从右键打开都会创建独立 JVM 和编辑窗口，关闭最后一个窗口即退出该进程。没有托盘、登录启动、进程复用、预览窗口或后台服务。普通文本、日志和超长行文件打开后就能输入。单击正文放置光标，拖选后直接输入即可替换。大文件可在任意多处修改，按 Ctrl+S 一次保存。

## 使用

右键单个文件，选择 **用 MyTextEditer 打开**。Windows 11 上如果一级菜单中没有该命令，打开“显示更多选项”。注册仅写入当前用户的 `HKCU\Software\Classes\*\shell\MyTextEditer`，不改变默认打开方式。

| 操作 | 快捷键或鼠标 |
| --- | --- |
| 新建窗口、打开、保存、另存为 | Ctrl+N、Ctrl+O、Ctrl+S、Ctrl+Shift+S |
| 撤销、重做 | Ctrl+Z、Ctrl+Y |
| 查找、下一处、关闭查找 | Ctrl+F、F3、Esc |
| 设定窗口内的高亮关键词 | Ctrl+Shift+K |
| 代码补全 | Ctrl+J 或 Ctrl+Space |
| 查看说明、转到定义、下一条诊断 | F1、F12、F8 |
| 行首、行尾，文件开头、结尾 | Home、End，Ctrl+Home、Ctrl+End |
| 移动光标、翻页，扩展选区 | 方向键、PgUp / PgDn，按住 Shift 配合移动 |
| 单击定位、选词、选行 | 单击正文、双击正文、单击左栏 |
| 全选、剪切、复制、粘贴 | Ctrl+A、Ctrl+X、Ctrl+C、Ctrl+V |
| 大文件水平滚动 | Shift+滚轮 |
| 字号 | Ctrl+=、Ctrl+-、Ctrl+0 |
| 关闭窗口 | Ctrl+W |

大文件左栏显示当前文档的字节偏移。↳ 代表超长行的显示续段，保存时不会插入额外换行。查找按大小写匹配字面文本，包含未保存的修改。大文件从当前视口向后查找，到达末尾后再按 F3 从头查找。

## 代码与关键词高亮

文件扩展名决定本地着色规则。支持 Kotlin、Python、Java、C/C++、JavaScript、TypeScript、Go、Rust、SQL、JSON 等常见代码和配置格式。日志按 ERROR、WARN、INFO 等级着色。普通文本也可通过“代码 → 关键词高亮”指定词语，每行一个，按字面区分大小写匹配。设置仅在当前窗口有效，清空列表可取消。颜色不会写入文件，也不会产生撤销记录。

本地高亮不依赖外部程序。普通文档缓存行间的多行注释和字符串状态。大文件只为绘制的显示行分词，跨行注释、字符串和被超长行切断的关键词可能不完整。

## 语言服务

打开已保存的普通代码文件后，按 Ctrl+J 或选择“代码 → 启动或重启语言服务”。服务按需启动，通过标准输入输出连接本机程序。启动后可以看到诊断下划线，按 F8 定位并阅读提示。补全列表使用上下键选择、回车确认、Esc 取消。Ctrl+Space 被输入法占用时可使用 Ctrl+J。

- 语言服务器由用户安装。程序会从 PATH 查找 Python 的 pylsp 或 Pyright、C/C++ 的 clangd、Go 的 gopls、Rust 的 rust-analyzer、Kotlin 的 kotlin-lsp.exe 或 kotlin-language-server.exe，以及 npm 全局安装的 typescript-language-server 等。各项功能取决于服务器支持情况。没有对应服务时仍可使用编辑和本地高亮。
- 通过“代码 → 语言服务器配置”编辑 `%LOCALAPPDATA%\MyTextEditer\lsp.json`。键为语言 ID，值为程序绝对路径和参数组成的 JSON 字符串数组。空数组禁用该语言。下面是配置格式示例，路径需与本机一致。

```json
{
  "python": ["C:/Python312/python.exe", "-I", "-m", "pylsp"],
  "cpp": ["C:/Program Files/LLVM/bin/clangd.exe"],
  "typescript": ["C:/Program Files/nodejs/node.exe", "D:/tools/typescript-language-server/lib/cli.mjs", "--stdio"]
}
```

服务以当前文件所在目录作为工作区，并接收文档内容和未保存的更新。只对信任的项目启动可信的服务器。切换文件、关闭窗口或选择“停止语言服务”时结束对应会话。大文件使用按需读取视图，只做本地着色，不启动 LSP 或发送整份文件。

运行常规测试时无需外部服务器。已安装支持补全、悬停、定义及诊断的 pylsp 时，设置 `$env:MTE_TEST_PYLSP = '1'` 并执行 `.\gradlew.bat :desktopApp:test --tests '*LanguageTest' --rerun-tasks` 可运行真实进程集成测试。

## 构建和安装

开发使用 JDK 21 和仓库中的 Gradle Wrapper。Windows x64 的优化打包还需要 JDK 25。脚本优先使用指定的 `-Jdk25` 或 `JAVA25_HOME`，也会检查 `JAVA_HOME` 和当前用户默认 Gradle 目录的 JDK 缓存。打包后自带 Java 运行时。

```powershell
.\gradlew.bat :shared:jvmTest :desktopApp:test
.\windows\install.ps1
```

- 开发运行使用 `.\gradlew.bat :desktopApp:run`。测试冷启动请用安装包，Gradle 和调试运行的耗时不同。
- 安装脚本先执行 Compose 的 `createDistributable`，再运行 `windows/package.ps1` 合并依赖，保留服务发现配置，使用 jlink 和 jpackage 生成带 JDK 25 运行时的应用目录。打包时用自动生成的样本启动一次真实窗口来生成 AOT 缓存，训练进程自动退出。缓存只包含 JVM 启动所需的数据，正式运行不依赖先前的进程。更新依赖、运行时或程序后应重新打包。
- `windows/install.ps1 -NoBuild` 复用 `desktopApp/build/windows/current.txt` 指向的已打包版本。程序复制到 `%LOCALAPPDATA%\MyTextEditer\app-时间戳\`。注册表命令直接指向该目录的 `MyTextEditer.exe`，安装脚本也会移除旧版本设置的登录启动项。
- `windows/uninstall.ps1` 移除右键命令。关闭窗口后可删除不需要的 app-* 版本目录。

## 大文件行为和限制

- 普通模式适用于不超过 128 KiB、最多 4,000 行且每行不超过 2,048 个 UTF-16 代码单元的文本。新建文件使用 UTF-8，默认 CRLF。普通文件支持 UTF-8、带 BOM 的 UTF-16LE / BE，以及 UTF-8 校验失败且可以无损回编码的 GBK。自动识别编码可能有歧义，保存前请看状态栏。
- 大文件支持 UTF-8 或带 BOM 的 UTF-16。无效编码或包含空字符的行不支持在行内输入。GBK 大文件请先用支持该编码的工具转换。
- 大文件使用 64 位偏移和 FileChannel 定位。通常每次最多读取 192 KiB，保留定位点前后各约 400 个显示行。滚轮按像素平滑滚动，保留高精度滚轮和触控板的小幅输入。跨缓存区段时保留当前行及行内的像素位置。反向滚动时会取消之前的惯性。
- 拖动滚动条时，滑块直接跟随鼠标，后台只保留正在读取和最新请求的两个位置。拖动中持续显示采样位置的正文，松手后定位到最终位置。大文件的滚动条按字节比例定位，移动一个像素就可能跨越数千行，逐行阅读请用滚轮或方向键。可见行按屏幕缩放比例缓存，超出缓存预算时直接绘制。
- 大文件采用 piece table。内存中的平衡树按字节长度索引原文件片段和新增内容。每次修改生成共享原有节点的新版本，撤销和重做最多保留 1,000 步。全选、替换和删除无需把整份文件读入内存。复制和剪切的单次选区上限为 32 MiB。
- 保存时，后台线程将未变动的原始字节和新增内容依次写入同目录临时文件，再原子替换目标。需要足够磁盘空间，耗时与文件大小有关，保存完成后清空撤销历史。外部修改检查依据大小、修改时间和文件标识。大文件中已有的换行符原样保留，插入的换行沿用打开时读到的首种换行格式，未检测到换行符时使用 CRLF。

## 真实进程冷启动复测

关闭编辑器窗口后运行下面的脚本。测试使用当前注册的 Shell 命令，每轮都检查进程已退出，打开指定文件并记录新进程 ID 和各阶段耗时。测量模式在界面就绪后自动关闭未修改的测试窗口，不保存文件。

```powershell
.\windows\measure-cold.ps1 -File 'D:\logs\test.log' -Count 5
```

计时从调用 Windows Shell 的 MyTextEditer 命令前开始，含进程创建和 JVM 初始化。MainMs 为进入应用入口的时间，DocumentMs 为正文组件首次绘制的时间，ToolbarMs 为 Compose 工具栏绘制后 UI 线程收到回调的时间。ReadyMs 在两者都完成后再等待一次事件队列回调。单位均为毫秒。测量不含打开右键菜单的时间和显示器合成延迟。每次都创建新进程，保留 Windows 文件系统缓存，不模拟刚开机的磁盘状态。

2026-12-15 本机 Windows x64 的高亮版实测，使用 1 GiB（1,073,741,824 字节）的中英文日志，每行 128 字节，文件名含中文和空格。日志等级高亮开启，未启动语言服务器。第一行是安装后第一次启动。

| 轮次 | 进程 ID | 进入应用 ms | 正文首绘 ms | 工具栏 ms | 界面就绪 ms |
|---|---|---|---|---|---|
| 1 | 14472 | 565 | 1166 | 1403 | 1406 |
| 2 | 22312 | 429 | 974 | 1204 | 1206 |
| 3 | 28228 | 346 | 903 | 1147 | 1151 |

正文首绘中位数为 974 ms，界面就绪中位数为 1206 ms。安装后首次冷启动仍超过一秒。外部语言服务首次初始化需要额外时间，仅在调用代码功能时发生。

## 大文件编辑与滚动复测

此前在直接编辑版中打开另一份 1 GiB 测试文件，选中首行的 Alpha 并替换为“开头”，拖动滚动条到文件中部，在偏移 537875201 字节处插入“中部 ”，按 Ctrl+End 追加“结尾”。一次 Ctrl+S 后文件大小为 1,073,741,838 字节。用原始行模板和三处修改独立计算的 SHA-256 与保存后的文件一致。

`BrowserTest` 覆盖单击定位、中文输入法提交、跨行删除、选区替换、撤销重做、多处修改保存、高精度滚轮、双向跨段滚动、快速反转、拖动中间位置、松手定位和 150% 缩放。性能测试在 1060 × 600 离屏画布上绘制 360 次，跳过前 20 次，再连续发送 100 个拖动位置并测量不同位置的绘制耗时。结果不包含显示器合成、异步读取和事件排队时间。另有 3 GiB 稀疏文件的定位和查找测试。

高亮版使用冷启动测试的 1 GiB 日志，100 个拖动位置中有 77 次不同位置的画面更新。下表只统计最后一轮测试中界面线程的离屏绘制耗时，后台文字绘制另行执行，无法据此推算实际帧率。

| 操作 | 中位数 ms | 第 95 百分位 ms | 最大值 ms |
|---|---:|---:|---:|
| 滚轮 | 3.52 | 8.29 | 31.30 |
| 拖动滚动条 | 2.33 | 4.61 | 11.96 |

```powershell
$env:MTE_BENCH_FILE = 'D:\logs\test.log'
.\gradlew.bat :desktopApp:test --tests '*BrowserTest' --rerun-tasks
Get-Content desktopApp\build\test-results\test\*BrowserTest*.xml
```

## 参考资料

- [LSP 3.17](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/) 和 [Eclipse LSP4J](https://github.com/eclipse-lsp4j/lsp4j/blob/main/documentation/README.md) 用于语言服务通信。
- [Python LSP Server](https://github.com/python-lsp/python-lsp-server) 用于 Python 集成验证。

- [klogg](https://github.com/variar/klogg) 提供了按需读取日志的项目参考。
- [VS Code 文本缓冲区设计](https://code.visualstudio.com/blogs/2018/03/23/text-buffer-reimplementation) 讨论了大量行对象的内存成本。这里使用按字节索引的持久化平衡树和固定大小的读取窗口。
- [FileChannel](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/FileChannel.html) 用于按位置读取和流式复制。
- [Microsoft Shell verbs](https://learn.microsoft.com/en-us/windows/win32/shell/fa-verbs) 说明文件右键命令及路径参数引号。
- [Compose 与 Swing 互操作](https://kotlinlang.org/docs/multiplatform/compose-desktop-swing-interoperability.html) 用于在桌面窗口中嵌入 Compose 工具栏。
- [JDK 25 AOT 缓存](https://docs.oracle.com/en/java/javase/25/docs/specs/man/java.html#ahead-of-time-cache) 用于减少新 JVM 加载和链接类的开销。
