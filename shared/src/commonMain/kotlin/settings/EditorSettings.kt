package com.helloluckyhuang.mytextediter.settings

internal const val MIN_SIZE = 10
internal const val MAX_SIZE = 36
internal const val DEFAULT_FONT = "Consolas"

internal data class EditorSettings(val font: String = DEFAULT_FONT, val size: Int = 12, val wrap: Boolean = false,
    val pairs: Boolean = true, val sticky: Boolean = true, val guides: Boolean = true,
    val occurrences: Boolean = true, val selection: Boolean = true, val rainbow: Boolean = true,
    val showWhitespace: Boolean = false,
    val extra: Map<String, String> = emptyMap()
) {
    fun change(key: String, value: String) = copy(extra = extra + (key to value))
    val restore get() = extra["restore"]?.toBooleanStrictOrNull() ?: true
    val startPage get() = extra["startPage"] ?: "开始页"
    val rememberBounds get() = extra["rememberBounds"]?.toBooleanStrictOrNull() ?: true
    val externalWindow get() = extra["externalWindow"]?.toBooleanStrictOrNull() ?: false
    val closeEmpty get() = extra["closeEmpty"]?.toBooleanStrictOrNull() ?: false
    val confirmExit get() = extra["confirmExit"]?.toBooleanStrictOrNull() ?: false
    val autoSave get() = extra["autoSave"] ?: "关闭"
    val discard get() = extra["discard"]?.toBooleanStrictOrNull() ?: false
    val recentDirs get() = extra["recentDirs"]?.toBooleanStrictOrNull() ?: true
    val recentFiles get() = extra["recentFiles"]?.toBooleanStrictOrNull() ?: true
    val uiFont get() = extra["uiFont"] ?: "系统字体"
    val uiSize get() = extra["uiSize"] ?: "13"
    val uiWeight get() = extra["uiWeight"] ?: "400"
    val zoom get() = extra["zoom"] ?: "100%"
    val quietNotifications get() = extra["quietNotifications"] == "true"
    val statusBar get() = extra["statusBar"]?.toBooleanStrictOrNull() ?: true
    val motion get() = extra["motion"] ?: "跟随系统"
    val lineHeight get() = extra["lineHeight"] ?: "20/13"
    val weight get() = extra["weight"] ?: "400"
    val ligatures get() = extra["ligatures"]?.toBooleanStrictOrNull() ?: false
    val italic get() = extra["italic"]?.toBooleanStrictOrNull() ?: true
    val wheelZoom get() = extra["wheelZoom"]?.toBooleanStrictOrNull() ?: true
    val tabSize get() = extra["tabSize"] ?: "4"
    val longLines get() = extra["longLines"]?.toBooleanStrictOrNull() ?: false
    val separators get() = extra["separators"] ?: ""
    val numbers get() = extra["numbers"]?.toBooleanStrictOrNull() ?: true
    val rulers get() = extra["rulers"] ?: ""
    val changes get() = extra["changes"]?.toBooleanStrictOrNull() ?: false
    val spaces get() = extra["spaces"] ?: "选中时"
    val eolMarks get() = extra["eolMarks"]?.toBooleanStrictOrNull() ?: false
    val controls get() = extra["controls"]?.toBooleanStrictOrNull() ?: true
    val colors get() = extra["colors"]?.toBooleanStrictOrNull() ?: true
    val inlineProblems get() = extra["inlineProblems"]?.toBooleanStrictOrNull() ?: false
    val bracketLines get() = extra["bracketLines"] ?: "关闭"
    val horizontalLines get() = extra["horizontalLines"] ?: "当前括号对"
    val highlightPair get() = extra["highlightPair"]?.toBooleanStrictOrNull() ?: true
    val caretStyle get() = extra["caretStyle"] ?: "竖线"
    val blink get() = extra["blink"]?.toBooleanStrictOrNull() ?: true
    val quotes get() = extra["quotes"]?.toBooleanStrictOrNull() ?: true
    val chinese get() = extra["chinese"]?.toBooleanStrictOrNull() ?: true
    val defaultLanguage get() = extra["defaultLanguage"] ?: "纯文本"
    val detectPaste get() = extra["detectPaste"]?.toBooleanStrictOrNull() ?: true
    val previewTabs get() = extra["previewTabs"]?.toBooleanStrictOrNull() ?: false
    val doubleClose get() = extra["doubleClose"]?.toBooleanStrictOrNull() ?: false
    val doubleNew get() = extra["doubleNew"]?.toBooleanStrictOrNull() ?: false
    val fullNames get() = extra["fullNames"]?.toBooleanStrictOrNull() ?: true
    val tabLimit get() = extra["tabLimit"] ?: "0"
    val sorting get() = extra["sorting"] ?: "名称"
    val details get() = extra["details"]?.toBooleanStrictOrNull() ?: false
    val treeGuides get() = extra["treeGuides"]?.toBooleanStrictOrNull() ?: true
    val expandName get() = extra["expandName"]?.toBooleanStrictOrNull() ?: true
    val reveal get() = extra["reveal"]?.toBooleanStrictOrNull() ?: true
    val pathStyle get() = extra["pathStyle"] ?: "保持原样"
    val relativeStyle get() = extra["relativeStyle"] ?: "保持原样"
    val exclusions get() = extra["exclusions"] ?: "build,node_modules,.gradle,.idea"
    val trim get() = extra["trim"]?.toBooleanStrictOrNull() ?: false
    val finalLine get() = extra["finalLine"]?.toBooleanStrictOrNull() ?: false
    val autoLsp get() = extra["autoLsp"]?.toBooleanStrictOrNull() ?: false
    val keymap get() = extra["keymap"] ?: "IDEA"
    val extensions get() = extra["extensions"] ?: ""
    val confirmDrag get() = extra["confirmDrag"]?.toBooleanStrictOrNull() ?: true
    val scrollMargin get() = extra["scrollMargin"] ?: "0"
    val stickyTree get() = extra["stickyTree"]?.toBooleanStrictOrNull() ?: true
    val compact get() = extra["compact"]?.toBooleanStrictOrNull() ?: true
    val hotExit get() = extra["hotExit"]?.toBooleanStrictOrNull() ?: true
    val dragEdit get() = extra["dragEdit"]?.toBooleanStrictOrNull() ?: true
    val minimap get() = extra["minimap"]?.toBooleanStrictOrNull() ?: false
    val hoverAbove get() = extra["hoverAbove"]?.toBooleanStrictOrNull() ?: false
    val smoothCaret get() = extra["smoothCaret"]?.toBooleanStrictOrNull() ?: false
    val bindings get() = extra["bindings"] ?: ""
    val chordTimeout get() = extra["chordTimeout"] ?: "1000"
    val mode get() = extra["mode"] ?: "跟随系统"
    val light get() = extra["light"] ?: "经典亮色"
    val dark get() = extra["dark"] ?: "经典暗色"
    val picture get() = extra["picture"] ?: ""
    val fit get() = extra["fit"] ?: "填充"
    val opacity get() = extra["opacity"] ?: "15%"
    val hints get() = extra["hints"]?.toBooleanStrictOrNull() ?: true
    val alignColumns get() = extra["alignColumns"]?.toBooleanStrictOrNull() ?: true
    val formatSave get() = extra["formatSave"]?.toBooleanStrictOrNull() ?: false
    val fixSave get() = extra["fixSave"]?.toBooleanStrictOrNull() ?: false
    val skipLanguages get() = extra["skipLanguages"] ?: ""
    val formatters get() = extra["formatters"] ?: ""
    val fixers get() = extra["fixers"] ?: ""
    val findPlace get() = extra["findPlace"] ?: "随键位方案"
    val folderWindow get() = extra["folderWindow"] ?: "每次询问"
    val folderDrop get() = extra["folderDrop"] ?: "每次询问"
    val uiLanguage get() = extra["uiLanguage"] ?: "跟随系统"
}
