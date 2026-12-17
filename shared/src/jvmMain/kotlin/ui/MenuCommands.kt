package com.helloluckyhuang.mytextediter.ui

import com.helloluckyhuang.mytextediter.app.*
import com.helloluckyhuang.mytextediter.app.sendRequest
import com.helloluckyhuang.mytextediter.editor.*
import com.helloluckyhuang.mytextediter.editor.analysis.FoldKind
import com.helloluckyhuang.mytextediter.language.lsp.Feature
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.settings.EditorSettings
import com.helloluckyhuang.mytextediter.workspace.*
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class MainMenu(val label: String) {
    File("文件"), Edit("编辑"), Selection("选择"), View("查看"),
    Go("转到"), Run("运行"), Terminal("终端"), Help("帮助")
}

internal class MenuItem(
    val title: String, val shortcut: String = "", val enabled: Boolean = true,
    val checked: Boolean = false, val children: List<MenuItem> = emptyList(),
    val divider: Boolean = false, val action: () -> Unit
)

internal class MenuBuilder(val ws: Workspace) {
    val items = mutableListOf<MenuItem>()
    private var separate = false
    private val editor = ws.active

    fun section() { separate = items.isNotEmpty() }

    fun item(title: String, shortcut: String = "", enabled: Boolean = true, checked: Boolean = false,
             action: () -> Unit) {
        items += MenuItem(title, shortcut, enabled, checked, divider = separate, action = action)
        separate = false
    }

    fun document(title: String, shortcut: String = "", writable: Boolean = false, action: Editor.() -> Unit) {
        item(title, shortcut, editor != null && (!writable || !editor.doc.readOnly)) { editor?.action() }
    }

    fun submenu(title: String, build: MenuBuilder.() -> Unit) {
        val children = MenuBuilder(ws).apply(build).items
        items += MenuItem(title, enabled = children.any { it.enabled }, children = children, divider = separate) {}
        separate = false
    }

    fun line(title: String, shortcut: String, action: LineAction) =
        document(title, shortcut, writable = true) { doc.lines(action) }

