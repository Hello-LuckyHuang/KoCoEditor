package com.helloluckyhuang.mytextediter.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.gson.JsonParser
import com.helloluckyhuang.mytextediter.settings.EditorSettings
import com.helloluckyhuang.mytextediter.ui.*
import com.helloluckyhuang.mytextediter.ui.components.*
import java.nio.file.Files
import java.nio.file.Path

internal data class ThemeDraft(val name: String, val dark: Boolean, val colors: List<String>)

@Composable
internal fun EditorSettings.useDarkTheme() = when (mode) {
    "深色" -> true
    "浅色" -> false
    else -> androidx.compose.foundation.isSystemInDarkTheme()
}

@Composable
internal fun EditorSettings.editorColors(isDark: Boolean): List<Int> {
    val id = if (isDark) "theme.dark.$dark" else "theme.light.$light"
    val custom = extra[id]
    return remember(isDark, custom) {
        val defaults = themeDefaults(isDark)
        val hex = Regex("#[0-9A-Fa-f]{6}")
        val values = custom?.split(",")?.takeIf { (it.size == 15 || it.size == defaults.size) && it.all(hex::matches) }
        // Older imports end at editorBracketMatch.background.
        (if (values == null) defaults else values + defaults.drop(values.size)).map { 0xFF000000.toInt() or it.drop(1).toInt(16) }
    }
}

// VS Code uses JSON with comments, trailing commas and #RRGGBBAA colors.
private val jsonTokens = Regex(""""(?:\\.|[^"\\])*"|//[^\r\n]*|/\*[\s\S]*?\*/""")
private val trailingComma = Regex(""""(?:\\.|[^"\\])*"|,(?=\s*[}\]])""")
private fun jsonc(path: Path): com.google.gson.JsonObject {
    require(Files.size(path) <= 4_194_304) { "主题文件过大" }
    val source = Files.readString(path).removePrefix("\uFEFF")
    val clean = jsonTokens.replace(source) { if (it.value.startsWith('/')) " " else it.value }
    return JsonParser.parseString(trailingComma.replace(clean) { if (it.value == ",") "" else it.value }).asJsonObject
}

private fun String.rgb(base: String = "#FFFFFF"): String {
    val raw = removePrefix("#")
    val hex = if (raw.length in 3..4) raw.map { "$it$it" }.joinToString("") else raw
    require(hex.length in listOf(6, 8) && hex.all { it.digitToIntOrNull(16) != null }) { "无法识别颜色 $this" }
    if (hex.length == 6) return "#$hex"
    val alpha = hex.takeLast(2).toInt(16)
    return "#" + (0..4 step 2).joinToString("") {
        val fg = hex.substring(it, it + 2).toInt(16)
        val bg = base.substring(it + 1, it + 3).toInt(16)
        ((fg * alpha + bg * (255 - alpha)) / 255).toString(16).padStart(2, '0')
    }
}

