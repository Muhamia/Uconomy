package com.uconomy.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uconomy.data.model.Point

private data class PieSlice(val label: String, val value: Double, val color: Color)

/** 图表卡片底部的放大提示，灰字小号，避免抢走图表本身的注意力。 */
@Composable
private fun ExpandHint() {
    Text(
        text = "点击放大查看",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        modifier = Modifier.padding(top = 2.dp),
    )
}

/**
 * 分类饼图（圆环）：取金额前 5 的分类，其余合并为「其他」，最多 6 项图例。
 *
 * 数据来自 `LedgerRepository.categoryAmount`，已按金额降序；空数据时画灰色圆环。
 * 传入 [onClick] 后整张卡片可点击（用于放大弹窗），并在底部显示「点击放大查看」。
 * 弹窗内复用本组件时传 [reserveCloseSpace] = true，给右上角悬浮关闭按钮留出空间。
 */
@Composable
fun CategoryPieChart(
    data: Map<String, Double>,
    modifier: Modifier = Modifier,
    trailingText: String? = null,
    onClick: (() -> Unit)? = null,
    reserveCloseSpace: Boolean = false,
    containerColor: Color? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val palette = listOf(
        scheme.primary,
        scheme.tertiary,
        scheme.secondary,
        scheme.error,
        scheme.primary.copy(alpha = 0.55f),
        scheme.tertiary.copy(alpha = 0.55f),
    )
    val slices = buildList {
        data.entries.take(5).forEachIndexed { index, entry ->
            add(PieSlice(entry.key, entry.value, palette[index % palette.size]))
        }
        val rest = data.entries.drop(5).sumOf { it.value }
        if (rest > 0.0) add(PieSlice("其他", rest, palette[5 % palette.size]))
    }
    val total = data.values.sum()
    val cardModifier = if (onClick != null) {
        // 先裁剪成卡片圆角再接收点击，涟漪不会溢出到圆角外。
        modifier.clip(CardDefaults.shape).clickable(onClick = onClick)
    } else {
        modifier
    }

    Card(
        modifier = cardModifier,
        colors = CardDefaults.cardColors(
            containerColor = containerColor ?: scheme.surfaceVariant.copy(alpha = 0.4f),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
        ) {
            Row(
                modifier = Modifier.padding(end = if (reserveCloseSpace) 32.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "本月支出分类",
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant,
                )
                if (trailingText != null) {
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = trailingText,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.size(4.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .weight(0.45f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(6.dp),
                    ) {
                        // 取可用区域的最短边作为直径，并在剩余空间居中，保证圆环始终是正圆
                        // （卡片宽高比不固定，直接按 width/height 画弧会得到椭圆）
                        val diameter = size.minDimension
                        val strokeWidth = diameter * 0.22f
                        val arcSize = Size(
                            width = (diameter - strokeWidth).coerceAtLeast(0f),
                            height = (diameter - strokeWidth).coerceAtLeast(0f),
                        )
                        val topLeft = Offset(
                            x = (size.width - arcSize.width) / 2f,
                            y = (size.height - arcSize.height) / 2f,
                        )
                        if (slices.isEmpty() || total <= 0.0) {
                            drawArc(
                                color = scheme.surfaceVariant,
                                startAngle = 0f,
                                sweepAngle = 360f,
                                useCenter = false,
                                topLeft = topLeft,
                                size = arcSize,
                                style = Stroke(width = strokeWidth),
                            )
                        } else {
                            var startAngle = -90f
                            val gap = if (slices.size > 1) 1.5f else 0f
                            slices.forEach { slice ->
                                val sweep = (slice.value / total * 360.0).toFloat()
                                drawArc(
                                    color = slice.color,
                                    startAngle = startAngle + gap / 2f,
                                    sweepAngle = (sweep - gap).coerceAtLeast(0.5f),
                                    useCenter = false,
                                    topLeft = topLeft,
                                    size = arcSize,
                                    style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
                                )
                                startAngle += sweep
                            }
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "合计",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                        Text(
                            text = formatAmount(total),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                if (slices.isEmpty()) {
                    Text(
                        text = "本月还没有支出",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.weight(0.55f),
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .weight(0.55f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                    ) {
                        slices.forEach { slice ->
                            PieLegendRow(
                                slice = slice,
                                fraction = if (total > 0.0) slice.value / total else 0.0,
                            )
                        }
                    }
                }
            }
            if (onClick != null) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                        ExpandHint()
                    }
                }
            }
        }
    }
}

@Composable
private fun PieLegendRow(slice: PieSlice, fraction: Double) {
    val scheme = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(slice.color),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = slice.label,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = String.format(java.util.Locale.CHINA, "%.0f%%", fraction * 100),
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant,
        )
    }
}

/**
 * 近 7 天趋势折线图，只画当前方向（收入/支出）的绝对值。
 *
 * 后端 `trend` 已补齐空桶并按时间升序，所以点之间等距即可。
 * 每个非零数据点都会标注金额：先尝试放在点上方，与已放标签重叠时放点下方，
 * 上下都放不下就省略该标签，保证窄卡片里不会叠字。
 * 传入 [onClick] 后整张卡片可点击（用于放大弹窗），并在底部显示「点击放大查看」。
 */
@OptIn(ExperimentalTextApi::class)
@Composable
fun TrendLineChart(
    points: List<Point>,
    isIncome: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    reserveCloseSpace: Boolean = false,
    pointLabelFontSize: TextUnit = 8.sp,
    containerColor: Color? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val lineColor = if (isIncome) scheme.primary else scheme.error
    val values = points.map { if (isIncome) it.income else it.expense }
    val maxValue = values.maxOrNull() ?: 0.0
    val labelColor = scheme.onSurfaceVariant
    val textMeasurer = rememberTextMeasurer()
    val direction = if (isIncome) "收入" else "支出"
    val cardModifier = if (onClick != null) {
        modifier.clip(CardDefaults.shape).clickable(onClick = onClick)
    } else {
        modifier
    }

    Card(
        modifier = cardModifier,
        colors = CardDefaults.cardColors(
            containerColor = containerColor ?: scheme.surfaceVariant.copy(alpha = 0.4f),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
        ) {
            Row(
                modifier = Modifier.padding(end = if (reserveCloseSpace) 32.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "近 7 天${direction}趋势",
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = formatAmount(values.sum()),
                    style = MaterialTheme.typography.labelMedium,
                    color = lineColor,
                )
            }
            Spacer(Modifier.size(4.dp))
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(top = 4.dp),
            ) {
                val bottom = size.height - 4.dp.toPx()
                drawLine(
                    color = scheme.surfaceVariant,
                    start = Offset(0f, bottom),
                    end = Offset(size.width, bottom),
                    strokeWidth = 1.dp.toPx(),
                )
                if (values.isEmpty() || maxValue <= 0.0) return@Canvas

                val topPadding = 14.dp.toPx()
                val chartHeight = (bottom - topPadding).coerceAtLeast(1f)
                val step = if (values.size > 1) size.width / (values.size - 1) else 0f
                val ys = values.map { value ->
                    bottom - (value / maxValue * chartHeight).toFloat()
                }

                val path = Path()
                ys.forEachIndexed { index, y ->
                    val x = index * step
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(
                    path = path,
                    color = lineColor,
                    style = Stroke(
                        width = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
                ys.forEachIndexed { index, y ->
                    drawCircle(color = lineColor, radius = 2.5.dp.toPx(), center = Offset(index * step, y))
                }

                // 点位金额标签：每个非零点都尝试标注，用已占矩形做碰撞检测，避免窄图叠字。
                val occupied = mutableListOf<Rect>()
                values.forEachIndexed { index, value ->
                    if (value <= 0.0) return@forEachIndexed
                    val layout = textMeasurer.measure(
                        text = AnnotatedString(formatPointValue(value)),
                        style = TextStyle(fontSize = pointLabelFontSize, color = labelColor),
                    )
                    val labelWidth = layout.size.width.toFloat()
                    val labelHeight = layout.size.height.toFloat()
                    val x = (index * step - labelWidth / 2f)
                        .coerceIn(0f, (size.width - labelWidth).coerceAtLeast(0f))
                    val candidates = listOf(
                        ys[index] - labelHeight - 2f, // 优先放点上方
                        ys[index] + 5f, // 上方放不下时放点下方
                    )
                    for (top in candidates) {
                        if (top < 0f || top + labelHeight > size.height) continue
                        val rect = Rect(x, top, x + labelWidth, top + labelHeight)
                        if (occupied.none { it.overlaps(rect) }) {
                            occupied += rect
                            drawText(
                                textLayoutResult = layout,
                                topLeft = Offset(x, top),
                            )
                            break
                        }
                    }
                }
            }
            if (onClick != null) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                        ExpandHint()
                    }
                }
            }
        }
    }
}
