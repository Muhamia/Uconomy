package com.uconomy.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uconomy.data.model.Point

private data class PieSlice(val label: String, val value: Double, val color: Color)

/**
 * 分类饼图（圆环）：取金额前 5 的分类，其余合并为「其他」，最多 6 项图例。
 *
 * 数据来自 `LedgerRepository.categoryAmount`，已按金额降序；空数据时画灰色圆环。
 */
@Composable
fun CategoryPieChart(
    data: Map<String, Double>,
    modifier: Modifier = Modifier,
    trailingText: String? = null,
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

    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = scheme.surfaceVariant.copy(alpha = 0.4f),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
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
 */
@OptIn(ExperimentalTextApi::class)
@Composable
fun TrendLineChart(
    points: List<Point>,
    isIncome: Boolean,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val lineColor = if (isIncome) scheme.primary else scheme.error
    val values = points.map { if (isIncome) it.income else it.expense }
    val maxValue = values.maxOrNull() ?: 0.0
    val labelColor = scheme.onSurfaceVariant
    val textMeasurer = rememberTextMeasurer()
    val direction = if (isIncome) "收入" else "支出"

    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = scheme.surfaceVariant.copy(alpha = 0.4f),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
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

                val maxIndex = values.indexOf(maxValue)
                val label = textMeasurer.measure(
                    text = AnnotatedString(formatChartValue(maxValue)),
                    style = TextStyle(fontSize = 9.sp, color = labelColor),
                )
                val labelX = (maxIndex * step - label.size.width / 2f)
                    .coerceIn(0f, (size.width - label.size.width).coerceAtLeast(0f))
                val labelY = (ys[maxIndex] - label.size.height - 2f).coerceAtLeast(0f)
                drawText(textLayoutResult = label, topLeft = Offset(labelX, labelY))
            }
        }
    }
}
