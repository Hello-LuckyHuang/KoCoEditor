package com.helloluckyhuang.mytextediter.ui.settings

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.helloluckyhuang.mytextediter.ui.Icon
import com.helloluckyhuang.mytextediter.ui.Muted
import com.helloluckyhuang.mytextediter.ui.components.*
import com.helloluckyhuang.mytextediter.ui.uiText

internal val SettingWidth = 184.dp
internal val SettingFieldSize = Modifier.width(SettingWidth).height(30.dp)
private val borderColor get() = tone(Color(0xFFBBC2CB), 0xFF565B64)

@Composable
internal fun SettingText(
    text: String, modifier: Modifier = Modifier, color: Color = InkColor,
    small: Boolean = false, bold: Boolean = false, active: Boolean = false
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val style = LocalUiStyle.current
    val scroll = if (hovered || active) Modifier.basicMarquee(iterations = Int.MAX_VALUE,
        initialDelayMillis = 350, velocity = 38.dp) else Modifier
    BasicText(text, modifier.hoverable(interaction).then(scroll), maxLines = 1, softWrap = false,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        style = style.copy(color = color, fontSize = if (small) (style.fontSize.value - 2).sp else style.fontSize,
            fontWeight = if (bold) FontWeight.SemiBold else style.fontWeight))
}

@Composable
internal fun SettingButton(label: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val focused by source.collectIsFocusedAsState()
    val pressed by source.collectIsPressedAsState()
    Box(SettingFieldSize.fieldSurface(focused, hovered, pressed)
        .clickable(source, indication = null, role = Role.Button, onClick = onClick)
        .padding(horizontal = 7.dp), contentAlignment = Alignment.CenterStart) {
        SettingText(label, active = hovered || focused)
    }
}

@Composable
internal fun SettingRow(
    title: String, hint: String, modifier: Modifier = Modifier,
    control: @Composable () -> Unit
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 30.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            SettingText(title, Modifier.weight(1f))
            control()
        }
        if (hint.isNotBlank()) SettingText(hint, Modifier.fillMaxWidth().padding(top = 2.dp), Muted, small = true)
    }
}

@Composable
internal fun Check(label: String, description: String, checked: Boolean, change: (Boolean) -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    SettingRow(label, description, Modifier.choiceSurface(interaction)
        .toggleable(checked, interaction, indication = null, role = Role.Checkbox, onValueChange = change)) {
        Canvas(Modifier.size(16.dp).controlSurface(if (checked) Accent else Surface,
            CompactShape, if (checked) Accent else borderColor)) {
            if (checked) {
                val u = size.width / 15
                drawLine(Color.White, Offset(3*u, 7*u), Offset(6*u, 10*u), 1.8f*u)
                drawLine(Color.White, Offset(6*u, 10*u), Offset(12*u, 4*u), 1.8f*u)
            }
        }
    }
}

private object BelowField : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
        layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        val y = if (anchorBounds.bottom <= maxY) anchorBounds.bottom else anchorBounds.top - popupContentSize.height
        return IntOffset(anchorBounds.left.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            y.coerceIn(0, maxY))
    }
}

@Composable
internal fun SettingDropdown(value: String, values: List<String>,
    input: androidx.compose.foundation.text.input.TextFieldState? = null, change: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hover by interaction.collectIsHoveredAsState()
    val focus by interaction.collectIsFocusedAsState()
    val border = when {
        open || focus -> Accent
        hover -> Muted
        else -> borderColor
    }
    Box {
        if (input != null) {
            Row(SettingFieldSize, verticalAlignment = Alignment.CenterVertically) {
                Field(input, Modifier.weight(1f).fillMaxHeight())
                com.helloluckyhuang.mytextediter.ui.IconButton("chevron-down", "选择预设", active = open) { open = true }
            }
        } else Row(SettingFieldSize
            .controlSurface(tone(Color.White, 0xFF303238), outline = border)
            .clickable(interaction, indication = null, role = Role.DropdownList) { open = true }
            .padding(horizontal = 9.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingText(uiText(value), Modifier.weight(1f), active = hover || focus)
            Icon("chevron-right", if (open) Accent else Muted, Modifier.size(14.dp).rotate(if (open) -90f else 90f))
        }
        if (!open) return@Box
        var index by remember { mutableIntStateOf(values.indexOf(value).coerceAtLeast(0)) }
        val list = rememberLazyListState()
        fun choose(i: Int) {
            open = false
            change(values[i])
        }
        Popup(popupPositionProvider = BelowField, onDismissRequest = { open = false },
            properties = PopupProperties(focusable = true), onPreviewKeyEvent = {
                if (it.type != KeyEventType.KeyDown) false else when (it.key) {
                    Key.Escape -> { open = false; true }
                    Key.Enter -> { choose(index); true }
                    Key.DirectionDown -> { index = (index + 1) % values.size; true }
                    Key.DirectionUp -> { index = (index + values.lastIndex) % values.size; true }
                    else -> false
                }
            }) {
            Box(Modifier.width(SettingWidth).heightIn(max = 232.dp)
                .controlSurface(Surface, outline = borderColor).padding(4.dp)) {
                LazyColumn(Modifier.fillMaxWidth().padding(end = 8.dp), state = list) {
                    itemsIndexed(values) { i, item ->
                        val source = remember { MutableInteractionSource() }
                        val hovered by source.collectIsHoveredAsState()
                        Row(Modifier.fillMaxWidth().height(28.dp).choiceSurface(source, index == i)
                            .clickable(source, indication = null) { choose(i) }.padding(horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            SettingText(uiText(item), Modifier.weight(1f), active = hovered || index == i)
                            if (item == value) Label("✓", Modifier.padding(start = 4.dp), Accent)
                        }
                    }
                }
                VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.matchParentSize().wrapContentWidth(Alignment.End))
            }
            LaunchedEffect(index) {
                if (list.layoutInfo.visibleItemsInfo.none { it.index == index && it.offset >= 0 &&
                        it.offset + it.size <= list.layoutInfo.viewportEndOffset }) list.scrollToItem(index)
            }
        }
    }
}
