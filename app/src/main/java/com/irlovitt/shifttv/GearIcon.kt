package com.irlovitt.shifttv

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** A solid settings gear drawn by Shift, so it looks the same whatever font the TV has. */
@Composable
fun GearIcon(size: Dp = 22.dp, color: Color = Color.White) {
    Canvas(Modifier.size(size)) {
        val c = Offset(this.size.width / 2, this.size.height / 2)
        val outer = this.size.minDimension * 0.50f
        val body = this.size.minDimension * 0.37f
        val hole = this.size.minDimension * 0.15f
        val teeth = 8
        val step = 2 * PI / teeth
        fun pt(r: Float, a: Double) = Offset(c.x + r * cos(a).toFloat(), c.y + r * sin(a).toFloat())
        val path = Path().apply {
            fillType = PathFillType.EvenOdd
            for (i in 0 until teeth) {
                val mid = i * step - PI / 2
                val p0 = pt(body, mid - step * 0.30)
                val p1 = pt(outer, mid - step * 0.18)
                val p2 = pt(outer, mid + step * 0.18)
                val p3 = pt(body, mid + step * 0.30)
                if (i == 0) moveTo(p0.x, p0.y) else lineTo(p0.x, p0.y)
                lineTo(p1.x, p1.y); lineTo(p2.x, p2.y); lineTo(p3.x, p3.y)
                val next = pt(body, mid + step * 0.70)
                lineTo(next.x, next.y)
            }
            close()
            addOval(Rect(c, hole))
        }
        drawPath(path, color)
    }
}
