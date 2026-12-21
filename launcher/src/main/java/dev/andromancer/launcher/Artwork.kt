package dev.andromancer.launcher

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

internal val Mint = Color(0xFFC3F8AB)
internal val Ink = Color(0xFF10161B)
internal val White = Color(0xFFF1F6F5)
internal val Soft = Color(0xFFB2C2C7)
internal val Panel = Color(0xFF202C32)
internal val Hairline = Color.White.copy(alpha = .12f)

internal enum class Symbol(val outline: String) {
    More("M5 12H5.6M11.7 12H12.3M18.4 12H19"),
    Delete("M4 6H20M9 6V3H15V6M6 6L7 21H17L18 6M10 10V17M14 10V17"),
    Linked("M3 3H11V9H3ZM7 9V18H13M13 15H21V21H13Z"),
    Totals("M5 19V12M12 19V5M19 19V9"),
    Arrow("M5 12H19M12 5L19 12L12 19"),
    Search("M16 16L21 21M18 10.5A7.5 7.5 0 1 1 3 10.5A7.5 7.5 0 1 1 18 10.5Z"),
    Close("M6 6L18 18M6 18L18 6"),
    Down("M6 9L12 15L18 9"),
    Grid("M4 4H10V10H4ZM14 4H20V10H14ZM4 14H10V20H4ZM14 14H20V20H14Z"),
    List("M4 6H5M4 12H5M4 18H5M9 6H20M9 12H20M9 18H20"),
    Phone("M4 3H8L10 8L7.5 10.5Q9.4 14.6 13.5 16.5L16 14L21 16V20Q21 22 17 21Q5 18 3 7Q2 3 4 3Z"),
    Home("M3 10L12 3L21 10V20H15V14H9V20H3Z"),
    Settings("M3 7H8M12 7H21M3 17H13M17 17H21M12 7A2.5 2.5 0 1 1 7 7A2.5 2.5 0 1 1 12 7ZM18 17A2.5 2.5 0 1 1 13 17A2.5 2.5 0 1 1 18 17Z"),
}

@Composable
internal fun Glyph(icon: Symbol, color: Color = White, diameter: Int = 22) {
    val path = remember(icon) { PathParser().parsePathString(icon.outline).toPath() }
    Canvas(Modifier.size(diameter.dp)) {
        scale(size.width / 24f, pivot = Offset.Zero) {
            drawPath(path, color, style = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** Static orbital artwork. Its clock is a separate view so ticks never redraw the scene. */
@Composable
internal fun Orbit(modifier: Modifier) {
    Canvas(modifier) {
        val c = center
        val r = size.minDimension * .36f
        drawCircle(Brush.radialGradient(listOf(Mint.copy(.13f), Color.Transparent), c, r * 1.72f), r * 1.72f)
        rotate(-26f) {
            drawCircle(Brush.linearGradient(listOf(Color(0xff43867f), Color(0xff15232c)), c - Offset(r,r), c + Offset(r,r)), r)
            val wire = Color(0xffa9ecd8)
            val fine = Stroke(.65.dp.toPx())
            fun oval(w: Float, h: Float, y: Float, alpha: Float) {
                drawOval(wire.copy(alpha), Offset(c.x - w, c.y + y - h), Size(2*w, 2*h), style = fine)
            }
            for (i in 1..4) oval(r * i / 5, r, 0f, .37f)
            for (i in -5..5) {
                val y = r * i / 6
                val w = kotlin.math.sqrt(r*r-y*y)
                drawLine(wire.copy(.44f), Offset(c.x-w, c.y+y), Offset(c.x+w, c.y+y), .6.dp.toPx())
            }
            drawCircle(wire.copy(.78f), r, style = fine)
            val ring = Size(r*3.36f, r*.76f)
            val start = c - Offset(ring.width/2, ring.height/2)
            drawArc(Mint, -56f, 292f, false, start, ring, style = Stroke(1.1.dp.toPx()))
            drawCircle(Mint, 3.6.dp.toPx(), c + Offset(r*1.68f, 0f))
            drawCircle(Mint, 2.dp.toPx(), c + Offset(-r*1.48f, -r*.81f))
            drawCircle(White, 1.2.dp.toPx(), c + Offset(-r*1.32f, -r*1.23f))
            drawCircle(White.copy(.76f), 1.5.dp.toPx(), c + Offset(r*1.2f, r*1.17f))
        }
    }
}
