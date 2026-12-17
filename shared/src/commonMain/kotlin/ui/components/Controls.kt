package com.helloluckyhuang.mytextediter.ui.components

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

internal object Palette {
    var dark by mutableStateOf(false)
    var editor by mutableStateOf(emptyList<Int>())
}
internal fun tone(light: Color, dark: Long) = if (Palette.dark) Color(dark) else light
internal val Surface get() = tone(Color.White, 0xFF222429)
internal val EditorSurface get() = Palette.editor.firstOrNull()?.let { Color(it) } ?: Surface
internal val InkColor get() = tone(Color(0xFF203441), 0xFFDADFE6)
internal val Accent get() = tone(Color(0xFF006955), 0xFF59BFAF)
internal val Line get() = tone(Color(0xFFD5DFE2), 0xFF414650)
internal val Paper get() = tone(Color(0xFFF3F7F8), 0xFF282C32)

internal val CompactShape = RoundedCornerShape(4.dp)
internal val ControlShape = RoundedCornerShape(5.dp)
internal val PanelShape = RoundedCornerShape(7.dp)

internal fun Modifier.controlSurface(fill: Color, shape: Shape = ControlShape, outline: Color? = null): Modifier {
    val surface = clip(shape).background(fill)
    return if (outline == null) surface else surface.border(1.dp, outline, shape)
}

@Composable
internal fun Modifier.choiceSurface(
    source: MutableInteractionSource,
    selected: Boolean = false,
    selectedColor: Color = tone(Color(0xFFDCEEF9), 0xFF354D62),
    rest: Color = Color.Transparent,
): Modifier {
    val hover by source.collectIsHoveredAsState()
    val focus by source.collectIsFocusedAsState()
    val pressed by source.collectIsPressedAsState()
    val fill = when {
        pressed -> tone(Color(0xFFC8DEEC), 0xFF354D62)
        selected && (hover || focus) -> tone(Color(0xFFD0E5F2), 0xFF354D62)
        selected -> selectedColor
        hover || focus -> tone(Color(0xFFE4EBEF), 0xFF354D62)
        else -> rest
    }
    return controlSurface(fill, CompactShape)
}

internal val LocalUiStyle = androidx.compose.runtime.staticCompositionLocalOf {
    TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Normal)
}

@Composable
internal fun Label(value: String, modifier: Modifier = Modifier, color: Color = InkColor, bold: Boolean = false) {
    BasicText(value, modifier, style = LocalUiStyle.current.copy(color = color,
        fontWeight = if (bold) FontWeight.SemiBold else LocalUiStyle.current.fontWeight),
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun ButtonText(value: String, active: Boolean = false, primary: Boolean = false, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val hover by source.collectIsHoveredAsState()
    val focused by source.collectIsFocusedAsState()
    val down by source.collectIsPressedAsState()
    val bg = when {
        primary -> if (hover || focused || down) Color(0xFF005948) else Color(0xFF006955)
        active || down -> tone(Color(0xFFC8DEEC), 0xFF354D62)
        hover || focused -> tone(Color(0xFFDFEAF3), 0xFF354D62)
        else -> Color.Transparent
    }
    Box(Modifier.height(27.dp).controlSurface(bg)
        .clickable(source, indication = null, onClick = onClick).padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center) {
        Label(value, color = if (primary) Color.White else InkColor)
    }
}

internal fun Modifier.fieldSurface(focused: Boolean, hovered: Boolean, pressed: Boolean = false) =
    controlSurface(if (pressed) Paper else Surface, outline = when {
        focused || pressed -> Accent
        hovered -> Accent.copy(alpha = 0.55f)
        else -> Line
    })

@Composable
internal fun Field(state: TextFieldState, modifier: Modifier = Modifier,
                   multi: Boolean = false, submit: (() -> Unit)? = null) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    BasicTextField(state,
        modifier.fieldSurface(focused, hovered)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown && it.key == Key.Enter && state.composition == null && submit != null) {
                    submit(); true
                } else false
            }.padding(horizontal = 7.dp, vertical = 5.dp),
        textStyle = LocalUiStyle.current.copy(color = InkColor), cursorBrush = SolidColor(Accent),
        lineLimits = if (multi) TextFieldLineLimits.MultiLine() else TextFieldLineLimits.SingleLine
    )
}
