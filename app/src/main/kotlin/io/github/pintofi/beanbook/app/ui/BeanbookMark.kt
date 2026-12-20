package io.github.pintofi.beanbook.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The app's mark -- the finished 512 tile from docs/icon.md: a warm cardboard-brown rounded
 * square with two brackets facing across a pair of equal rules, in cream and warm orange.
 *
 * Personal branch: kept to the launcher icon's own fixed palette (`ic_launcher_background.xml`
 * and `ic_launcher_foreground.xml`) rather than MaterialTheme colours, so the About page, the
 * welcome page and the home-screen icon all show the same brand tile. The geometry is unchanged
 * Balanced Columns, drawn in code so it stays sharp at any size.
 *
 * Decorative: wherever it appears, the app's name is written beside it.
 */
@Composable
fun BeanbookMark(modifier: Modifier = Modifier, size: Dp = 72.dp) {
    Canvas(modifier.size(size).clearAndSetSemantics { }) {
        val unit = this.size.minDimension / SOURCE
        drawRoundRect(
            color = BRAND_BACKGROUND,
            cornerRadius = CornerRadius(CORNER_RADIUS * unit, CORNER_RADIUS * unit),
        )
        markStrokes(BRAND_INK, BRAND_ACCENT, unit)
    }
}

/** The source viewport is the finished 512 tile, so these are the icon paths' own coordinates. */
private fun DrawScope.markStrokes(ink: Color, second: Color, unit: Float) {
    fun x(p: Float) = p * unit
    fun stroke(width: Float) = Stroke(width = width * unit, cap = StrokeCap.Round)

    fun bracket(outer: Float, inner: Float, corner: Float): Path = Path().apply {
        moveTo(x(inner), x(TOP))
        lineTo(x(corner), x(TOP))
        quadraticTo(x(outer), x(TOP), x(outer), x(TOP + CURVE))
        lineTo(x(outer), x(BOTTOM - CURVE))
        quadraticTo(x(outer), x(BOTTOM), x(corner), x(BOTTOM))
        lineTo(x(inner), x(BOTTOM))
    }

    drawPath(bracket(outer = 126f, inner = 211f, corner = 148f), ink, style = stroke(BRACKET_WIDTH))
    drawPath(bracket(outer = 386f, inner = 301f, corner = 364f), second, style = stroke(BRACKET_WIDTH))
    drawLine(ink, offset(x(213f), x(235f)), offset(x(299f), x(235f)), RULE_WIDTH * unit, StrokeCap.Round)
    drawLine(second, offset(x(213f), x(285f)), offset(x(299f), x(285f)), RULE_WIDTH * unit, StrokeCap.Round)
}

private fun offset(x: Float, y: Float) = androidx.compose.ui.geometry.Offset(x, y)

private const val SOURCE = 512f
private const val CORNER_RADIUS = 112f
private const val TOP = 150f
private const val BOTTOM = 362f
private const val CURVE = 22f
private const val BRACKET_WIDTH = 27f
private const val RULE_WIDTH = 22f

private val BRAND_BACKGROUND = Color(0xFF6B4A2F)
private val BRAND_INK = Color(0xFFFFF3E0)
private val BRAND_ACCENT = Color(0xFFF3C17C)