internal fun readTheme(path: Path): ThemeDraft {
    val file = path.toRealPath()
    val chain = mutableListOf<com.google.gson.JsonObject>()
    var next = file
    while (true) {
        require(chain.size < 8) { "主题引用层级过深或存在循环" }
        val json = jsonc(next)
        chain.add(json)
        val include = json.get("include")?.asString ?: break
        val relative = Path.of(include)
        require(!relative.isAbsolute && relative.root == null) { "仅支持相对路径引用" }
        val candidate = next.parent.resolve(relative).normalize()
        require(candidate.startsWith(file.parent)) { "引用需要位于主题目录内" }
        next = candidate.toRealPath()
        require(next.startsWith(file.parent)) { "引用超出主题目录" }
    }
    val colors = mutableMapOf<String, String>()
    val tokens = mutableMapOf<Int, String>()
    val scopes = listOf("keyword", "string", "comment", "constant.numeric")
    for (json in chain.asReversed()) {
        json.getAsJsonObject("colors")?.entrySet()?.forEach { (key, value) ->
            if (value.isJsonPrimitive) colors[key] = value.asString
        }
        json.getAsJsonArray("tokenColors")?.forEach { item ->
            val entry = item.asJsonObject
            val scope = entry.get("scope") ?: return@forEach
            val value = entry.getAsJsonObject("settings")?.get("foreground")?.asString ?: return@forEach
            val names = if (scope.isJsonArray) scope.asJsonArray.map { it.asString } else scope.asString.split(',')
            scopes.forEachIndexed { i, token ->
                if (names.any { it.trim() == token }) tokens[i] = value
                else if (names.any { it.trim().startsWith("$token.") }) tokens.putIfAbsent(i, value)
            }
        }
        json.getAsJsonObject("semanticTokenColors")?.entrySet()?.forEach { (key, value) ->
            val i = scopes.indexOf(if (key == "number") "constant.numeric" else key)
            if (i >= 0) (if (value.isJsonObject) value.asJsonObject.get("foreground") else value)
                ?.takeIf { it.isJsonPrimitive }?.let { tokens[i] = it.asString }
        }
    }
    require(colors.isNotEmpty() || tokens.isNotEmpty()) { "请选择 VS Code 配色主题 JSON 文件" }
    val background = colors["editor.background"]?.rgb()
    val dark = when (chain.firstNotNullOfOrNull { it.get("type")?.asString }) {
        "dark", "hc-black" -> true
        "light", "hc-light" -> false
        else -> background?.drop(1)?.chunked(2)?.sumOf { it.toInt(16) }?.let { it < 384 } ?: true
    }
    val result = themeDefaults(dark).toMutableList()
    result[0] = background ?: result[0]
    colors["editor.foreground"]?.let { result[1] = it.rgb(result[0]) }
    tokens.forEach { (index, value) -> result[2 + index] = value.rgb(result[0]) }
    val keys = listOf("editor.selectionBackground", "editor.lineHighlightBackground", "editorGutter.background",
        "editorLineNumber.foreground", "editorCursor.foreground", "editorIndentGuide.background1",
        "editorIndentGuide.activeBackground1", "editorStickyScroll.background", "editorBracketMatch.background",
        "editor.wordHighlightBackground", "editor.selectionHighlightBackground", "editor.wordHighlightStrongBackground")
    keys.forEachIndexed { i, key ->
        val fallback = when (i) { 2, 7 -> result[0]; 4 -> result[1]; else -> result[6 + i] }
        result[6 + i] = colors[key]?.rgb(result[0]) ?: fallback
    }
    return ThemeDraft(chain.first().get("name")?.asString ?: file.fileName.toString().substringBeforeLast('.'), dark, result)
}

internal fun themeDefaults(dark: Boolean) = if (dark)
    listOf("#1E2024", "#DADFE6", "#C497F5", "#9FCA8A", "#809388", "#EDAE73", "#304D6B", "#2B3037",
        "#24272C", "#98A9B8", "#EBF5FF", "#42444A", "#8D9299", "#292D33", "#244B46",
        "#2B4054", "#514429", "#503745")
else listOf("#FFFFFF", "#203241", "#7139A6", "#08704E", "#607D68", "#A74C00", "#BADDF8", "#F7FAFC",
    "#F4F7F9", "#71828E", "#07384B", "#DDDDDD", "#898989", "#F0F6F7", "#92DFCB",
    "#D2EAF8", "#FFE5A8", "#FFE0AE")

@Composable
internal fun ThemePreview(theme: ThemeDraft, draft: EditorSettings, dismiss: () -> Unit, apply: (EditorSettings) -> Unit) {
    val exit = remember { DialogExit() }
    val name = rememberTextFieldState(theme.name)
    val values = theme.colors
    val colors = values.map { Color(0xFF000000L or it.drop(1).toLong(16)) }
    val mode = if (theme.dark) "dark" else "light"
    val label = name.text.toString().trim()
    val id = "theme.$mode.$label"
    DesktopDialog("主题预览", 510.dp, 332.dp, exit, onDismiss = dismiss) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Field(name, Modifier.fillMaxWidth())
            Label(if (theme.dark) "深色 · VS Code 配色主题" else "浅色 · VS Code 配色主题")
            Column(Modifier.fillMaxWidth().background(colors[0]).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label("// 主题预览 · Hello", color = colors[4])
                Row(Modifier.fillMaxWidth().background(colors[7])) {
                    Label("2    ", color = colors[9])
                    Label("val ", color = colors[2])
                    Label("message", Modifier.background(colors[6]), colors[1])
                    Label(" = ", color = colors[1])
                    Label("\"Hello\" ", color = colors[3])
                    Label("+ 42", color = colors[5])
                }
                Label("println(message)", color = colors[1])
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                ButtonText("取消", onClick = exit::cancel)
                if (label.isNotEmpty() && label !in listOf("经典亮色", "经典暗色")) {
                    ButtonText(if (id in draft.extra) "替换已有主题并应用" else "保存并应用", primary = true) {
                        exit.finish { apply(draft.change(id, values.joinToString(",")).change(mode, label)
                            .change("mode", if (theme.dark) "深色" else "浅色")) }
                    }
                }
            }
        }
    }
}
