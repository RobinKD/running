package com.running.tracker.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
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
    /** Optional second line (same X values), drawn in another colour. */
    ys2: List<Double>? = null,
    /** Legend names for the lines, shown under the chart when there are two. */
    legend: List<String> = emptyList(),
) {
    if (xs.size < 2 || xs.size != ys.size) return
    val second = ys2?.takeIf { it.size == xs.size }
    val measurer = rememberTextMeasurer()
    val lineColor = MaterialTheme.colorScheme.primary
    val fillColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
    val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val axisColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
    val labelStyle = TextStyle(fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val secondColor = MaterialTheme.colorScheme.tertiary

    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(height)) {
            // ---- Ranges and ticks ----
            val xMin = xs.first()
            val xMax = max(xs.last(), xMin + 1e-9)
            var yMin = yMinOverride ?: minOf(ys.min(), second?.min() ?: Double.MAX_VALUE)
            var yMax = yMaxOverride ?: maxOf(ys.max(), second?.max() ?: -Double.MAX_VALUE)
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
            if (second != null) {
                val line2 = Path()
                xs.indices.forEach { i ->
                    val x = px(xs[i])
                    val y = py(second[i].coerceIn(yMin, yMax))
                    if (i == 0) line2.moveTo(x, y) else line2.lineTo(x, y)
                }
                drawPath(line2, secondColor, style = Stroke(width = 2.dp.toPx()))
            }

            // ---- Units ----
            val yu = measurer.measure(yUnit, labelStyle)
            drawText(yu, topLeft = Offset(leftPad + 4.dp.toPx(), topPad))
            val xu = measurer.measure(xUnit, labelStyle)
            drawText(xu, topLeft = Offset(size.width - xu.size.width - rightPad, topPad + h - xu.size.height - 2.dp.toPx()))
        }
        if (legend.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 4.dp)) {
                legend.forEachIndexed { i, name ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).background(if (i == 0) lineColor else secondColor, CircleShape))
                        Text(" $name", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

/**
 * Vertical bar chart with a labelled Y axis and light grid. [labels] go under the bars;
 * with many bars only every [labelEvery]-th label is shown. The last bar is highlighted.
 */
@Composable
fun BarChart(
    labels: List<String>,
    values: List<Double>,
    yLabel: (Double) -> String,
    yUnit: String,
    modifier: Modifier = Modifier,
    height: Dp = 180.dp,
    labelEvery: Int = 1,
) {
    if (values.isEmpty() || labels.size != values.size) return
    val measurer = rememberTextMeasurer()
    val barColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    val lastColor = MaterialTheme.colorScheme.primary
    val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val axisColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
    val labelStyle = TextStyle(fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

    Canvas(modifier.fillMaxWidth().height(height)) {
        val maxV = values.max().coerceAtLeast(1e-9)
        val step = niceStep(maxV, 4)
        val yMax = ceil(maxV / step) * step
        val ticks = generateSequence(0.0) { it + step }.takeWhile { it <= yMax + step * 1e-6 }.toList()
        val tickTexts = ticks.map { measurer.measure(yLabel(it), labelStyle) }
        val leftPad = (tickTexts.maxOfOrNull { it.size.width } ?: 0) + 6.dp.toPx()
        val labelH = measurer.measure("0", labelStyle).size.height
        val topPad = labelH + 4.dp.toPx()
        val bottomPad = labelH + 6.dp.toPx()
        val w = size.width - leftPad - 4.dp.toPx()
        val h = size.height - topPad - bottomPad
        if (w <= 0 || h <= 0) return@Canvas
        fun py(v: Double) = (topPad + (1 - v / yMax) * h).toFloat()

        ticks.forEachIndexed { i, v ->
            val y = py(v)
            drawLine(gridColor, Offset(leftPad, y), Offset(leftPad + w, y), strokeWidth = 1f)
            val t = tickTexts[i]
            drawText(t, topLeft = Offset(leftPad - t.size.width - 4.dp.toPx(), y - t.size.height / 2f))
        }
        val slot = w / values.size
        val barW = slot * 0.7f
        values.forEachIndexed { i, v ->
            val x = leftPad + slot * i + (slot - barW) / 2
            val top = py(v)
            drawRect(
                if (i == values.lastIndex) lastColor else barColor,
                topLeft = Offset(x, top),
                size = androidx.compose.ui.geometry.Size(barW, topPad + h - top),
            )
            if (i % labelEvery == 0 || i == values.lastIndex) {
                val t = measurer.measure(labels[i], labelStyle)
                val left = (x + barW / 2 - t.size.width / 2f).coerceAtLeast(0f)
                if (left + t.size.width <= size.width) drawText(t, topLeft = Offset(left, topPad + h + 4.dp.toPx()))
            }
        }
        drawLine(axisColor, Offset(leftPad, topPad), Offset(leftPad, topPad + h), strokeWidth = 1.5f)
        drawLine(axisColor, Offset(leftPad, topPad + h), Offset(leftPad + w, topPad + h), strokeWidth = 1.5f)
        val u = measurer.measure(yUnit, labelStyle)
        drawText(u, topLeft = Offset(0f, 0f))
    }
}