    fun display(title: String, checked: Boolean, change: (EditorSettings) -> EditorSettings) {
        item(title, checked = checked) {
            ws.scope.launch {
                try { Appearance.save(change(Appearance.current)) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { ws.message(e.message ?: "无法保存显示设置") }
            }
        }
    }
}

internal fun menuItems(ws: Workspace, menu: MainMenu): List<MenuItem> = MenuBuilder(ws).apply {
    val vscode = Appearance.current.keymap == "VS Code"
    val tab = ws.active
    val path = tab?.path
    val root = ws.root
    when (menu) {
        MainMenu.File -> {
            item("新建文本文件", "Ctrl+N", action = ws::newTab)
            item("新建窗口", "Ctrl+Shift+N", action = ws.newWindow)
            section()
            item("打开文件…", "Ctrl+O", action = ws::chooseFile)
            item("打开文件夹…", "Ctrl+Shift+O", action = ws::chooseFolder)
            item("恢复上次工作区") { ws.restoreSession() }
            item("重新打开关闭的标签", "Ctrl+Shift+T", ws.canReopen, action = ws::reopen)
            section()
            document("保存", "Ctrl+S") { save() }
            document("另存为…", "Ctrl+Shift+S") { save(true) }
            section()
            submenu("首选项") {
                item("设置…", "Ctrl+,", action = ws::settings)
                item("键盘快捷方式") { ws.prompt = Prompt.Palette(PaletteMode.Shortcuts) }
                document("关键词高亮…", if (vscode) "" else "Ctrl+Shift+K") { configure(false) }
                document("语言服务器配置…") { configure(true) }
            }
            section()
            document("关闭标签", "Ctrl+W") { close() }
            item("关闭文件夹", enabled = root != null) { ws.useFolder(null) }
            item("关闭窗口", "Ctrl+Shift+W", action = ws::closeWindow)
        }
        MainMenu.Edit -> {
            document("撤销", "Ctrl+Z", true) { doc.undo() }
            document("重做", "Ctrl+Y", true) { doc.redo() }
            section()
            document("剪切", "Ctrl+X", true) { doc.cut() }
            document("复制", "Ctrl+C") { doc.copySelection() }
            document("粘贴", "Ctrl+V", true) { doc.paste() }
            section()
            document("查找…", "Ctrl+F") { searchMode() }
            document("替换…", "Ctrl+H", true) { searchMode(replace = true) }
            document("查找下一处", "F3") { find() }
            document("查找上一处", "Shift+F3") { find(true) }
            section()
            item("在文件中查找…", "Ctrl+Shift+F") { ws.show(Panel.Search) }
            item("在文件中替换…", "Ctrl+Shift+H") { ws.show(Panel.Replace) }
            section()
            line("切换行注释", "Ctrl+/", LineAction.Comment)
            document("切换块注释", "Shift+Alt+A", true) { doc.transform(Transform.Block) }
            submenu("行操作") {
                document("在上方插入行", "Ctrl+Shift+Enter", true) { doc.insertLine(true) }
                document("在下方插入行", "Ctrl+Enter", true) { doc.insertLine(false) }
                line("删除行", if (vscode) "Ctrl+Shift+K" else "Ctrl+Shift+L", LineAction.Delete)
                section()
                line("增加缩进", "Tab", LineAction.Indent)
                line("减少缩进", "Shift+Tab", LineAction.Outdent)
            }
            submenu("文本转换") {
                for (transform in Transform.entries) {
                    if (transform == Transform.Block) continue
                    if (transform == Transform.Upper) section()
                    document(transform.label, writable = true) { doc.transform(transform) }
                }
            }
            section()
            document("代码补全", "Ctrl+Space", true) { language(Feature.COMPLETE) }
        }
        MainMenu.Selection -> {
            document("全选", "Ctrl+A") { doc.selectAll() }
            document("选择整行", "Ctrl+L") { doc.selectCurrentLine() }
            section()
            line("向上复制行", "Shift+Alt+↑", LineAction.CopyUp)
            line("向下复制行", "Shift+Alt+↓", LineAction.Duplicate)
            line("向上移动行", "Alt+↑", LineAction.Up)
            line("向下移动行", "Alt+↓", LineAction.Down)
            section()
            document("向上添加光标", "Ctrl+Alt+↑") { doc.addVertical(-1) }
            document("向下添加光标", "Ctrl+Alt+↓") { doc.addVertical(1) }
            document("添加下一处匹配", if (vscode) "Ctrl+D" else "Ctrl+Alt+D") { doc.selectOccurrences(false) }
            document("选择全部匹配", if (vscode) "Ctrl+Shift+L" else "Ctrl+F2") { doc.selectOccurrences(true) }
            document("移除其他光标", "Esc") { doc.clearSelection() }
        }
        MainMenu.View -> {
            item("命令面板…", "Ctrl+Shift+P") { ws.prompt = Prompt.Palette(PaletteMode.Commands) }
            section()
            item("资源管理器", "Ctrl+B", checked = ws.sidebar) { ws.sidebar = !ws.sidebar }
            item("搜索", "Ctrl+Shift+F") { ws.show(Panel.Search) }
            section()
            val settings = Appearance.current
            if (tab != null) submenu("拆分和移动") { splitCommands(ws.groups.current, tab) }
            submenu("外观") {
                document("放大", "Ctrl++") { action(Action.Larger) }
                document("缩小", "Ctrl+-") { action(Action.Smaller) }
                document("恢复默认字号", "Ctrl+0") { resetZoom() }
                section()
                display("粘性滚动", settings.sticky) { it.copy(sticky = !it.sticky) }
                display("缩进引导线", settings.guides) { it.copy(guides = !it.guides) }
                display("显示不可见字符", settings.showWhitespace) { it.copy(showWhitespace = !it.showWhitespace).change("spaces", if (it.showWhitespace) "关闭" else "始终") }
            }
            display("自动换行", settings.wrap) { it.copy(wrap = !it.wrap) }
            document("折叠或展开作用域", "Ctrl+Shift+-") { doc.toggleFold() }
            submenu("折叠和展开") {
                document("全部折叠", "Ctrl+K Ctrl+0") { doc.foldRanges() }
                document("全部展开", "Ctrl+Shift+U") { doc.unfold() }
                document("折叠所选行", "Ctrl+K Ctrl+,") { doc.foldSelection() }
                document("递归折叠") { doc.foldRanges(recursive = true) }
                document("递归展开") { doc.foldRanges(recursive = true, expand = true) }
                section()
                document("折叠所有注释") { doc.foldRanges(FoldKind.Comment) }
                document("折叠所有导入") { doc.foldRanges(FoldKind.Imports) }
                document("折叠所有区域") { doc.foldRanges(FoldKind.Region) }
                document("展开所有区域") { doc.foldRanges(FoldKind.Region, expand = true) }
                section()
                for (level in 1..7) document("折叠第 ${level} 层", "Ctrl+K Ctrl+$level") { doc.foldRanges(level = level) }
            }
            document("查看说明", "F1") { language(Feature.HOVER) }
        }
        MainMenu.Go -> {
            item("随处搜索…", "双击 Shift", action = ws::searchEverywhere)
            item("转到文件…", "Ctrl+P") { ws.show(Panel.Quick) }
            document("转到定义", "F12") { language(Feature.DEFINITION) }
            document("转到行…", "Ctrl+G") { searchMode(line = true) }
            document("转到配对括号", "Ctrl+Shift+\\") { doc.jumpPair() }
            document("下一条诊断", "F8") { language(problem = true) }
            section()
            item("上一个编辑器", "Ctrl+Shift+Tab", ws.groups.current.tabs.size > 1) { ws.cycleTab(-1) }
            item("下一个编辑器", "Ctrl+Tab", ws.groups.current.tabs.size > 1) { ws.cycleTab(1) }
            item("在资源管理器中显示", enabled = path != null) { path?.let { ws.tree.system(it, "reveal") } }
        }
        MainMenu.Run -> {
            if (path?.fileName?.toString()?.substringAfterLast('.')?.lowercase() in listOf("http", "rest"))
                document("发送光标所在的 HTTP 请求") { sendRequest() }
            item("启动或重启语言服务", enabled = path != null) { tab?.let { it.stopServer(); it.language() } }
            item("停止语言服务", enabled = tab?.code != null) { tab?.stopServer() }
            section()
            document("语言服务器配置…") { configure(true) }
        }
        MainMenu.Terminal -> {
            item("切换终端", "Ctrl+`", checked = ws.terminal.visible, action = ws.terminal::toggle)
            item("新建终端", "Ctrl+Shift+`") { ws.terminal.open() }
            item("新建 PowerShell 终端") { ws.terminal.open(shell = com.helloluckyhuang.mytextediter.terminal.Shell.PowerShell) }
            item("新建 CMD 终端") { ws.terminal.open(shell = com.helloluckyhuang.mytextediter.terminal.Shell.Cmd) }
            item("新建 Git Bash 终端") { ws.terminal.open(shell = com.helloluckyhuang.mytextediter.terminal.Shell.GitBash) }
            item("在当前文件目录打开终端", enabled = path != null) { ws.terminal.open(path?.parent) }
            section()
            item("结束当前终端", enabled = ws.terminal.current != null) { ws.terminal.current?.let(ws.terminal::kill) }
        }
        MainMenu.Help -> {
            item("显示所有命令", "Ctrl+Shift+P") { ws.prompt = Prompt.Palette(PaletteMode.Commands) }
            item("键盘快捷方式") { ws.prompt = Prompt.Palette(PaletteMode.Shortcuts) }
            section()
            item("关于 $NAME") { ws.message("$NAME\nCompose Desktop · Skia\nJava " + Runtime.version().feature()) }
        }
    }
}.items
