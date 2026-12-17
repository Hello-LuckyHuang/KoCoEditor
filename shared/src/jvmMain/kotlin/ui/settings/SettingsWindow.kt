package com.helloluckyhuang.mytextediter.ui.settings

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.input.key.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.helloluckyhuang.mytextediter.editor.layout.TextLayout
import com.helloluckyhuang.mytextediter.language.lsp.LanguageServers
import com.helloluckyhuang.mytextediter.language.Syntax
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.settings.DEFAULT_FONT
import com.helloluckyhuang.mytextediter.settings.EditorSettings
import com.helloluckyhuang.mytextediter.settings.MAX_SIZE
import com.helloluckyhuang.mytextediter.settings.MIN_SIZE
import com.helloluckyhuang.mytextediter.text.TAB_SIZE
import com.helloluckyhuang.mytextediter.ui.components.Accent
import com.helloluckyhuang.mytextediter.ui.components.ButtonText
import com.helloluckyhuang.mytextediter.ui.components.choiceSurface
import com.helloluckyhuang.mytextediter.ui.components.controlSurface
import com.helloluckyhuang.mytextediter.ui.components.Field
import com.helloluckyhuang.mytextediter.ui.components.InkColor
import com.helloluckyhuang.mytextediter.ui.components.Label
import com.helloluckyhuang.mytextediter.ui.components.Line
import com.helloluckyhuang.mytextediter.ui.components.Paper
import com.helloluckyhuang.mytextediter.ui.components.Surface
import com.helloluckyhuang.mytextediter.ui.components.tone
import com.helloluckyhuang.mytextediter.ui.IconButton
import com.helloluckyhuang.mytextediter.ui.uiText
import com.helloluckyhuang.mytextediter.workspace.Workspace
import kotlinx.coroutines.*
import org.jetbrains.skia.FontMgr

private enum class SettingsPage(val title: String) {
    General("通用"), Appearance("外观"), Font("编辑器字体"), Editing("编辑器"), Code("代码辅助"),
    Files("文件"), Format("格式化"), Terminal("终端"), Server("语言服务器"), Keys("快捷键")
}

private class Option(
    val page: SettingsPage, val section: String, val name: String,
    val description: String, aliases: String,
    val read: (EditorSettings) -> Boolean, val update: EditorSettings.(Boolean) -> EditorSettings
) {
    val keywords = "${page.title} $section $name $description $aliases"
}

private class Choice(val page: SettingsPage, val section: String, val title: String, val id: String,
                     val hint: String, val values: List<String>, val read: (EditorSettings) -> String)

