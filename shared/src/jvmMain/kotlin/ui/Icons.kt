package com.helloluckyhuang.mytextediter.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.helloluckyhuang.mytextediter.ui.components.*
import org.jetbrains.skia.Data
import org.jetbrains.skia.svg.SVGDOM
import java.nio.file.Path

// The icon set and palette are finite. Skia parses each variant once on the UI thread.
private object Lucide {
    private val sources = mutableMapOf<String, String>()
    private val icons = mutableMapOf<Pair<String, Color>, SVGDOM>()
    fun get(name: String, tint: Color) = icons.getOrPut(name to tint) {
        val source = sources.getOrPut(name) {
            checkNotNull(javaClass.getResourceAsStream("/icons/lucide/$name.svg")).bufferedReader().use { it.readText() }
        }
        val rgb = (tint.toArgb() and 0xffffff).toString(16).padStart(6,'0')
        val svg = source.replace("currentColor", "#$rgb")
        Data.makeFromBytes(svg.toByteArray()).use { SVGDOM(it) }
    }
}

@Composable
internal fun Icon(name: String, tint: Color = Muted, modifier: Modifier = Modifier.size(16.dp)) {
    val svg = remember(name, tint) { Lucide.get(name, tint) }
    Canvas(modifier) {
        drawIntoCanvas {
            val canvas = it.skiaCanvas
            canvas.save()
            try {
                canvas.scale(size.width / 24f, size.height / 24f)
                svg.render(canvas)
            } finally { canvas.restore() }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun IconButton(name: String, label: String, active: Boolean = false, compact: Boolean = false,
                        onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val hover by source.collectIsHoveredAsState()
    val focused by source.collectIsFocusedAsState()
    val down by source.collectIsPressedAsState()
    val background = when {
        down -> Color(0xFFBDD4DF)
        active -> Selected
        hover || focused -> Color(0xFFE0E5EB)
        else -> Color.Transparent
    }
    TooltipArea(tooltip = {
        Box(Modifier.background(Color(0xFF323A46), RoundedCornerShape(4.dp)).padding(7.dp,4.dp)) {
            Label(label, color = Color.White)
        }
    }, delayMillis = 550) {
        Box(Modifier.size(if (compact) 20.dp else 26.dp).clip(RoundedCornerShape(4.dp))
            .background(background).semantics { contentDescription = label }
            .clickable(source, indication = null, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center) {
            Icon(name, if (active) Accent else if (hover || focused) InkColor else Muted,
                Modifier.size(if (compact) 14.dp else 16.dp))
        }
    }
}

@Composable
internal fun FileIcon(path: Path?, folder: Boolean = false, open: Boolean = false) {
    if (folder) {
        Icon(if (open) "folder-open" else "folder", if (open) Accent else Color(0xFF526E89))
        return
    }
    val ext = path?.fileName?.toString()?.substringAfterLast('.', "")?.lowercase()
    val icon = when (ext) {
        "kt","kts","py","java","ts","tsx","js","jsx","go","rs","cpp","c","h","cs","html","css","xml" -> "file-code"
        "json","jsonc" -> "file-json"
        "yaml","yml","toml","properties","ini" -> "file-cog"
        "sh","ps1","bat","cmd" -> "file-terminal"
        "png","jpg","jpeg","webp","svg","gif" -> "image"
        "zip","gz","tar","jar","7z" -> "file-archive"
        "md","txt","log","csv",null -> "file-text"
        "ttf","otf" -> "file-type"
        else -> "file"
    }
    val tint = when (ext) {
        "kt","kts" -> Color(0xFF8854C8)
        "py","ts","tsx","md" -> Color(0xFF3479B9)
        "java","html","xml" -> Color(0xFFCD663B)
        "js","jsx","json","yaml","yml" -> Color(0xFFB57C18)
        else -> Muted
    }
    Icon(icon, tint)
}

internal fun commandIcon(name: String): String? = when (name) {
    "新建标签", "新建文件…" -> "file-plus-2"
    "新建文件夹…" -> "folder-plus"
    "打开文件夹…", "打开其他文件夹…" -> "folder-open"
    "打开…" -> "file"
    "恢复上次工作区" -> "folder-clock"
    "保存", "另存为…" -> "save"
    "项目侧栏" -> "panel-left-open"
    "关闭标签", "关闭窗口", "关闭文件夹" -> "x"
    "固定标签", "取消固定" -> "pin"
    "重新打开关闭的标签" -> "history"
    "刷新" -> "refresh-cw"
    "快速打开文件…" -> "file-search"
    "查找…", "在文件中查找…" -> "search"
    "替换…", "在文件中替换…" -> "replace-all"
    "复制" -> "copy"
    "复制绝对路径", "复制相对路径", "复制文件名" -> "files"
    "剪切" -> "scissors"
    "粘贴" -> "clipboard-paste"
    "重命名…" -> "square-pen"
    "移到回收站…" -> "trash-2"
    "在终端中打开" -> "terminal"
    "在资源管理器中显示", "使用系统默认程序打开" -> "external-link"
    "设置…" -> "settings"
    "撤销" -> "undo-2"
    "重做" -> "redo-2"
    "恢复默认字号" -> "rotate-ccw"
    "折叠或展开作用域" -> "list-collapse"
    "向上移动" -> "arrow-up"
    "向下移动" -> "arrow-down"
    "查找上一处" -> "arrow-left"
    "查找下一处" -> "arrow-right"
    else -> null
}
