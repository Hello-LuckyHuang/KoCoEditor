# KoCoEditor

Windows x64 桌面文本编辑器。项目用 Kotlin、Compose Desktop 和 Skia，Windows Shell 直接启动 KoCoEditor.exe。每次从右键打开都会创建独立 JVM 和编辑窗口，关闭最后一个窗口即退出该进程。没有托盘、登录启动、进程复用、预览窗口或后台服务。新建文档、普通文本、日志和超长行文件都由同一个 `UnifiedTextBox` 编辑。单击正文放置光标，拖选后直接输入即可替换。可在文档任意多处修改，按 Ctrl+S 一次保存。

## 项目结构

项目只构建 Windows 桌面应用。[Kotlin Multiplatform 项目结构指南](https://kotlinlang.org/docs/multiplatform/multiplatform-project-recommended-structure.html)建议独立放置应用入口。本项目使用 `desktopApp → shared` 单向模块依赖。按 [Kotlin 目录约定](https://kotlinlang.org/docs/coding-conventions.html#directory-structure)，物理目录省略公共包前缀 `com.helloluckyhuang.kocoeditor`，源码中的包名保留完整前缀。

| 模块与源集 | 职责 |
| --- | --- |
| [desktopApp](desktopApp/src/main/kotlin/main.kt) | 将命令行参数传给 `launchEditor`。Gradle 配置保留 Windows 启动类、JVM 参数和发行包设置。 |
| [shared/commonMain](shared/src/commonMain/kotlin) | 通用 Compose 控件、图标、选区和编辑数据、设置模型、搜索选项、语法着色及括号规则。 |
| [shared/jvmMain](shared/src/jvmMain/kotlin) | 桌面窗口和输入、编辑器状态、文件读写、Skia 渲染、JVM 正则和 LSP。 |
| [shared/jvmTest](shared/src/jvmTest/kotlin) | 编辑器、渲染、语言服务、文件存储的 JVM 测试。 |

两个主源集按职责使用相同的包名。只依赖 Kotlin 公共 API 和通用 Compose 的实现放在 `commonMain`。需要 JVM、桌面窗口或原生绘制 API 的代码放在 `jvmMain`。

- `app` 管理应用动作、文档控制器、语言服务接入及启动计时。
- `ui` 管理窗口、菜单和对话框。`ui.components` 放可复用控件，`ui.editor` 放编辑器输入和绘制，`ui.settings` 放设置窗口。
- `editor` 管理文档状态和编辑命令。`editor.analysis` 负责作用域、折叠、高亮与引导线，`editor.layout` 负责排版及自动换行。
- `text` 负责文件存储、分页、字节偏移、字素和列坐标换算。`search` 负责搜索选项与正则匹配。
- `language` 放语言识别与着色规则，`language.lsp` 放协议、快照及服务器配置。`settings` 管理设置数据与持久化。

- `workspace` 负责标签和工作区生命周期、文件树、目录监听、会话与跨文件搜索。`ui.explorer` 提供项目侧栏和工作区搜索窗口。

## 编辑器结构

主窗口首帧直接绘制可编辑正文、行号和本地关键词高亮。正文绘制完成并进入下一帧后，才启动后台括号匹配与作用域分析，并启用折叠标记、缩进引导线和作用域吸顶。菜单命令和查找输入框按需创建，语言服务仍由用户触发。

- `DesktopApplication.kt` 和 `EditorCaptionBar.kt` 使用 [Miuix Window](https://compose-miuix-ui.github.io/miuix/guide/miuix-window) 实现主窗口和自定义标题栏。`EditorWindow.kt` 用 Compose Desktop 实现标签栏、查找、补全和状态栏。文件选择器使用 Swing 和 FlatLaf，确认对话框和设置使用 Compose。Compose Desktop JVM 在底层使用 AWT 窗口和 Skiko 桥接，分隔条使用 Compose Desktop 的 `PointerIcon` 适配 `java.awt.Cursor` 提供的系统调整指针。
- `UnifiedTextBox.kt` 统一处理鼠标、键盘、输入法、滚轮和滚动条。光标处的 Compose `BasicTextField` 只保存输入法正在组合的内容。确认输入后写入唯一的文档模型。文件大小、行数和行长均不会切换编辑器。
- `SkiaLines.kt` 在 Compose Canvas 中使用 Skia Paragraph 绘制当前视口的正文、高亮、选区、光标、诊断和行号。鼠标命中和光标定位复用相同的段落排版结果。缓存最多 512 个段落，默认使用 Skia 软件渲染。
- `DocumentState.kt` 管理光标、选区、撤销、重做和视口。`TextFile.kt` 与 `Pieces.kt` 负责按需读取、编辑版本和流式保存。`LanguageSnapshot.kt` 在启用语言服务时转换文档字节偏移与 LSP 使用的 UTF-16 位置。

### 图标与动效

[Lucide 0.468.0](https://www.npmjs.com/package/lucide-static/v/0.468.0) 的 SVG 和[授权文件](shared/src/jvmMain/resources/icons/lucide/LICENSE)随安装包分发。Skia 按需解析并缓存图标，使用时无需联网。项目侧栏横向展开和收起，目录箭头旋转，文件树和标签栏使用列表项的淡入、淡出及位置动画。

## 使用

### 标签和工作区

无文件启动或关闭最后一个标签后显示空白工作区，提供新建、打开和恢复入口。按 Ctrl+N 才会创建未命名标签。从右键打开单个文件时默认收起侧栏。标题栏左侧依次是侧栏开关、项目切换器和菜单。窗口较窄时，点击省略号展开主菜单。拖动文件名或旁边的空白区域可以移动窗口。选择“文件 → 打开文件夹”进入项目。每个窗口管理一个根目录。鼠标移到侧栏右边缘会变为左右调整指针，按住拖动可调整宽度。关闭文件夹保留标签。关闭带工作区的窗口时，保存最近一次根目录、侧栏宽度、展开目录、磁盘文件及光标位置到本地 `workspace.properties`，使用“工作区 → 恢复上次工作区”手动载入。未保存文本不写入会话。

- 标签支持拖动排序、中键关闭和滚轮横向滚动。右键菜单可以复制路径、定位文件、固定标签、关闭已保存的标签或重新打开已关闭的文件。批量关闭仅作用于当前组，并保留固定标签。
- 点击标签栏的拆分按钮向右拆分。右键选择“拆分和移动”可向四个方向拆分或移动标签。每个窗口最多同时显示 4 个编辑面板，组内拆分也占用一个额外名额。拖动分隔条调整大小，双击恢复均分。移走或关闭组内最后一个标签时，空组自动收起。
- 拖动标签到另一组的标签栏可按插入线指定顺序，拖到正文区则追加到末尾。按 Esc 取消拖动。如果目标组已打开同一标签，编辑器会定位到已有标签并保留来源组的视图。
- 操作提示显示在窗口右下角，鼠标悬停可暂停自动关闭。点击状态栏右端的铃铛切换静默模式，设置在所有窗口间共享并随重启保留。静默不影响保存、删除等确认对话框。
- 选择“在组中拆分”可在同一标签下并排查看文件的两处内容，再选“合并组内视图”退出。同一窗口内的多个视图共享文件内容和撤销历史，光标与滚动位置各自独立。关闭最后一个视图时才处理未保存的修改。
- “复制到新窗口”将当前内容连同未保存的修改复制到独立窗口，之后两个窗口的编辑互相独立。“移动到新窗口”还会关闭原组中的对应标签。重新启动时按文件恢复会话，分栏布局仅在当前窗口有效。
- 项目树按需加载，按方向键导航，输入字符按前缀定位。Ctrl 或 Shift 多选，F2 重命名，F5 刷新，Delete 确认后移入 Windows 回收站。右键支持新建、复制路径、剪切、复制、粘贴、属性、终端和系统打开。文件剪贴板在当前项目树内有效。将项目拖到文件夹上可移动，按 Ctrl 松开可复制。文件名冲突不会覆盖。移动或重命名前请先保存相关标签，删除前请先关闭。
- 后台监听展开目录和已打开文件的父目录。磁盘文件发生变化时，标签内会提示重新加载。分块读取依赖原始文件，外部改写后无法保证恢复所有未保存内容。避免同时使用多个程序修改同一文件。

### 集成终端

点击状态栏铃铛左侧的终端图标，或按 Ctrl+反引号显示和隐藏底部面板。顶部边缘可拖动调整高度。默认打开 Windows PowerShell，Ctrl+Shift+反引号新建会话。面板的 CMD 按钮可新建命令提示符。关闭面板保留运行中的会话，垃圾桶结束当前会话，退出窗口结束该窗口的所有会话。

新会话优先使用项目根目录，其次是当前文件目录和用户主目录。右键单击标签或项目树中的项目可指定工作目录。拖选文本后按 Ctrl+Shift+C 复制，Ctrl+Shift+V 粘贴。未选中文本时 Ctrl+C 发送中断。滚轮、滚动条和 Shift+PageUp / PageDown 可浏览最多 5000 行历史。

面板交互参考 [VS Code 集成终端](https://code.visualstudio.com/docs/terminal/basics)。[pty4j](https://github.com/JetBrains/pty4j) 负责 Windows 伪终端，[JediTerm Core](https://github.com/JetBrains/jediterm) 解析控制序列，Compose 绘制文本和选区。使用了本机 Shell，执行命令会直接影响本机文件。当前鼠标用于文本选择和历史滚动，暂不向全屏终端程序转发鼠标事件。

### 工作区查找与替换

Ctrl+P 按相对路径进行模糊匹配。Ctrl+Shift+F 和 Ctrl+Shift+H 在磁盘文件中搜索，支持正则、大小写、全词、逗号分隔的包含与排除模式，例如 `*.kt,*.java`。默认排除常见构建目录，支持各层 `.gitignore` 的常用通配规则和例外规则，不跟随符号链接。上下键选择结果，Enter 跳转。后台搜索可停止。

内容搜索跳过超过 8 MiB、含空字符、无法解码或访问失败的文件。快速打开最多列出 400 项，内容预览每个文件最多 200 处，总计约 3000 处。结果被截断时需缩小范围才能替换。匹配文件如有未保存修改，请先保存再搜索。写入前会再次核对文件版本，按文件原编码保存。批量替换需二次确认，逐文件写入，无法跨文件撤销。跳过或失败的文件不影响已经完成的写入。

### 常用操作

右键单个文件，选择 **用 KoCoEditor 打开**。Windows 11 上如果一级菜单中没有该命令，打开“显示更多选项”。注册仅写入当前用户的 `HKCU\Software\Classes\*\shell\KoCoEditor`，不改变默认打开方式。

| 操作 | 快捷键或鼠标 |
| --- | --- |
| 新建标签、新建窗口 | Ctrl+N、Ctrl+Shift+N |
| 打开、保存、另存为 | Ctrl+O、Ctrl+S、Ctrl+Shift+S |
| 打开文件夹、切换项目侧栏 | Ctrl+Shift+O、Alt+1 或 Ctrl+B |
| 组内下一标签、上一标签 | Ctrl+Tab、Ctrl+Shift+Tab |
| 向右拆分、向上拆分 | Ctrl+反斜杠、Ctrl+K 后按 Ctrl+反斜杠 |
| 在组中拆分或合并 | Ctrl+K 后按 Ctrl+Shift+反斜杠 |
| 关闭当前标签、关闭已保存、全部关闭 | Ctrl+F4、Ctrl+K 后按 U、Ctrl+K 后按 W |
| 复制路径、复制相对路径 | Shift+Alt+C、Ctrl+K 后按 Ctrl+Shift+C |
| 在 Windows 文件资源管理器中显示 | Shift+Alt+R |
| 保持打开、切换固定、复制到新窗口 | Ctrl+K 后按 Enter、Shift+Enter 或 O |
| 恢复已关闭文件 | Ctrl+Shift+T |
| 工作区快速打开、查找、替换 | Ctrl+P、Ctrl+Shift+F、Ctrl+Shift+H |
| 撤销、重做 | Ctrl+Z、Ctrl+Y |
| 查找、下一处、上一处、关闭查找 | Ctrl+F、F3、Shift+F3、Esc |
| 添加、移除光标 | Alt+单击 |
| 矩形选区 | Shift+Alt+拖动 |
| 向上、向下添加光标 | Ctrl+Alt+↑ / ↓ |
| 选择当前词并逐次添加下一处、选择全部匹配 | Ctrl+Alt+D、Ctrl+F2 |
| 查找栏切换正则、区分大小写、全词 | Alt+R、Alt+C、Alt+W |
| 将查找结果转为多个选区 | Alt+Enter |
| 选择整行、取消选区 | Ctrl+L、Esc |
| 在上方或下方插入同缩进行 | Ctrl+Shift+Enter、Ctrl+Enter |
| 向上、向下复制行 | Shift+Alt+↑、Shift+Alt+↓ |
| 切换块注释 | Shift+Alt+A |
| 按词移动、向前或向后删除单词 | Ctrl+← / →、Ctrl+Backspace / Delete |
| 替换、转到指定行 | Ctrl+H、Ctrl+G |
| 跳到配对括号 | Ctrl+Shift+反斜杠 |
| 折叠或展开当前作用域、全部展开 | Ctrl+Shift+-、Ctrl+Shift+U |
| 增加或减少选区缩进 | Tab、Shift+Tab |
| 切换行注释、复制到下一行、删除行 | Ctrl+/、Ctrl+D、Ctrl+Shift+L |
| 将当前行或选中的行上移、下移 | Alt+↑、Alt+↓ |
| 设定当前标签的高亮关键词 | Ctrl+Shift+K |
| 代码补全 | Ctrl+J 或 Ctrl+Space |
| 查看说明、转到定义、下一条诊断 | F1、F12、F8 |
| 行首、行尾，文件开头、结尾 | Home、End，Ctrl+Home、Ctrl+End |
| 移动光标、翻页，扩展选区 | 方向键、PgUp / PgDn，按住 Shift 配合移动 |
| 定位光标、选中整行 | 单击正文定位，双击正文或单击行号选中整条逻辑行（含行尾换行符） |
| 全选、剪切、复制、粘贴 | Ctrl+A、Ctrl+X、Ctrl+C、Ctrl+V |
| 水平滚动 | Shift+滚轮 |
| 打开设置 | Ctrl+, |
| 临时放大、缩小、恢复设置中的字号 | Ctrl+=、Ctrl+-、Ctrl+0，也可按住 Ctrl 滚动滚轮 |
| 关闭标签、关闭窗口 | Ctrl+W、Ctrl+Shift+W |

左栏显示从 1 开始的实际行号。首次跳到尚未建立索引的远处时，正文先显示，左栏暂时留空，后台按每 128 KiB 一个检查点统计换行并自动补全行号。↳ 代表超长行的显示续段，保存时不会插入额外换行。查找默认按大小写匹配字面文本，包含未保存的修改。从当前选区或光标向前、向后循环查找。打开查找时自动带入当前已加载行内不超过 4096 字节的选区。

Home 在首个非空白字符与行首之间切换。Tab 对齐到下一个四列制表位。无选区时复制、剪切作用于整行。在同一文档中粘贴刚复制的整行会插到当前行上方。块注释在 HTML、XML、Markdown 中使用 HTML 标记，其他文件使用 C 风格标记。

“转换”菜单支持按行排序、反转、去重和清理行尾空白，未选中时作用于全文。合并行默认合并当前行和下一行。大小写、驼峰、下划线和短横线转换默认作用于光标所在的词。转换一次最多处理 8 MiB，排序、反转、去重和合并最多处理 20 万行，命名转换最多处理 65536 个 UTF-16 代码单元。参见 [VS Code 编辑器用例对照](docs/vscode-editor-tests.md)。

## 字体和自动换行

按 Ctrl+, 或选择“查看 → 设置”。左栏选择分类，右栏调整具体选项。Ctrl+Tab 和 Ctrl+Shift+Tab 可切换分类，保留未保存的修改。

按 Ctrl+F 聚焦左栏的“搜索设置”。输入设置名、说明文字或关键词（例如“空格”“粘性滚动”“word wrap”），右栏按分类显示可直接修改的匹配项。多个关键词用空格分隔。按 Esc 清空搜索并回到原分类。右栏的“搜索系统字体”仅过滤字体列表。

- **字体与字号** 支持搜索系统字体、输入 10 至 36 的整数字号和实时预览。
- **编辑与显示** 管理括号和引号自动配对、自动换行及不可见字符。
- **代码辅助** 管理作用域吸顶、缩进引导线、彩虹括号及匹配高亮。

“恢复全部默认值”作用于所有分类，点击“确定”后生效。默认使用 Consolas、字号 16，自动换行关闭。点击“确定”后设置写入 `%LOCALAPPDATA%\KoCoEditor\settings.properties`，同一进程的窗口共享设置。已单独启动的其他进程在下次启动时读取新设置。按 Esc 或点击“取消”放弃修改。

启用自动换行后，`WrapLayout.kt` 使用 Skia 按可用宽度在后台排版当前读取范围，窗口宽度或字体变化时重新排版。续段沿用原行号，左栏用 ↳ 标记。关闭自动换行后可横向滚动。为限制内存占用，超出单次排版范围的超长行仍会分段显示。切换设置不会修改文本或加入撤销历史。

## 代码编辑

- “缩略图”在右侧按语法颜色绘制每行前 96 个显示列，标出当前行、选区、修改和诊断。单击代码可定位到附近，拖动视口可浏览全文，滚轮与正文同步。长文件使用滑动窗口，后台只生成有限行数的缩略图。交互和绘制参考了 [VS Code](https://github.com/microsoft/vscode/blob/main/src/vs/editor/browser/viewParts/minimap/minimap.ts) 和 [KDE Kate](https://github.com/KDE/ktexteditor/blob/master/src/view/kateviewhelpers.cpp)。
- “自动配对括号和引号”支持圆括号、方括号、大括号、英文单引号和双引号、反引号以及中文单双引号。输入左侧字符可包裹选区，输入已有的右侧字符可跳过该字符，空配对中按退格可删除一对。按回车继承缩进，在成对括号之间回车会留出缩进的空行。
- 将光标放在括号旁，编辑器会标出匹配的一对。单击行号右侧三角形可折叠或展开大括号作用域。Python 还会依据冒号和缩进识别作用域。折叠只影响显示。
- 向下滚动时顶部最多固定三层作用域，单击固定行可返回对应位置。
- “缩进引导线”按各层实际的行首位置绘制浅灰色细竖线。即使同一段代码先缩进两个空格、再缩进四个空格，竖线也会对齐各自的父行。制表符与正文一样按四个空格显示。光标所在的最内层跨行括号对应的竖线以深灰色显示。没有匹配括号时，根据连续缩进范围确定高亮层级。
- “彩虹括号”只为括号字符按嵌套深度循环使用六种颜色，左右括号同色。它和“缩进引导线”都默认开启，可以分别关闭。首帧后在后台分析括号，大文件只分析当前读取范围。
- HTML/XML 支持识别标签尖括号和跨行元素。Java、Kotlin、C++、C#、TypeScript、Rust 等语言使用上下文规则识别常见泛型。复杂的运算符、模板和混合语法仍可能误判。输入 `<` 时不会自动补全 `>`。
- “同名符号高亮”默认开启。光标停在词内或词尾时，浅蓝色标出区分大小写的完整匹配。已连接的语言服务若返回 `textDocument/documentHighlight` 结果，编辑器会按符号引用更新标记，并以橙色区分写入位置。移动光标不会自动启动语言服务。
- “选中文本高亮”默认开启。选中不超过 8 KiB 的非空白文本时，浅黄色标出相同片段，支持跨行和部分词匹配。原选区保留蓝色。两个高亮选项可在设置中分别关闭。本地匹配在后台按页更新，跨越当前读取范围边缘或折叠空隙的片段可能不显示。
- 结构分析在后台使用本地词法规则，跳过能识别的注释和字符串。不超过 2 MiB 时分析全文，超过时分析当前读取范围，跨范围的匹配和作用域可能缺失。每次最多处理 12 万个括号。识别结果可能受复杂语法和不完整代码影响。
- 行操作要求选区位于当前读取范围内且包含完整可编辑行。

### 多光标与列编辑

“选择”菜单可添加光标。Esc 移除其他光标并保留主选区。多点输入、换行、成对输入、删除、剪切和粘贴共用一次撤销。剪贴板行数与光标数相同时按文档顺序分配，否则每个光标插入完整内容。矩形拖选按可见行进行，短行落在行尾。同一文档内复制矩形后，在单个光标处粘贴会逐行插入，必要时补空格和新行。

最多 1000 个光标。垂直移动和列粘贴受当前加载的行范围限制。行命令和命名转换需要先退出多光标。Ctrl+D 保留原有向下复制行的行为。

### 查找替换

Ctrl+H 打开替换栏，点 `.*` 开启 JVM 正则表达式，`Aa` 控制大小写。查找 `(\w+)=(\d+)`，替换为 `$1 = $2` 可以在等号两侧插入空格。替换文本支持 `$0`、`$&`、编号分组、`$$`、`\n`、`\t` 和分组前的 `\u`、`\l`、`\U`、`\L` 大小写修饰符。没有显式 `\r` 时，正则中的 `\n` 也可匹配 Windows 换行。

正则、忽略大小写、全词、全选匹配和全部替换使用最多 8 MiB 的文档快照。后台匹配设有约 3 秒的时间预算。全部替换结果最多 16 Mi 个 UTF-16 代码单元，可一次撤销。更大的文件可继续使用区分大小写的分块字面查找和单次替换。

“显示不可见字符”默认关闭。开启后，普通空格、全角空格和不换行空格显示为圆点，制表符显示为右箭头，实际换行显示为回车箭头。自动换行处不显示回车箭头。这些标记只用于显示，不影响复制或保存。

## 代码与关键词高亮

文件扩展名决定本地着色规则。支持 Kotlin、Python、Java、C/C++、JavaScript、TypeScript、Go、Rust、SQL、JSON 等常见代码和配置格式。日志按 ERROR、WARN、INFO 等级着色。普通文本也可通过“代码 → 关键词高亮”指定词语，每行一个，按字面区分大小写匹配。设置仅在当前标签有效，清空列表可取消。颜色不会写入文件，也不会产生撤销记录。

本地高亮不依赖外部程序。在当前读取窗口内追踪多行注释和字符串。远距离定位后，起点在读取范围外的多行注释、字符串和被超长行切断的关键词可能着色不完整。

## 语言服务

打开已保存的代码文件后，按 Ctrl+J 或选择“代码 → 启动或重启语言服务”。服务按需启动，通过标准输入输出连接本机程序。启动后可以看到诊断下划线，按 F8 定位并阅读提示。补全列表使用上下键选择、回车确认、Esc 取消。Ctrl+Space 被输入法占用时可使用 Ctrl+J。

- 语言服务器由用户安装。程序会从 PATH 查找 Python 的 pylsp 或 Pyright、C/C++ 的 clangd、Go 的 gopls、Rust 的 rust-analyzer、Kotlin 的 kotlin-lsp.exe 或 kotlin-language-server.exe，以及 npm 全局安装的 typescript-language-server 等。各项功能取决于服务器支持情况。没有对应服务时仍可使用编辑和本地高亮。
- 通过“代码 → 语言服务器配置”编辑 `%LOCALAPPDATA%\KoCoEditor\lsp.json`。键为语言 ID，值为程序绝对路径和参数组成的 JSON 字符串数组。空数组禁用该语言。下面是配置格式示例，路径需与本机一致。

```json
{
  "python": ["C:/Python312/python.exe", "-I", "-m", "pylsp"],
  "cpp": ["C:/Program Files/LLVM/bin/clangd.exe"],
  "typescript": ["C:/Program Files/nodejs/node.exe", "D:/tools/typescript-language-server/lib/cli.mjs", "--stdio"]
}
```

服务以当前文件所在目录作为工作区，并接收文档内容和未保存的更新。只对信任的项目启动可信的服务器。关闭对应标签、关闭窗口或选择“停止语言服务”时结束对应会话。LSP 需要完整文档快照，因此仅对不超过 2 MiB 的文件启用。超过此限制时保留本地着色和全部编辑操作。

运行常规测试时无需外部服务器。已安装支持补全、悬停、定义及诊断的 pylsp 时，设置 `$env:MTE_TEST_PYLSP = '1'` 并执行 `.\gradlew.bat :shared:jvmTest --tests '*LanguageTest' --rerun-tasks` 可运行真实进程集成测试。

## 构建和安装

开发使用 JDK 21 和仓库中的 Gradle Wrapper。Windows x64 的优化打包还需要 JDK 25。脚本优先使用指定的 `-Jdk25` 或 `JAVA25_HOME`，也会检查 `JAVA_HOME` 和当前用户默认 Gradle 目录的 JDK 缓存。打包后自带 Java 运行时。

```powershell
.\gradlew.bat :shared:jvmTest
.\windows\install.ps1
```

- 首次安装 KoCoEditor 时，安装脚本会从旧版 MyTextEditer 复制设置、工作区、最近记录、草稿、终端输出及语言服务器配置，不覆盖已有文件。旧版数据保留在原位置。
- 开发运行使用 `.\gradlew.bat :desktopApp:run`。测试冷启动请用安装包，Gradle 和调试运行的耗时不同。
- 安装脚本先执行 Compose 的 `createDistributable`，再运行 `windows/package.ps1` 合并依赖，保留服务发现配置，使用 jlink 和 jpackage 生成带 JDK 25 运行时的应用目录。打包时用自动生成的样本启动一次真实窗口来生成 AOT 缓存，训练进程自动退出。缓存只包含 JVM 启动所需的数据，正式运行不依赖先前的进程。更新依赖、运行时或程序后应重新打包。
- `windows/install.ps1 -NoBuild` 复用 `desktopApp/build/windows/current.txt` 指向的已打包版本。程序复制到 `%LOCALAPPDATA%\KoCoEditor\app-时间戳\`。注册表命令直接指向该目录的 `KoCoEditor.exe`，安装脚本也会移除旧版本设置的登录启动项。
- `windows/uninstall.ps1` 移除右键命令。关闭窗口后可删除不需要的 app-* 版本目录。

## 文档行为和限制

- 新建文件使用 UTF-8，默认 CRLF。支持 UTF-8 和带 BOM 的 UTF-16LE / BE。编码检测最多读取 128 KiB。仅当样本覆盖全文、UTF-8 校验失败且 GBK 可以无损回编码时才自动采用 GBK。请在保存前确认状态栏的编码。无效编码或包含空字符的行不支持行内输入。
- 所有文档使用 64 位偏移和 FileChannel 定位。正文视口每次最多读取 192 KiB，保留定位点前后各约 400 个显示行。行号索引单独读取所需的前置内容。滚轮按像素平滑滚动，保留高精度滚轮和触控板的小幅输入。跨缓存区段时保留当前行及行内的像素位置。反向滚动时会取消之前的惯性。
- 拖动滚动条时，滑块直接跟随鼠标，后台只保留正在读取和最新请求的两个位置。拖动中持续显示采样位置的正文，松手后定位到最终位置。长距离拖动时按字节比例定位，移动一个像素就可能跨越数千行，逐行阅读请用滚轮或方向键。Compose 帧时钟驱动滚动动画。
- 文档采用 piece table。内存中的平衡树按字节长度索引原文件片段和新增内容。每次修改生成共享原有节点的新版本，撤销和重做最多保留 1,000 步。全选、替换和删除无需把整份文件读入内存。复制和剪切的单次选区上限为 32 MiB。
- 保存时，后台线程将未变动的原始字节和新增内容依次写入同目录临时文件，再原子替换目标。需要足够磁盘空间，耗时与文件大小有关，保存完成后清空撤销历史。外部修改检查依据大小、修改时间和文件标识。已有的换行符原样保留，插入的换行沿用打开时读到的首种换行格式，未检测到换行符时使用 CRLF。

## 真实进程冷启动复测

关闭编辑器窗口后运行下面的脚本。测试使用当前注册的 Shell 命令，每轮都检查进程已退出，打开指定文件并记录新进程 ID 和各阶段耗时。测量模式在界面就绪后自动关闭未修改的测试窗口，不保存文件。

```powershell
.\windows\measure-cold.ps1 -File 'D:\logs\test.log' -Count 5
```

计时从调用 Windows Shell 的 KoCoEditor 命令前开始，含进程创建和 JVM 初始化。MainMs 为进入应用入口的时间，DocumentMs 为正文组件首次绘制的时间，ToolbarMs 沿用旧字段名，现在记录标签栏首次绘制的时间。ReadyMs 在两者绘制完成后再等到下一个 Compose 帧时钟回调。单位均为毫秒。测量不含打开右键菜单的时间和显示器合成延迟。每次都创建新进程，保留 Windows 文件系统缓存，不模拟刚开机的磁盘状态。

2026-12-16 本机 Windows x64 使用同一份 1 GiB 中英文日志，每行 128 字节，启用日志高亮，未启动 LSP。保留 Skia 软件渲染，在应用启动参数中加入 `-Dsun.java2d.d3d=false`，避免窗口宿主额外初始化 Java2D 的 Direct3D 设备。该参数仅作用于编辑器进程。两版各通过 Shell 命令启动 5 次。

| 轮次 | 旧版 3356989 首绘 ms | 新版首绘 ms | 旧版就绪 ms | 新版就绪 ms |
|---|---:|---:|---:|---:|
| 1 | 1458 | 938 | 1503 | 975 |
| 2 | 1172 | 685 | 1212 | 723 |
| 3 | 1366 | 673 | 1409 | 712 |
| 4 | 1191 | 742 | 1232 | 782 |
| 5 | 1208 | 665 | 1245 | 702 |
| 中位数 | 1208 | 685 | 1245 | 723 |

另用两个版本的可执行文件交替创建新进程，各 3 次。旧版正文首绘中位数为 1116 ms，新版为 658 ms。不同显卡驱动、运行时和系统缓存状态下的结果可能不同。

## 编辑和滚动复测

`DocumentTest` 验证空文档和已有文件的直接编辑、中文与表情定位、选区替换、撤销重做、多处修改保存、高精度滚轮、双向跨页滚动、快速反转、滚动条定位和高亮绘制。`TextFileTest` 另有 3 GiB 稀疏文件的定位和查找测试。

性能测试在 1060 × 600 的 Skia 离屏画布上绘制 360 次，跳过前 20 次，再连续发送 100 个拖动位置并测量不同位置的绘制耗时。滚轮耗时包含动画步进。测试不包含显示器合成、异步读取和系统输入排队时间，无法据此推算实际帧率。

在同一份 1 GiB 日志上，100 次拖动采样记录了 100 个不同位置。

| 操作 | 中位数 ms | 第 95 百分位 ms | 最大值 ms |
|---|---|---|---|
| 滚轮 | 1.40 | 2.33 | 19.22 |
| 拖动滚动条 | 2.30 | 2.93 | 3.52 |

```powershell
$env:MTE_BENCH_FILE = 'D:\logs\test.log'
.\gradlew.bat :shared:jvmTest --tests '*DocumentTest' --rerun-tasks
Get-Content shared\build\test-results\jvmTest\*DocumentTest*.xml
```

## 参考资料

- [VS Code 缩进引导线](https://github.com/microsoft/vscode/blob/main/src/vs/editor/common/model/guidesTextModelPart.ts)和[符号高亮](https://github.com/microsoft/vscode/blob/main/src/vs/editor/contrib/wordHighlighter/browser/wordHighlighter.ts)用于参考空行层级、活动范围和语义高亮回退行为。
- [LSP 3.17](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/) 和 [Eclipse LSP4J](https://github.com/eclipse-lsp4j/lsp4j/blob/main/documentation/README.md) 用于语言服务通信。
- [Python LSP Server](https://github.com/python-lsp/python-lsp-server) 用于 Python 集成验证。

- [klogg](https://github.com/variar/klogg) 提供了按需读取日志的项目参考。
- [VS Code 文本缓冲区设计](https://code.visualstudio.com/blogs/2018/03/23/text-buffer-reimplementation) 讨论了大量行对象的内存成本。这里使用按字节索引的持久化平衡树和固定大小的读取窗口。
- [FileChannel](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/FileChannel.html) 用于按位置读取和流式复制。
- [Microsoft Shell verbs](https://learn.microsoft.com/en-us/windows/win32/shell/fa-verbs) 说明文件右键命令及路径参数引号。
- [JDK 25 AOT 缓存](https://docs.oracle.com/en/java/javase/25/docs/specs/man/java.html#ahead-of-time-cache) 用于减少新 JVM 加载和链接类的开销。