private val choices = listOf(
    Choice(SettingsPage.Terminal, "Shell", "默认 Shell", "terminalShell",
        "可输入 PowerShell、CMD、Git Bash 或程序绝对路径及参数。含空格的路径请加双引号。", emptyList(), EditorSettings::terminalShell),
    Choice(SettingsPage.Terminal, "Shell", "启动目录", "terminalDirectory",
        "未打开项目时使用。可填写目录绝对路径。", emptyList(), EditorSettings::terminalDirectory),
    Choice(SettingsPage.Terminal, "字体", "字体", "terminalFont",
        "可填写等宽字体名称或字体文件路径。", emptyList(), EditorSettings::terminalFont),
    Choice(SettingsPage.Terminal, "字体", "字号", "terminalSize",
        "终端字号，范围为 8–32。", (8..32).map { it.toString() }, EditorSettings::terminalSize),
    Choice(SettingsPage.Terminal, "字体", "字重", "terminalWeight",
        "范围为 100–900。", listOf("跟随编辑器") + (100..900 step 100).map { it.toString() }, EditorSettings::terminalWeight),
    Choice(SettingsPage.Terminal, "光标", "光标样式", "terminalCursor",
        "终端程序未指定形状时使用。", listOf("竖线", "方块", "下划线"), EditorSettings::terminalCursor),
    Choice(SettingsPage.Terminal, "行为", "右键单击", "terminalRightClick",
        "复制或粘贴模式下，有选区时复制，否则粘贴。按住 Alt 可显示菜单。", listOf("显示菜单", "复制或粘贴"), EditorSettings::terminalRightClick),
    Choice(SettingsPage.General, "语言", "界面语言", "uiLanguage",
        "菜单、设置项与主要操作。", listOf("跟随系统", "简体中文", "English"), EditorSettings::uiLanguage),
    Choice(SettingsPage.Files, "路径与过滤", "拖入目录", "folderDrop",
        "从系统拖入的目录是否添加到项目", listOf("每次询问", "打开", "忽略"), EditorSettings::folderDrop),
    Choice(SettingsPage.General, "提示框联动", "打开另一目录的窗口", "folderWindow",
        "在提示框选择不再询问时记住选择。", listOf("每次询问", "当前窗口", "新窗口"), EditorSettings::folderWindow),
    Choice(SettingsPage.Files, "查找", "在文件中查找", "findPlace",
        "从快捷键或命令面板打开时显示在侧栏还是对话框中", listOf("随键位方案", "侧栏", "对话框"), EditorSettings::findPlace),
    Choice(SettingsPage.Format, "修复工具", "各语言的修复命令", "fixers",
        "JSON 命令数组，标准输入和输出使用 UTF-8，支持 {file} 参数", listOf(), EditorSettings::fixers),
    Choice(SettingsPage.Format, "格式化工具", "各语言的格式化命令", "formatters",
        "JSON，例如 {\"go\":[\"C:/Go/bin/gofmt.exe\"]}，留空自动寻找", listOf(), EditorSettings::formatters),
    Choice(SettingsPage.Format, "保存时", "排除的语言", "skipLanguages",
        "逗号分隔语言 ID", listOf(), EditorSettings::skipLanguages),
    Choice(SettingsPage.Appearance, "背景", "不透明度", "opacity",
        "数值越大，图片越明显", listOf("5%", "10%", "15%", "20%", "30%", "40%", "50%"), EditorSettings::opacity),
    Choice(SettingsPage.Appearance, "背景", "显示方式", "fit",
        "图片与窗口比例不同时的铺放方式", listOf("填充", "适应", "拉伸", "居中"), EditorSettings::fit),
    Choice(SettingsPage.Appearance, "背景", "图片", "picture",
        "本机图片路径，留空关闭", listOf(), EditorSettings::picture),
    Choice(SettingsPage.Appearance, "深色主题", "深色主题", "dark",
        "", listOf("经典暗色"), EditorSettings::dark),
    Choice(SettingsPage.Appearance, "浅色主题", "浅色主题", "light",
        "", listOf("经典亮色"), EditorSettings::light),
    Choice(SettingsPage.Appearance, "主题", "颜色模式", "mode",
        "", listOf("跟随系统", "浅色", "深色"), EditorSettings::mode),
    Choice(SettingsPage.Keys, "无独立设置行", "等待组合键", "chordTimeout",
        "等待第二个按键的毫秒数（0–60000）", listOf(), EditorSettings::chordTimeout),
    Choice(SettingsPage.Keys, "命令绑定", "命令快捷键", "bindings",
        "例如 Ctrl+J=新建文本文件;Ctrl+K Ctrl+S=设置，支持菜单命令", listOf(), EditorSettings::bindings),
    Choice(SettingsPage.General, "启动", "启动页面", "startPage", "",
        listOf("开始页", "新建文件"), EditorSettings::startPage),
    Choice(SettingsPage.General, "保存", "自动保存", "autoSave", "",
        listOf("关闭", "切换焦点", "停止输入后"), EditorSettings::autoSave),
    Choice(SettingsPage.Appearance, "字体", "字体", "uiFont", "",
        listOf("系统字体", "Microsoft YaHei UI", "Segoe UI", "SimSun"), EditorSettings::uiFont),
    Choice(SettingsPage.Appearance, "字体", "字号", "uiSize", "",
        listOf("12", "13", "14", "15", "16"), EditorSettings::uiSize),
    Choice(SettingsPage.Appearance, "字体", "字重", "uiWeight", "",
        listOf("300", "400", "500", "600"), EditorSettings::uiWeight),
    Choice(SettingsPage.Appearance, "界面", "缩放", "zoom", "",
        listOf("80%", "90%", "100%", "110%", "125%", "150%"), EditorSettings::zoom),
    Choice(SettingsPage.Appearance, "界面", "动态效果", "motion", "",
        listOf("跟随系统", "开", "关"), EditorSettings::motion),
    Choice(SettingsPage.Font, "字体", "行高", "lineHeight", "",
        listOf("1.2", "1.4", "20/13", "1.6", "1.8", "2"), EditorSettings::lineHeight),
    Choice(SettingsPage.Font, "字体", "字重", "weight", "",
        listOf("300", "400", "500", "600", "700"), EditorSettings::weight),
    Choice(SettingsPage.Editing, "文本", "制表符长度", "tabSize", "",
        listOf("2", "3", "4", "6", "8"), EditorSettings::tabSize),
    Choice(SettingsPage.Editing, "文本", "分词符", "separators", "留空使用内置规则",
        listOf(), EditorSettings::separators),
    Choice(SettingsPage.Editing, "显示", "长行参考线", "rulers", "逗号分隔列号，如 80,120",
        listOf(), EditorSettings::rulers),
    Choice(SettingsPage.Editing, "显示", "空白字符", "spaces", "",
        listOf("选中时", "关闭", "始终"), EditorSettings::spaces),
    Choice(SettingsPage.Editing, "括号", "括号对引导线", "bracketLines", "",
        listOf("关闭", "当前括号对", "全部"), EditorSettings::bracketLines),
    Choice(SettingsPage.Editing, "括号", "横向引导线", "horizontalLines", "",
        listOf("关闭", "当前括号对"), EditorSettings::horizontalLines),
    Choice(SettingsPage.Editing, "光标", "光标样式", "caretStyle", "",
        listOf("竖线", "方块", "下划线"), EditorSettings::caretStyle),
    Choice(SettingsPage.Editing, "新建文件", "默认语言", "defaultLanguage", "",
        listOf("纯文本", "kotlin", "java", "python", "javascript", "typescript", "json", "markdown", "html", "css", "sql", "xml", "yaml", "c", "cpp", "rust", "go"), EditorSettings::defaultLanguage),
    Choice(SettingsPage.Files, "标签页", "标签数量上限", "tabLimit", "0 为不限制，固定和未保存标签不计入淘汰候选",
        listOf(), EditorSettings::tabLimit),
    Choice(SettingsPage.Files, "文件树", "排序方式", "sorting", "",
        listOf("名称", "扩展名", "修改时间", "大小"), EditorSettings::sorting),
    Choice(SettingsPage.Files, "路径与过滤", "复制路径的分隔符", "pathStyle", "",
        listOf("保持原样", "/", "\\"), EditorSettings::pathStyle),
    Choice(SettingsPage.Files, "路径与过滤", "复制相对路径的分隔符", "relativeStyle", "",
        listOf("保持原样", "/", "\\"), EditorSettings::relativeStyle),
    Choice(SettingsPage.Files, "路径与过滤", "排除的文件", "exclusions", "逗号分隔的 glob，留空则不额外排除",
        listOf(), EditorSettings::exclusions),
    Choice(SettingsPage.Keys, "键位方案", "键位方案", "keymap", "",
        listOf("IDEA", "VS Code"), EditorSettings::keymap),
    Choice(SettingsPage.Editing, "无独立设置行", "扩展名语言映射", "extensions", "示例：abc=kotlin,foo=python",
        listOf(), EditorSettings::extensions),
    Choice(SettingsPage.Editing, "无独立设置行", "光标距窗口边缘行数", "scrollMargin", "0–999 行",
        listOf(), EditorSettings::scrollMargin)
)

