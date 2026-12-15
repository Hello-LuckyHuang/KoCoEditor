package com.helloluckyhuang.mytextediter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.text.TextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class Action(val label: String) {
    New("新建"), Open("打开"), Save("保存"), SaveAs("另存为"), Find("查找"),
    Smaller("缩小"), Larger("放大"), Settings("设置")
}

private val ink = Color(0xFF283C4A)
private val green = Color(0xFF006955)

@Composable
fun EditorToolbar(busy: Boolean, onPaint: (() -> Unit)?, onAction: (Action) -> Unit) {
    Row(Modifier.fillMaxSize().drawWithContent {
        drawContent()
        onPaint?.invoke()
    }.background(Color(0xFFF3F7F8)).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        @Composable
        fun tool(action: Action, primary: Boolean = false) {
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val pressed by interaction.collectIsPressedAsState()
            val color = if (busy) Color.Gray else if (primary) green else ink
            val fill = when {
                pressed -> Color(0xFFCADCEB)
                hovered && !busy -> Color(0xFFDFEAF3)
                else -> Color.Transparent
            }
            Row(Modifier.height(28.dp).background(fill).hoverable(interaction)
                .clickable(interactionSource = interaction, indication = null, enabled = !busy) { onAction(action) }
                .semantics { contentDescription = action.label }.padding(horizontal = 9.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(16.dp)) {
                    val s = size.width / 16
                    fun line(x: Int, y: Int, a: Int, b: Int) =
                        drawLine(color, Offset(x*s,y*s), Offset(a*s,b*s), 1.5f*s, StrokeCap.Round)
                    when (action) {
                        Action.Settings -> {
                            line(1,4,3,4); line(8,4,15,4)
                            line(1,12,8,12); line(13,12,15,12)
                            drawCircle(color, 2.4f*s, Offset(5.5f*s,4*s), style = Stroke(1.5f*s))
                            drawCircle(color, 2.4f*s, Offset(10.5f*s,12*s), style = Stroke(1.5f*s))
                        }
                        Action.Find -> {
                            drawCircle(color, 5*s, Offset(6.5f*s,6.5f*s), style = Stroke(1.5f*s))
                            line(10,10,14,14)
                        }
                        Action.New, Action.Larger, Action.Smaller -> {
                            line(3,8,13,8)
                            if (action != Action.Smaller) line(8,3,8,13)
                        }
                        Action.Open -> {
                            line(1,13,1,3); line(1,3,6,3); line(6,3,8,5); line(8,5,13,5)
                            line(1,13,4,7); line(4,7,15,7); line(15,7,12,13); line(12,13,1,13)
                        }
                        Action.Save, Action.SaveAs -> {
                            line(2,2,11,2); line(11,2,14,5); line(14,5,14,14)
                            line(14,14,2,14); line(2,14,2,2); line(6,5,10,5)
                            line(5,13,5,9); line(5,9,11,9); line(11,9,11,13)
                        }
                    }
                }
                if (action != Action.Smaller && action != Action.Larger) {
                    Spacer(Modifier.width(6.dp))
                    BasicText(action.label, style = TextStyle(color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium))
                }
            }
        }
        tool(Action.New)
        tool(Action.Open)
        tool(Action.Save, true)
        tool(Action.SaveAs)
        Box(Modifier.padding(horizontal = 6.dp).width(1.dp).height(18.dp).background(Color(0xFFCEDBDC)))
        tool(Action.Find)
        Spacer(Modifier.weight(1f))
        tool(Action.Settings)
    }
}
