package com.helloluckyhuang.mytextediter.ui.components

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

internal val InkColor = Color(0xFF203441)
internal val Accent = Color(0xFF006955)
internal val Line = Color(0xFFD5DFE2)
internal val Paper = Color(0xFFF3F7F8)

@Composable
internal fun Label(value: String, modifier: Modifier = Modifier, color: Color = InkColor, bold: Boolean = false) {
    BasicText(value, modifier, style = TextStyle(color = color, fontSize = 13.sp,
        fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal),
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun ButtonText(value: String, active: Boolean = false, primary: Boolean = false, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val hover by source.collectIsHoveredAsState()
    val down by source.collectIsPressedAsState()
    val bg = when {
        primary -> if (hover || down) Color(0xFF005948) else Accent
        active || down -> Color(0xFFC8DEEC)
        hover -> Color(0xFFDFEAF3)
        else -> Color.Transparent
    }
    Box(Modifier.height(27.dp).background(bg).hoverable(source)
        .clickable(source, indication = null, onClick = onClick).padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center) {
        Label(value, color = if (primary) Color.White else InkColor)
    }
}

@Composable
internal fun Field(state: TextFieldState, modifier: Modifier = Modifier,
                   multi: Boolean = false, submit: (() -> Unit)? = null) {
    var focused by remember { mutableStateOf(false) }
    BasicTextField(state,
        modifier.background(Color.White).border(1.dp, if (focused) Accent else Line)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown && it.key == Key.Enter && state.composition == null && submit != null) {
                    submit(); true
                } else false
            }.padding(horizontal = 7.dp, vertical = 5.dp),
        textStyle = TextStyle(color = InkColor, fontSize = 14.sp), cursorBrush = SolidColor(Accent),
        lineLimits = if (multi) TextFieldLineLimits.MultiLine() else TextFieldLineLimits.SingleLine
    )
}