private val options = listOf(
    Option(SettingsPage.Terminal, "光标", "光标闪烁",
        "终端程序指定闪烁方式时，以程序为准。", "terminalBlink", EditorSettings::terminalBlink) { change("terminalBlink", it.toString()) },
    Option(SettingsPage.Terminal, "行为", "选中时复制",
        "选中文字后自动复制到剪贴板。", "terminalCopy", EditorSettings::terminalCopy) { change("terminalCopy", it.toString()) },
    Option(SettingsPage.Terminal, "行为", "关闭前确认",
        "关闭仍有程序运行的终端前先确认。", "terminalConfirm", EditorSettings::terminalConfirm) { change("terminalConfirm", it.toString()) },
    Option(SettingsPage.Terminal, "行为", "恢复上次的输出",
        "重新打开项目时显示各终端最近的输出。内容以明文保存在本机。", "terminalRestore", EditorSettings::terminalRestore) { change("terminalRestore", it.toString()) },
    Option(SettingsPage.Terminal, "行为", "终端应用优先",
        "优先将快捷键交给终端程序，终端管理和复制、粘贴除外。", "terminalPriority", EditorSettings::terminalPriority) { change("terminalPriority", it.toString()) },
    Option(SettingsPage.Format, "保存时", "修复问题",
        "格式化前运行修复工具。只在可信项目中启用。", "fixSave", EditorSettings::fixSave) { change("fixSave", it.toString()) },
    Option(SettingsPage.Format, "保存时", "格式化",
        "保存前调用本机格式化工具，限 2 MiB 以内的文件。", "formatSave", EditorSettings::formatSave) { change("formatSave", it.toString()) },
    Option(SettingsPage.Editing, "文本", "CSV、TSV 按列对齐",
        "按当前数据页对齐 CSV 和 TSV，自动换行时保留原排版", "alignColumns", EditorSettings::alignColumns) { change("alignColumns", it.toString()) },
    Option(SettingsPage.Server, "启动与显示", "内联提示",
        "在行末显示语言服务器提供的类型和参数提示", "hints", EditorSettings::hints) { change("hints", it.toString()) },
    Option(SettingsPage.Editing, "光标", "平滑光标",
        "同一行内移动竖线光标时使用平滑动画", "smoothCaret", EditorSettings::smoothCaret) { change("smoothCaret", it.toString()) },
    Option(SettingsPage.Editing, "诊断与悬停", "悬停卡片显示在上方",
        "悬停说明和诊断卡片优先显示在所在行的上方，放不下时显示在下方", "hoverAbove", EditorSettings::hoverAbove) { change("hoverAbove", it.toString()) },
    Option(SettingsPage.Editing, "显示", "缩略图",
        "在右侧显示彩色代码缩略图，单击定位，拖动视口浏览全文", "minimap", EditorSettings::minimap) { change("minimap", it.toString()) },
    Option(SettingsPage.Editing, "文本", "拖放编辑",
        "拖动所选文字以移动，按住 Ctrl（macOS 上为 ⌥）则复制", "dragEdit", EditorSettings::dragEdit) { change("dragEdit", it.toString()) },
    Option(SettingsPage.General, "保存", "热退出",
        "退出时在本机保存未保存的草稿，无参数启动时恢复。超过 16 MiB 的文件仍询问保存。", "hotExit", EditorSettings::hotExit) { change("hotExit", it.toString()) },
    Option(SettingsPage.Files, "文件树", "紧凑目录",
        "把只含一个子目录的目录合并为一行", "compact", EditorSettings::compact) { change("compact", it.toString()) },
    Option(SettingsPage.Files, "文件树", "粘滞目录",
        "滚动时将上级目录固定在文件树顶部", "stickyTree", EditorSettings::stickyTree) { change("stickyTree", it.toString()) },
    Option(SettingsPage.General, "启动", "恢复上次的会话",
        "启动时重新打开上次的目录或文件及其标签页", "restore", EditorSettings::restore) { change("restore", it.toString()) },
    Option(SettingsPage.General, "窗口", "记住窗口位置",
        "新窗口沿用上次关闭时的大小和位置", "rememberBounds", EditorSettings::rememberBounds) { change("rememberBounds", it.toString()) },
    Option(SettingsPage.General, "窗口", "在新窗口打开外部文件",
        "目录之外的文件在未打开目录的窗口或新窗口中打开", "externalWindow", EditorSettings::externalWindow) { change("externalWindow", it.toString()) },
    Option(SettingsPage.General, "窗口", "自动关闭空窗口",
        "未打开目录的窗口在最后一个标签关闭后随之关闭", "closeEmpty", EditorSettings::closeEmpty) { change("closeEmpty", it.toString()) },
    Option(SettingsPage.General, "窗口", "关闭前确认",
        "关闭窗口或退出前请求确认", "confirmExit", EditorSettings::confirmExit) { change("confirmExit", it.toString()) },
    Option(SettingsPage.General, "保存", "关闭标签页时放弃修改",
        "开启后，关闭标签会直接放弃未保存的修改。", "discard", EditorSettings::discard) { change("discard", it.toString()) },
    Option(SettingsPage.General, "最近打开", "记录最近打开的目录",
        "将打开的目录加入最近列表", "recentDirs", EditorSettings::recentDirs) { change("recentDirs", it.toString()) },
    Option(SettingsPage.General, "最近打开", "记录最近打开的文件",
        "将打开的文件加入最近列表", "recentFiles", EditorSettings::recentFiles) { change("recentFiles", it.toString()) },
    Option(SettingsPage.Appearance, "界面", "状态栏",
        "在窗口底部显示光标位置、编码、分支等", "statusBar", EditorSettings::statusBar) { change("statusBar", it.toString()) },
    Option(SettingsPage.Font, "字体", "连字",
        "字体支持时把 ->、=== 等显示为连字", "ligatures", EditorSettings::ligatures) { change("ligatures", it.toString()) },
    Option(SettingsPage.Font, "字体", "斜体注释",
        "以斜体显示代码注释", "italic", EditorSettings::italic) { change("italic", it.toString()) },
    Option(SettingsPage.Font, "字体", "滚轮缩放",
        "按住 Ctrl 并滚动鼠标滚轮，调整当前编辑器的字号。", "wheelZoom", EditorSettings::wheelZoom) { change("wheelZoom", it.toString()) },
    Option(SettingsPage.Editing, "文本", "完整显示超长行",
        "超过 10000 字符的行不截断，超出部分不着色", "longLines", EditorSettings::longLines) { change("longLines", it.toString()) },
    Option(SettingsPage.Editing, "显示", "行号",
        "在编辑区左侧显示行号、折叠箭头和书签，关闭后只保留改动标记", "numbers", EditorSettings::numbers) { change("numbers", it.toString()) },
    Option(SettingsPage.Editing, "显示", "未保存修改标记",
        "在行号栏标出尚未保存的修改", "changes", EditorSettings::changes) { change("changes", it.toString()) },
    Option(SettingsPage.Editing, "显示", "换行符",
        "在行尾标出换行符：↓ LF，↵ CRLF，← CR", "eolMarks", EditorSettings::eolMarks) { change("eolMarks", it.toString()) },
    Option(SettingsPage.Editing, "显示", "控制字符",
        "用标签标出不可见的控制字符（如 VT、FS、STX）", "controls", EditorSettings::controls) { change("controls", it.toString()) },
    Option(SettingsPage.Editing, "显示", "颜色预览",
        "在颜色值前显示对应的色块", "colors", EditorSettings::colors) { change("colors", it.toString()) },
    Option(SettingsPage.Editing, "诊断与悬停", "行内诊断",
        "在错误和警告所在行的行尾显示说明，并为该行铺一层浅色", "inlineProblems", EditorSettings::inlineProblems) { change("inlineProblems", it.toString()) },
    Option(SettingsPage.Editing, "括号", "高亮当前括号对",
        "用更深的颜色绘制光标所在括号对的引导线", "highlightPair", EditorSettings::highlightPair) { change("highlightPair", it.toString()) },
    Option(SettingsPage.Editing, "光标", "光标闪烁",
        "让编辑器和输入框中的光标闪烁", "blink", EditorSettings::blink) { change("blink", it.toString()) },
    Option(SettingsPage.Editing, "自动配对", "引号",
        "输入双引号、单引号或反引号时补上另一半", "quotes", EditorSettings::quotes) { change("quotes", it.toString()) },
    Option(SettingsPage.Editing, "自动配对", "中文括号和引号",
        "仅在 Markdown 中补全中文括号和引号。", "chinese", EditorSettings::chinese) { change("chinese", it.toString()) },
    Option(SettingsPage.Editing, "新建文件", "粘贴时识别语言",
        "向空白的未命名文件粘贴时按内容识别语言", "detectPaste", EditorSettings::detectPaste) { change("detectPaste", it.toString()) },
    Option(SettingsPage.Files, "标签页", "预览标签页",
        "单击在预览标签页中打开，双击或编辑后保留", "previewTabs", EditorSettings::previewTabs) { change("previewTabs", it.toString()) },
    Option(SettingsPage.Files, "标签页", "双击关闭标签页",
        "双击标签页将其关闭，不再用于保留预览标签页", "doubleClose", EditorSettings::doubleClose) { change("doubleClose", it.toString()) },
    Option(SettingsPage.Files, "标签页", "双击标签栏新建文件",
        "双击标签栏的空白处新建未命名文件，不再缩放窗口", "doubleNew", EditorSettings::doubleNew) { change("doubleNew", it.toString()) },
    Option(SettingsPage.Files, "标签页", "完整显示文件名",
        "标签页显示完整的文件名，不截短", "fullNames", EditorSettings::fullNames) { change("fullNames", it.toString()) },
    Option(SettingsPage.Files, "文件树", "显示文件详情",
        "鼠标停在文件上时显示大小和修改时间", "details", EditorSettings::details) { change("details", it.toString()) },
    Option(SettingsPage.Files, "文件树", "显示缩进引导线",
        "用竖线标出目录层级", "treeGuides", EditorSettings::treeGuides) { change("treeGuides", it.toString()) },
    Option(SettingsPage.Files, "文件树", "悬停展开长名称",
        "关闭后用提示框显示完整路径，行内按钮固定在行尾", "expandName", EditorSettings::expandName) { change("expandName", it.toString()) },
    Option(SettingsPage.Files, "文件树", "自动定位当前文件",
        "切换文件时在文件树中展开并选中它", "reveal", EditorSettings::reveal) { change("reveal", it.toString()) },
    Option(SettingsPage.Format, "保存时", "删除行尾空白",
        "保存前删除各行末尾的空格和 Tab，Markdown 文件除外；.editorconfig 的设置优先", "trim", EditorSettings::trim) { change("trim", it.toString()) },
    Option(SettingsPage.Format, "保存时", "末尾补换行",
        "保存前在文件末尾补一个换行；.editorconfig 的设置优先", "finalLine", EditorSettings::finalLine) { change("finalLine", it.toString()) },
    Option(SettingsPage.Server, "启动与显示", "启动所有项目的语言服务器",
        "打开项目时直接启动找到的语言服务器，不再询问；服务器可能运行项目中的代码", "autoLsp", EditorSettings::autoLsp) { change("autoLsp", it.toString()) },
    Option(SettingsPage.Files, "提示框联动", "拖动文件前确认",
        "可从拖动确认框记住选择。", "confirmDrag", EditorSettings::confirmDrag) { change("confirmDrag", it.toString()) },
    Option(SettingsPage.Editing, "输入", "自动配对括号",
        "输入左括号时补全另一侧，也可包裹选中文本。", "自动闭合 自动补全 quote bracket pairs",
        EditorSettings::pairs) { copy(pairs = it) },
    Option(SettingsPage.Editing, "文本显示", "自动换行",
        "根据窗口宽度折行显示，保留文件原有的换行符。", "软换行 word wrap",
        EditorSettings::wrap) { copy(wrap = it) },
    Option(SettingsPage.Code, "代码结构", "作用域吸顶",
        "滚动时在编辑区顶部保留外层作用域，点击可跳转。", "粘性滚动 黏性滚动 sticky scroll",
        EditorSettings::sticky) { copy(sticky = it) },
    Option(SettingsPage.Code, "代码结构", "缩进引导线",
        "用竖线标出缩进层级，突出当前层级。", "缩进线 indent guides",
        EditorSettings::guides) { copy(guides = it) },
    Option(SettingsPage.Code, "代码结构", "彩虹括号",
        "按嵌套层级区分配对括号的颜色。", "rainbow brackets",
        EditorSettings::rainbow) { copy(rainbow = it) },
    Option(SettingsPage.Code, "匹配高亮", "同名符号高亮",
        "高亮光标所在符号的其他出现位置。", "变量 单词 occurrences symbol",
        EditorSettings::occurrences) { copy(occurrences = it) },
    Option(SettingsPage.Code, "匹配高亮", "选中文本高亮",
        "选中文本时高亮其他相同内容。", "选区 selection highlight",
        EditorSettings::selection) { copy(selection = it) }
)

