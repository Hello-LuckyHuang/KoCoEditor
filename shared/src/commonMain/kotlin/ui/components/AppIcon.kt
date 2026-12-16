package com.helloluckyhuang.mytextediter.ui.components

import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter

internal class AppIcon(private val tint: Color) : Painter() {
    override val intrinsicSize = Size(32f, 32f)
    override fun DrawScope.onDraw() {
        val s = size.minDimension / 32f
        drawRoundRect(tint, cornerRadius = CornerRadius(6 * s))
        repeat(4) {
            drawRect(Color.White, Offset(7*s, (7 + 5*it)*s), Size((if (it == 3) 11 else 18)*s, 2*s))
        }
    }
}
