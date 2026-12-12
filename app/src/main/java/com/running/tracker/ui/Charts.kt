package com.running.tracker.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/** A "nice" tick step (1, 2, 2.5, 5 × 10ⁿ) giving about [target] ticks over [range]. */
fun niceStep(range: Double, target: Int = 5): Double {
    if (range <= 0 || !range.isFinite()) return 1.0
    val raw = range / target
    val magnitude = 10.0.pow(floor(log10(raw)))
    val n = raw / magnitude
    val nice = when {
        n <= 1.0 -> 1.0
        n <= 2.0 -> 2.0
        n <= 2.5 -> 2.5
        n <= 5.0 -> 5.0
        else -> 10.0
    }
    return nice * magnitude
}

/** Tick step for values in seconds (pace axis): 5 s, 10 s, 15 s, 30 s, 1 min, 2 min, 5 min… */
fun timeStep(range: Double, target: Int = 5): Double {
    val raw = range / target
    return listOf(5.0, 10.0, 15.0, 30.0, 60.0, 120.0, 300.0, 600.0, 900.0, 1800.0, 3600.0)
        .firstOrNull { it >= raw } ?: 3600.0
}

/**
 * Line chart with labelled X and Y axes and a light grid.
 * [invertY] puts small values at the top (used for pace: faster is higher).
 */
@Composable
fun LineChart(
    xs: List<Double>,
    ys: List<Double>,
    xLabel: (Double) -> String,
    yLabel: (Double) -> String,
    xUnit: String,
    yUnit: String,
    modifier: Modifier = Modifier,
    height: Dp = 180.dp,
    yStep: (Double) -> Double = { niceStep(it) },
    invertY: Boolean = false,
    yMinOverride: Double? = null,
    yMaxOverride: Double? = null,
    minYRange: Double = 0.0,
    fill: Boolean = true,
) {
    if (xs.size < 2 || xs.size != ys.size) return
    val measurer = rememberTextMeasurer()
    val lineColor = MaterialTheme.colorScheme.primary
    val fillColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
    val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val axisColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
    val labelStyle = TextStyle(fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(height)) {
            // ---- Ranges and ticks ----
            val xMin = xs.first()
            val xMax = max(xs.last(), xMin + 1e-9)
            var yMin = yMinOverride ?: ys.min()
            var yMax = yMaxOverride ?: ys.max()
            if (yMax - yMin < minYRange) {
                val mid = (yMax + yMin) / 2
                yMin = mid - minYRange / 2
                yMax = mid + minYRange / 2
            }
            if (yMax - yMin < 1e-9) { yMin -= 1; yMax += 1 }
            val yS = yStep(yMax - yMin)
            yMin = floor(yMin / yS) * yS
            yMax = ceil(yMax / yS) * yS
            val xS = niceStep(xMax - xMin, 5)

            val yTicks = generateSequence(yMin) { it + yS }.takeWhile { it <= yMax + yS * 1e-6 }.toList()
            val xTicks = generateSequence(ceil(xMin / xS) * xS) { it + xS }.takeWhile { it <= xMax + xS * 1e-6 }.toList()

            // ---- Layout: room for labels on the left and bottom ----
            val yTexts = yTicks.map { measurer.measure(yLabel(it), labelStyle) }
            val leftPad = (yTexts.maxOfOrNull { it.size.width } ?: 0) + 6.dp.toPx()
            val xLabelHeight = measurer.measure("0", labelStyle).size.height
            val bottomPad = xLabelHeight + 6.dp.toPx()
            val topPad = 6.dp.toPx()
            val rightPad = 8.dp.toPx()
            val w = size.width - leftPad - rightPad
            val h = size.height - topPad - bottomPad
            if (w <= 0 || h <= 0) return@Canvas

            fun px(x: Double) = (leftPad + (x - xMin) / (xMax - xMin) * w).toFloat()
            fun py(y: Double): Float {
                val f = (y - yMin) / (yMax - yMin)
                return (topPad + (if (invertY) f else 1 - f) * h).toFloat()
            }

            // ---- Grid and Y labels ----
            yTicks.forEachIndexed { i, v ->
                val y = py(v)
                drawLine(gridColor, Offset(leftPad, y), Offset(leftPad + w, y), strokeWidth = 1f)
                val t = yTexts[i]
                drawText(t, topLeft = Offset(leftPad - t.size.width - 4.dp.toPx(), y - t.size.height / 2f))
            }
            // ---- Grid and X labels ----
            xTicks.forEach { v ->
                val x = px(v)
                drawLine(gridColor, Offset(x, topPad), Offset(x, topPad + h), strokeWidth = 1f)
                val t = measurer.measure(xLabel(v), labelStyle)
                val left = minOf(x - t.size.width / 2f, size.width - t.size.width.toFloat())
                drawText(t, topLeft = Offset(left, topPad + h + 4.dp.toPx()))
            }
            // ---- Axes ----
            drawLine(axisColor, Offset(leftPad, topPad), Offset(leftPad, topPad + h), strokeWidth = 1.5f)
            drawLine(axisColor, Offset(leftPad, topPad + h), Offset(leftPad + w, topPad + h), strokeWidth = 1.5f)

            // ---- Data ----
            val line = Path()
            xs.indices.forEach { i ->
                val x = px(xs[i])
                val y = py(ys[i].coerceIn(yMin, yMax))
                if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
            }
            if (fill) {
                val baseline = topPad + h
                val area = Path().apply {
                    addPath(line)
                    lineTo(px(xs.last()), baseline)
                    lineTo(px(xs.first()), baseline)
                    close()
                }
                drawPath(area, fillColor)
            }
            drawPath(line, lineColor, style = Stroke(width = 2.dp.toPx()))

            // ---- Units ----
            val yu = measurer.measure(yUnit, labelStyle)
            drawText(yu, topLeft = Offset(leftPad + 4.dp.toPx(), topPad))
            val xu = measurer.measure(xUnit, labelStyle)
            drawText(xu, topLeft = Offset(size.width - xu.size.width - rightPad, topPad + h - xu.size.height - 2.dp.toPx()))
        }
    }
}