private val Muted get() = com.helloluckyhuang.mytextediter.ui.Muted
private val Selected get() = tone(Color(0xFFDCEEEA), 0xFF344D62)

@Composable
private fun SettingsNavigation(current: SettingsPage?, select: (SettingsPage) -> Unit) {
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        for (page in SettingsPage.entries) {
            val selected = current == page
            val interaction = remember { MutableInteractionSource() }
            Row(Modifier.padding(horizontal = 6.dp, vertical = 1.dp).fillMaxWidth().height(35.dp)
                .choiceSurface(interaction, selected, Selected)
                .selectable(selected, interaction, indication = null, role = Role.Tab) { select(page) },
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(3.dp).height(23.dp).background(if (selected) Accent else Color.Transparent, CircleShape))
                SettingText(uiText(page.title), Modifier.padding(start = 16.dp), if (selected) Accent else InkColor, bold = selected)
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        SettingText(title, Modifier.widthIn(max = 350.dp), color = Accent, bold = true)
        Box(Modifier.padding(start = 10.dp).weight(1f).height(1.dp).background(Line))
    }
}

@Composable
internal fun SettingsWindow(ws: Workspace) {
    val original = remember { Appearance.current }
    var page by remember { mutableStateOf(SettingsPage.General) }
    val filter = rememberTextFieldState()
    val filterFocus = remember { FocusRequester() }
    val keyword = filter.text.toString().trim()
    val filtering = keyword.isNotEmpty()
    val tokens = remember(keyword) { keyword.split(Regex("\\s+")) }
    fun matches(text: String) = tokens.all { text.contains(it, ignoreCase = true) }
    fun clearFilter() = filter.setTextAndPlaceCursorAtEnd("")
    val showFont = if (filtering) matches("正文字体 系统字体 字体名称 font family") || keyword == SettingsPage.Font.title else page == SettingsPage.Font
    val showSize = if (filtering) matches("字体与字号 字体大小 字号 font size 缩放") else page == SettingsPage.Font
    val (fontOptions, visible) = remember(page, keyword, Appearance.current.uiLanguage) {
        options.filter { if (filtering) matches(it.keywords + " " + uiText(it.name)) else it.page == page }
            .partition { it.page == SettingsPage.Font }
    }
    val (fontChoices, entries) = choices.filter { if (filtering) matches("${it.page.title} ${uiText(it.title)} ${it.title} ${it.section} ${it.hint} ${it.id}") else page == it.page }
        .partition { it.page == SettingsPage.Font }
    val showThemes = if (filtering) matches("导入 VS Code 配色主题 import vscode theme") else page == SettingsPage.Appearance
    val showServer = if (filtering) matches("语言服务器命令 高级参数 项目服务器选择 LSP server") else page == SettingsPage.Server
    val showPreview = showFont || showSize || fontOptions.isNotEmpty() || fontChoices.isNotEmpty()
    val count = entries.size + visible.size + fontOptions.size + fontChoices.size +
        listOf(showFont, showSize, showThemes, showServer).count { it }
    var draft by remember { mutableStateOf(original) }
    val sizeInput = rememberTextFieldState(original.size.toString())
    val size = sizeInput.text.toString().toIntOrNull()
    val valid = size != null && size in MIN_SIZE..MAX_SIZE
    val preview = if (valid) size else original.size
    val search = rememberTextFieldState()
    var fonts by remember { mutableStateOf(listOf(original.font)) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var themePicker by remember { mutableStateOf(false) }
    var theme by remember { mutableStateOf<ThemeDraft?>(null) }
    var resetId by remember { mutableIntStateOf(0) }
    var imported by remember { mutableStateOf(false) }
    var transfer by remember { mutableStateOf<Boolean?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun close() { if (!saving) ws.dismiss() }
    fun setSize(n: Int) = sizeInput.setTextAndPlaceCursorAtEnd(n.coerceIn(MIN_SIZE, MAX_SIZE).toString())
    fun save() {
        if (saving) return
        if (!valid) { clearFilter(); page = SettingsPage.Font; return }
        if (draft.chordTimeout.toIntOrNull() !in 0..60000) {
            error = "组合键等待时间应为 0–60000 毫秒"
            return
        }
        if (draft.tabLimit.toIntOrNull() !in 0..10000 || draft.scrollMargin.toIntOrNull() !in 0..999 ||
            draft.rulers.isNotBlank() && draft.rulers.split(",").any { it.trim().toIntOrNull() !in 1..100000 }) {
            error = "请检查标签上限、光标边距和参考线列号"
            return
        }
        try {
            for (config in listOf(draft.formatters, draft.fixers)) if (config.isNotBlank())
                LanguageServers.parse(config)
        } catch (e: Exception) {
            error = e.message ?: "请检查工具命令"
            return
        }
        val settings = draft.copy(size = preview)
        error = ""
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    com.helloluckyhuang.mytextediter.terminal.validateTerminalSettings(settings)
                }
                Appearance.save(settings, backup = imported)
                ws.tabs.forEach { tab ->
                    tab.resetZoom()
                    if (original.tabSize != settings.tabSize && tab.doc.indentUnit == " ".repeat(original.tabSize.toIntOrNull()?.coerceIn(1, 16) ?: 4))
                        tab.doc.indentUnit = " ".repeat(TAB_SIZE)
                }
                ws.dismiss()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "无法保存设置" }
            finally { saving = false }
        }
    }

    // Enumerate system fonts only when the settings dialog is opened.
    LaunchedEffect(Unit) {
        fonts = withContext(Dispatchers.Default) {
            val manager = FontMgr.default
            (List(manager.familiesCount) { manager.getFamilyName(it) } + DEFAULT_FONT + original.font)
                .filter { it.isNotBlank() && !it.startsWith("@") }
                .distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)
        }
    }
    val query = search.text.toString().trim()
    val filtered = remember(fonts, query) { fonts.filter { it.contains(query, ignoreCase = true) } }
    LaunchedEffect(filtered) {
        if (filtered.isNotEmpty()) list.scrollToItem(filtered.indexOf(draft.font).coerceAtLeast(0))
    }
    DialogWindow(onCloseRequest = ::close, title = uiText("设置"), resizable = false,
        state = rememberDialogState(width = 706.dp, height = 556.dp),
        onPreviewKeyEvent = {
            when {
                it.type != KeyEventType.KeyDown -> false
                it.key == Key.F && it.isCtrlPressed -> {
                    filterFocus.requestFocus()
                    filter.edit { selection = androidx.compose.ui.text.TextRange(0, length) }
                    true
                }
                it.key == Key.Escape && filter.composition != null -> false
                it.key == Key.Escape -> { if (filter.text.isNotEmpty()) clearFilter() else close(); true }
                it.key == Key.Tab && it.isCtrlPressed -> {
                    clearFilter()
                    val pages = SettingsPage.entries
                    page = pages[(page.ordinal + if (it.isShiftPressed) -1 else 1).mod(pages.size)]
                    true
                }
                else -> false
            }
        }) {
        if (themePicker) com.helloluckyhuang.mytextediter.ui.SwingPicker(window, null, false, null,
            dismiss = { themePicker = false }, failed = { error = it; themePicker = false }) { path ->
            themePicker = false
            scope.launch {
                try { theme = withContext(Dispatchers.IO) { readTheme(path) } }
                catch (e: Exception) { error = "主题读取失败：" + e.message.orEmpty() }
            }
        }
        theme?.let { candidate ->
            ThemePreview(candidate, draft, { theme = null }) { settings ->
                scope.launch {
                    try {
                        val changes = settings.extra.filterKeys { it.startsWith("theme.") || it in setOf("mode", "light", "dark") }
                        val current = Appearance.current
                        Appearance.save(current.copy(extra = current.extra + changes))
                        draft = settings
                    } catch (e: Exception) { error = e.message ?: "保存主题失败" }
                }
            }
        }
        transfer?.let { exporting ->
            com.helloluckyhuang.mytextediter.ui.SwingPicker(window, null, false,
                if (exporting) "MyTextEditer.properties" else null,
                dismiss = { transfer = null }, failed = { error = it; transfer = null }) { path ->
                transfer = null
                scope.launch {
                    try {
                        if (exporting) Appearance.export(path, draft.copy(size = preview))
                        else {
                            draft = withContext(Dispatchers.IO) { Appearance.read(path) }
                            val localTools = setOf("formatters", "fixers", "formatSave", "fixSave", "autoLsp", "terminalShell")
                            draft = draft.copy(extra = (draft.extra - localTools) + original.extra.filterKeys { it in localTools })
                            resetId++
                            imported = true
                            setSize(draft.size)
                        }
                        error = if (exporting) "已导出" else "确定后生效，保留本机工具配置"
                    } catch (e: Exception) { error = e.message ?: "设置读写失败" }
                }
            }
        }
        Column(Modifier.fillMaxSize().background(Surface)) {
            Row(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.width(168.dp).fillMaxHeight().background(Paper)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(Modifier.fillMaxWidth().height(27.dp), verticalAlignment = Alignment.CenterVertically) {
                            Label(uiText("搜索设置"), Modifier.weight(1f), bold = true)
                            if (filter.text.isEmpty()) Label("Ctrl+F", color = Muted)
                            else ButtonText(uiText("清除"), onClick = ::clearFilter)
                        }
                        Field(filter, Modifier.fillMaxWidth().focusRequester(filterFocus))
                    }
                    Box(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        SettingsNavigation(if (filtering) null else page) { clearFilter(); page = it }
                    }
                }
                Box(Modifier.fillMaxHeight().width(1.dp).background(Line))
                Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 22.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    BasicText(if (filtering) "搜索结果（$count）" else uiText(page.title), style = TextStyle(color = InkColor, fontSize = 18.sp, fontWeight = FontWeight.SemiBold))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
                    val scroll = rememberScrollState()
                    LaunchedEffect(page, keyword) { scroll.scrollTo(0) }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        Column(Modifier.fillMaxSize().padding(end = 12.dp).verticalScroll(scroll),
                            verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            if (count == 0) {
                                Label("没有匹配的设置，请尝试其他关键词。", color = Muted)
                            }
                            if (filtering && showPreview) Section(uiText(SettingsPage.Font.title))
                            if (showFont) {
                                SettingRow("搜索系统字体", "") {
                                    Field(search, SettingFieldSize)
                                }
                                Box(Modifier.height(146.dp).fillMaxWidth().controlSurface(Surface, outline = Line).padding(3.dp)) {
                                    if (filtered.isEmpty()) Label("没有匹配的字体", Modifier.padding(8.dp), Muted)
                                    LazyColumn(Modifier.fillMaxSize().padding(end = 13.dp).selectableGroup(), state = list) {
                                        items(filtered, key = { it }) { name ->
                                            val selected = draft.font == name
                                            val interaction = remember { MutableInteractionSource() }
                                            Box(Modifier.fillMaxWidth().height(26.dp)
                                                .choiceSurface(interaction, selected, Selected)
                                                .selectable(selected, interaction, indication = null) { draft = draft.copy(font = name) }
                                                .padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
                                                SettingText(name, color = if (selected) Accent else InkColor, bold = selected)
                                            }
                                        }
                                    }
                                    VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                                }
                            }
                            if (showPreview) {
                                Label("预览", Modifier.padding(start = 6.dp), color = Muted)
                                FontPreview(draft.copy(size = preview), Modifier.fillMaxWidth().height(110.dp))
                            }
                            if (showSize) {
                                SettingRow(uiText("字号"), "${draft.font}  ·  $MIN_SIZE – $MAX_SIZE") {
                                    Row(Modifier.width(SettingWidth), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                        IconButton("minus", "减小字号") { setSize(preview - 1) }
                                        Field(sizeInput, Modifier.weight(1f), submit = ::save)
                                        IconButton("plus", "增大字号") { setSize(preview + 1) }
                                    }
                                }
                            }
                            for (choice in fontChoices) key(choice.id) {
                                SettingRow(uiText(choice.title), choice.hint) {
                                    SettingDropdown(choice.read(draft), choice.values) { draft = draft.change(choice.id, it) }
                                }
                            }
                            for (option in fontOptions) key(option) {
                                Check(uiText(option.name), option.description, option.read(draft)) { draft = option.update(draft, it) }
                            }
                            if (showThemes) {
                                Row(Modifier.align(Alignment.End).padding(end = 6.dp)) {
                                    SettingButton(uiText("导入 VS Code 配色主题…")) { themePicker = true }
                                }
                            }
                            if (showServer) {
                                Row(Modifier.align(Alignment.End).padding(end = 6.dp)) {
                                    SettingButton(uiText("服务器命令和高级参数…")) {
                                        val path = LanguageServers.config
                                        val initial = runCatching {
                                            if (java.nio.file.Files.exists(path)) java.nio.file.Files.readString(path).removePrefix("\uFEFF") else "{}"
                                        }
                                        initial.onSuccess { ws.prompt = com.helloluckyhuang.mytextediter.app.Prompt.Configure(true, it) }
                                            .onFailure { error = it.message.orEmpty() }
                                    }
                                }
                            }
                            val sections = (entries.map { it.page to it.section } + visible.map { it.page to it.section }).distinct()
                            for ((category, section) in sections) {
                                Section(if (filtering) "${uiText(category.title)} · ${uiText(section)}" else uiText(section))
                                for (option in visible.filter { it.page == category && it.section == section }) key(option) {
                                    Check(uiText(option.name), option.description, option.read(draft)) { draft = option.update(draft, it) }
                                }
                                for (entry in entries.filter { it.page == category && it.section == section }) key(entry.id, resetId) {
                                    val value = if (entry.id == "spaces" && draft.showWhitespace) "始终" else entry.read(draft)
                                    fun update(next: String) {
                                        draft = draft.change(entry.id, next)
                                        if (entry.id == "spaces") draft = draft.copy(showWhitespace = next == "始终")
                                    }
                                    SettingRow(uiText(entry.title), entry.hint) {
                                        if (entry.values.isEmpty()) {
                                            val input = rememberTextFieldState(value)
                                            LaunchedEffect(input) {
                                                snapshotFlow { input.text.toString() }.collect { text ->
                                                    if (text != entry.read(draft)) update(text)
                                                }
                                            }
                                            val presets = when (entry.id) {
                                                "terminalShell" -> listOf("系统默认") + com.helloluckyhuang.mytextediter.terminal.Shell.entries.map { it.label }
                                                "terminalFont" -> listOf("跟随编辑器") + fonts
                                                "terminalDirectory" -> listOf("用户主目录")
                                                else -> emptyList()
                                            }
                                            if (presets.isEmpty()) Field(input, SettingFieldSize)
                                            else SettingDropdown(value, presets, input) { input.setTextAndPlaceCursorAtEnd(it) }
                                        } else {
                                            val prefix = "theme.${entry.id}."
                                            val themes = if (entry.id == "light" || entry.id == "dark")
                                                draft.extra.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
                                            else emptyList()
                                            SettingDropdown(value, entry.values + themes, change = ::update)
                                        }
                                    }
                                }
                            }
                        }
                        VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
            Row(Modifier.fillMaxWidth().background(Paper).padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ButtonText(uiText("导入设置")) { transfer = false }
                ButtonText(uiText("导出设置")) { transfer = true }
                ButtonText(uiText("恢复全部默认值")) {
                    resetId++
                    draft = EditorSettings()
                    setSize(draft.size)
                    search.setTextAndPlaceCursorAtEnd("")
                    if (query.isEmpty()) scope.launch { list.scrollToItem(fonts.indexOf(DEFAULT_FONT).coerceAtLeast(0)) }
                }
                SettingText(if (!valid) "字号请输入 $MIN_SIZE 到 $MAX_SIZE 的整数" else error, Modifier.weight(1f), Syntax.ERROR, active = true)
                ButtonText(uiText("取消"), onClick = ::close)
                ButtonText(if (saving) "保存中…" else uiText("确定"), primary = true, onClick = ::save)
            }
        }
    }
}

@Composable
private fun FontPreview(settings: EditorSettings, modifier: Modifier) {
    val colors = settings.editorColors(settings.useDarkTheme())
    Canvas(modifier.controlSurface(Color(colors[0]), outline = Line).padding(9.dp).clipToBounds()) {
        val text = "->  =>  ===  !=  <=  >=\n示例文本   AaBb   0123456789\nThe quick brown fox jumps over the lazy dog."
        TextLayout(settings.font, settings.size.sp.toPx(), settings, colors[1]).use { layout ->
            val paragraph = layout.paragraph(text, if (settings.wrap) size.width else 100000f)
            try { drawIntoCanvas { paragraph.paint(it.skiaCanvas, 0f, 0f) } }
            finally { paragraph.close() }
        }
    }
}
