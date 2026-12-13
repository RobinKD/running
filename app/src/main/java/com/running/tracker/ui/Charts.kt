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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs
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

/** Smallest visible part of a chart when zoomed in (2% of the X range). */
private const val MIN_ZOOM_SPAN = 0.02f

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

    // Zoom window on the X axis, as fractions of the full range; reset when the data changes.
    var viewStart by remember(xs) { mutableFloatStateOf(0f) }
    var viewEnd by remember(xs) { mutableFloatStateOf(1f) }
    var selected by remember(xs) { mutableStateOf<Int?>(null) }
    val plot = remember { FloatArray(2) } // left edge and width of the plot area, updated while drawing
    val xFullMin = xs.first()
    val xFullMax = max(xs.last(), xFullMin + 1e-9)
    val zoomed = viewStart > 0f || viewEnd < 1f
    val cursorColor = MaterialTheme.colorScheme.onSurface
    val bubbleColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.95f)
    val bubbleStyle = TextStyle(fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

    fun xAtPixel(pxX: Float): Double {
        val w = plot[1]
        val f = if (w > 0f) ((pxX - plot[0]) / w).coerceIn(0f, 1f) else 0f
        return xFullMin + (xFullMax - xFullMin) * (viewStart + (viewEnd - viewStart) * f)
    }

    Column(modifier) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(height)
                // Two fingers: zoom and pan. One finger, once zoomed: horizontal drag pans.
                // Vertical one-finger drags are left alone so the page still scrolls.
                .pointerInput(xs) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var panning = false
                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.count { it.pressed }
                            val w = plot[1]
                            if (w > 0f && pressed >= 2) {
                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                val centroid = event.calculateCentroid(useCurrent = true)
                                val span = viewEnd - viewStart
                                val newSpan = (span / zoom).coerceIn(MIN_ZOOM_SPAN, 1f)
                                val f = ((centroid.x - plot[0]) / w).coerceIn(0f, 1f)
                                val focus = viewStart + span * f
                                val start = (focus - f * newSpan - pan.x / w * newSpan).coerceIn(0f, 1f - newSpan)
                                viewStart = start
                                viewEnd = start + newSpan
                                event.changes.forEach { it.consume() }
                            } else if (w > 0f && pressed == 1 && viewEnd - viewStart < 1f) {
                                val pan = event.calculatePan()
                                if (!panning && abs(pan.x) > 2f && abs(pan.x) > abs(pan.y) * 1.5f) panning = true
                                if (panning) {
                                    val span = viewEnd - viewStart
                                    val start = (viewStart - pan.x / w * span).coerceIn(0f, 1f - span)
                                    viewStart = start
                                    viewEnd = start + span
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                .pointerInput(xs) {
                    detectTapGestures(
                        onTap = { o ->
                            val x = xAtPixel(o.x)
                            selected = xs.indices.minByOrNull { abs(xs[it] - x) }
                        },
                        onDoubleTap = {
                            viewStart = 0f
                            viewEnd = 1f
                            selected = null
                        },
                    )
                },
        ) {
            // ---- Ranges and ticks (visible window) ----
            val xMin = xFullMin + (xFullMax - xFullMin) * viewStart
            val xMax = max(xFullMin + (xFullMax - xFullMin) * viewEnd, xMin + 1e-9)
            val visible = xs.indices.filter { xs[it] in xMin..xMax }.ifEmpty { xs.indices.toList() }
            val zoomedNow = viewStart > 0f || viewEnd < 1f
            // When zoomed in, fit the vertical axis to what's on screen (unless fixed by the caller).
            fun lo(list: List<Double>) = if (zoomedNow) visible.minOf { list[it] } else list.min()
            fun hi(list: List<Double>) = if (zoomedNow) visible.maxOf { list[it] } else list.max()
            var yMin = (if (zoomedNow) null else yMinOverride) ?: minOf(lo(ys), second?.let { lo(it) } ?: Double.MAX_VALUE)
            var yMax = (if (zoomedNow) null else yMaxOverride) ?: maxOf(hi(ys), second?.let { hi(it) } ?: -Double.MAX_VALUE)
            if (zoomedNow && yMinOverride == 0.0) yMin = 0.0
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
            plot[0] = leftPad
            plot[1] = w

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

            // ---- Data (clipped to the plot area when zoomed) ----
            clipRect(left = leftPad, top = 0f, right = leftPad + w, bottom = topPad + h) {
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
            }

            // ---- Units ----
            val yu = measurer.measure(yUnit, labelStyle)
            drawText(yu, topLeft = Offset(leftPad + 4.dp.toPx(), topPad))
            val xu = measurer.measure(xUnit, labelStyle)
            drawText(xu, topLeft = Offset(size.width - xu.size.width - rightPad, topPad + h - xu.size.height - 2.dp.toPx()))

            // ---- Tapped point: cursor and values ----
            val sel = selected
            if (sel != null && sel in xs.indices) {
                val x = px(xs[sel])
                if (x in leftPad..(leftPad + w)) {
                    drawLine(cursorColor.copy(alpha = 0.5f), Offset(x, topPad), Offset(x, topPad + h), strokeWidth = 1.5f)
                    drawCircle(lineColor, radius = 4.dp.toPx(), center = Offset(x, py(ys[sel].coerceIn(yMin, yMax))))
                    if (second != null) {
                        drawCircle(secondColor, radius = 4.dp.toPx(), center = Offset(x, py(second[sel].coerceIn(yMin, yMax))))
                    }
                    val text = buildString {
                        append(xLabel(xs[sel]))
                        if (xUnit.isNotEmpty() && xUnit != "time") append(" ").append(xUnit)
                        append(" · ").append(yLabel(ys[sel]))
                        if (second != null) append(" / ").append(yLabel(second[sel]))
                        if (yUnit.isNotEmpty() && yUnit != "time") append(" ").append(yUnit)
                    }
                    val t = measurer.measure(text, bubbleStyle)
                    val pad = 4.dp.toPx()
                    val bw = t.size.width + 2 * pad
                    val bh = t.size.height + 2 * pad
                    val bx = (x - bw / 2).coerceIn(leftPad, size.width - bw)
                    drawRoundRect(bubbleColor, topLeft = Offset(bx, topPad), size = Size(bw, bh), cornerRadius = CornerRadius(pad, pad))
                    drawText(t, topLeft = Offset(bx + pad, topPad + pad))
                }
            }
        }
        Text(
            if (zoomed) "Zoomed in · drag to move · double-tap to reset" else "Pinch to zoom · tap for values",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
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
    /** Optional second series drawn as a bar next to each first bar (e.g. you vs a friend). */
    values2: List<Double>? = null,
    legend: List<String> = emptyList(),
) {
    if (values.isEmpty() || labels.size != values.size) return
    val second = values2?.takeIf { it.size == values.size }
    val secondColor = MaterialTheme.colorScheme.tertiary
    val measurer = rememberTextMeasurer()
    var selected by remember(values) { mutableStateOf<Int?>(null) }
    val slots = remember { FloatArray(2) } // left edge and slot width, updated while drawing
    val bubbleColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.95f)
    val bubbleStyle = TextStyle(fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val barColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    val lastColor = MaterialTheme.colorScheme.primary
    val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val axisColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
    val labelStyle = TextStyle(fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

    Column(modifier) {
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(height)
            .pointerInput(values) {
                detectTapGestures { o ->
                    val i = if (slots[1] > 0f) ((o.x - slots[0]) / slots[1]).toInt() else -1
                    selected = if (i in values.indices && i != selected) i else null
                }
            },
    ) {
        val maxV = maxOf(values.max(), second?.max() ?: 0.0).coerceAtLeast(1e-9)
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
        slots[0] = leftPad
        slots[1] = slot
        val barW = slot * 0.7f
        values.forEachIndexed { i, v ->
            val x = leftPad + slot * i + (slot - barW) / 2
            val top = py(v)
            val highlighted = i == selected || (selected == null && i == values.lastIndex)
            if (second == null) {
                drawRect(
                    if (highlighted) lastColor else barColor,
                    topLeft = Offset(x, top),
                    size = androidx.compose.ui.geometry.Size(barW, topPad + h - top),
                )
            } else {
                val half = barW / 2
                drawRect(
                    if (highlighted) lastColor else barColor,
                    topLeft = Offset(x, top),
                    size = androidx.compose.ui.geometry.Size(half, topPad + h - top),
                )
                val top2 = py(second[i])
                drawRect(
                    if (highlighted) secondColor else secondColor.copy(alpha = 0.55f),
                    topLeft = Offset(x + half, top2),
                    size = androidx.compose.ui.geometry.Size(half, topPad + h - top2),
                )
            }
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

        // Tapped bar: its label and value.
        val sel = selected
        if (sel != null) {
            val valueText = if (second != null) "${yLabel(values[sel])} / ${yLabel(second[sel])}" else yLabel(values[sel])
            val t = measurer.measure("${labels[sel]}: $valueText $yUnit".trim(), bubbleStyle)
            val pad = 4.dp.toPx()
            val bw = t.size.width + 2 * pad
            val bh = t.size.height + 2 * pad
            val cx = leftPad + slot * sel + slot / 2
            val bx = (cx - bw / 2).coerceIn(0f, size.width - bw)
            val by = (py(maxOf(values[sel], second?.get(sel) ?: 0.0)) - bh - 4.dp.toPx()).coerceAtLeast(0f)
            drawRoundRect(bubbleColor, topLeft = Offset(bx, by), size = Size(bw, bh), cornerRadius = CornerRadius(pad, pad))
            drawText(t, topLeft = Offset(bx + pad, by + pad))
        }
    }
    if (legend.isNotEmpty()) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 4.dp)) {
            legend.forEachIndexed { i, name ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(if (i == 0) lastColor else secondColor, CircleShape))
                    Text(" $name", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
    }
}
