package org.mohtech.app.feature.dashboard.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.mohtech.app.core.haptics.HapticKind
import org.mohtech.app.core.haptics.LocalRaqeemHaptics
import org.mohtech.app.core.theme.RaqeemColors
import org.mohtech.app.core.ui.formatCurrencyAmount
import org.mohtech.app.data.model.ExpenseItem
import org.mohtech.app.data.model.ExpenseRecordType

private val ARABIC_DAY_NAMES: Map<DayOfWeek, Pair<String, String>> = mapOf(
    DayOfWeek.SATURDAY to Pair("السبت", "سبت"),
    DayOfWeek.SUNDAY to Pair("الأحد", "أحد"),
    DayOfWeek.MONDAY to Pair("الاثنين", "اثنين"),
    DayOfWeek.TUESDAY to Pair("الثلاثاء", "ثلاثاء"),
    DayOfWeek.WEDNESDAY to Pair("الأربعاء", "أربعاء"),
    DayOfWeek.THURSDAY to Pair("الخميس", "خميس"),
    DayOfWeek.FRIDAY to Pair("الجمعة", "جمعة")
)

data class DaySpendingData(
    val dayIndex: Int,
    val dayName: String,
    val dayShortName: String,
    val date: LocalDate,
    val totalAmount: Double,
    val expensesCount: Int,
    val isToday: Boolean,
    val isExceeded: Boolean
)

data class WeeklyChartDayUiModel(
    val data: DaySpendingData,
    val formattedAmount: String,
    val countText: String,
    val tooltipHeader: String,
    val tooltipDetail: String,
    val heightRatio: Float
)

fun mapDragXToDayIndex(
    dragX: Float,
    widthPx: Float,
    isRtl: Boolean,
    dayCount: Int = 7
): Int {
    if (dayCount <= 1 || !widthPx.isFinite() || widthPx <= 0f || !dragX.isFinite()) return 0
    val clampedX = dragX.toDouble().coerceIn(0.0, widthPx.toDouble())
    val effectiveX = if (isRtl) (widthPx.toDouble() - clampedX) else clampedX
    val rawIndex = ((effectiveX * dayCount) / widthPx.toDouble()).toInt()
    return rawIndex.coerceIn(0, dayCount - 1)
}

fun formatArabicExpenseCount(count: Int): String = when {
    count <= 0 -> "بلا مصاريف"
    count == 1 -> "مصروف واحد"
    count == 2 -> "مصروفان"
    count % 100 in 3..10 -> "$count مصاريف"
    count % 100 in 11..99 -> "$count مصروفاً"
    else -> "$count مصروف"
}

fun buildWeeklyChartDisplayModels(
    days: List<DaySpendingData>,
    currency: String,
    weeklyBudget: Double = 0.0
): List<WeeklyChartDayUiModel> {
    val dailyBudget = if (weeklyBudget > 0.0) weeklyBudget / 7.0 else 0.0
    val maxDaily = (days.maxOfOrNull { it.totalAmount } ?: 0.0)
        .coerceAtLeast(dailyBudget)
        .coerceAtLeast(1.0)

    return days.map { day ->
        val formatted = formatCurrencyAmount(day.totalAmount, currency)
        val countText = formatArabicExpenseCount(day.expensesCount)
        WeeklyChartDayUiModel(
            data = day,
            formattedAmount = formatted,
            countText = countText,
            tooltipHeader = "${day.dayName}${if (day.isToday) " (اليوم)" else ""}:",
            tooltipDetail = "$formatted $currency، $countText",
            heightRatio = (day.totalAmount / maxDaily).toFloat().coerceIn(0f, 1f)
        )
    }
}

fun calculateWeeklySpending(
    expenses: List<ExpenseItem>,
    weeklyBudget: Double,
    weekStartDayIso: Int = 6, // 6 = Saturday (Default in Arab region)
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
    nowInstant: Instant = Clock.System.now()
): List<DaySpendingData> {
    val todayDate = nowInstant.toLocalDateTime(timeZone).date
    val todayIso = todayDate.dayOfWeek.ordinal + 1 // Monday=1 ... Sunday=7

    val daysSinceStart = (todayIso - weekStartDayIso + 7) % 7
    val startEpochDays = todayDate.toEpochDays() - daysSinceStart
    val dailyBudgetBenchmark = if (weeklyBudget > 0.0) weeklyBudget / 7.0 else 0.0

    val expensesByDate = expenses
        .filter { it.deletedAt == null && it.recordType != ExpenseRecordType.RECEIVABLE }
        .groupBy { item ->
            Instant.fromEpochMilliseconds(item.timestamp).toLocalDateTime(timeZone).date
        }

    return (0..6).map { i ->
        val date = LocalDate.fromEpochDays(startEpochDays + i)
        val dayExpenses = expensesByDate[date].orEmpty()
        val total = dayExpenses.sumOf { it.effectiveAmount }
        val isToday = (date == todayDate)
        val isExceeded = (dailyBudgetBenchmark > 0.0 && total > dailyBudgetBenchmark)
        val names = ARABIC_DAY_NAMES[date.dayOfWeek] ?: Pair("اليوم", "يوم")

        DaySpendingData(
            dayIndex = i,
            dayName = names.first,
            dayShortName = names.second,
            date = date,
            totalAmount = total,
            expensesCount = dayExpenses.size,
            isToday = isToday,
            isExceeded = isExceeded
        )
    }
}

/**
 * WeeklySpendingChart:
 * Interactive scrubbing bar chart with drag-only point inspection and RTL coordinate reversal.
 *
 * Rules (Axis D3 / R5 / R6):
 * - Horizontal drag scrubbing (detectHorizontalDragGestures) with onDragEnd/onDragCancel reset.
 * - Detail tooltip displayed strictly while dragging inside a fixed-height header slot (no layout shift).
 * - Zero bar tap pinning, zero expense list filtering, zero per-drag-frame allocations.
 * - RTL x coordinate to day-index reversal via mapDragXToDayIndex.
 * - Tooltip on solid SurfaceElevated with RaqeemColors.HairlineBorder (no fake blur, zero emojis).
 */
@Composable
fun WeeklySpendingChart(
    expenses: List<ExpenseItem>,
    weeklyBudget: Double,
    currency: String,
    weekStartDayIso: Int = 6,
    modifier: Modifier = Modifier,
    @Suppress("UNUSED_PARAMETER") onBarTap: ((DaySpendingData) -> Unit)? = null
) {
    val haptics = LocalRaqeemHaptics.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    val displayModels = remember(expenses, weeklyBudget, weekStartDayIso, currency) {
        val days = calculateWeeklySpending(expenses, weeklyBudget, weekStartDayIso)
        buildWeeklyChartDisplayModels(
            days = days,
            currency = currency,
            weeklyBudget = weeklyBudget
        )
    }
    var draggedIndex by remember { mutableStateOf<Int?>(null) }
    var chartRowWidthPx by remember { mutableStateOf(1f) }

    val activeModel = draggedIndex?.let { displayModels.getOrNull(it) }
    val defaultTodayModel = displayModels.firstOrNull { it.data.isToday } ?: displayModels.first()
    val a11yModel = activeModel ?: defaultTodayModel
    val a11yDescription =
        "رسم بياني للإنفاق الأسبوعي. ${a11yModel.data.dayName}، بمبلغ ${a11yModel.formattedAmount} $currency، ${a11yModel.countText}."

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(RaqeemColors.SurfaceCard)
            .border(1.dp, RaqeemColors.HairlineBorder, RoundedCornerShape(20.dp))
            .semantics { contentDescription = a11yDescription }
            .padding(20.dp)
    ) {
        Column {
            // Fixed-height header slot so showing/hiding the drag tooltip never shifts layout
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(RaqeemColors.ElectricCyan)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "الإنفاق الأسبوعي",
                        color = RaqeemColors.TextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Tooltip visible strictly while dragging
                if (activeModel != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    val isExceeded = activeModel.data.isExceeded
                    val badgeBg = if (isExceeded) {
                        RaqeemColors.CoralRose.copy(alpha = 0.15f)
                    } else {
                        RaqeemColors.SurfaceElevated
                    }
                    val badgeBorder = if (isExceeded) {
                        RaqeemColors.CoralRose.copy(alpha = 0.4f)
                    } else {
                        RaqeemColors.HairlineBorder
                    }
                    val textColor = if (isExceeded) RaqeemColors.CoralRose else RaqeemColors.EmeraldGreen

                    Box(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .clip(RoundedCornerShape(8.dp))
                            .background(badgeBg)
                            .border(1.dp, badgeBorder, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = activeModel.tooltipHeader,
                                color = RaqeemColors.TextSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = activeModel.tooltipDetail,
                                color = textColor,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // 7-Day Bars Grid with Drag-Only Point Inspection
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(130.dp)
                    .onSizeChanged { chartRowWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                    .pointerInput(displayModels, isRtl) {
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                val newIdx = mapDragXToDayIndex(
                                    dragX = offset.x,
                                    widthPx = chartRowWidthPx,
                                    isRtl = isRtl,
                                    dayCount = displayModels.size
                                )
                                if (newIdx != draggedIndex) {
                                    draggedIndex = newIdx
                                    haptics.perform(HapticKind.TICK)
                                }
                            },
                            onHorizontalDrag = { change, _ ->
                                val newIdx = mapDragXToDayIndex(
                                    dragX = change.position.x,
                                    widthPx = chartRowWidthPx,
                                    isRtl = isRtl,
                                    dayCount = displayModels.size
                                )
                                if (newIdx != draggedIndex) {
                                    draggedIndex = newIdx
                                    haptics.perform(HapticKind.TICK)
                                }
                                change.consume()
                            },
                            onDragEnd = {
                                draggedIndex = null
                            },
                            onDragCancel = {
                                draggedIndex = null
                            }
                        )
                    },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                displayModels.forEach { dayModel ->
                    val day = dayModel.data
                    val isDragged = (day.dayIndex == draggedIndex)
                    val targetHeight = 6.dp + (80.dp * dayModel.heightRatio)
                    val animatedHeight by animateDpAsState(
                        targetValue = targetHeight,
                        animationSpec = tween(durationMillis = 350, easing = FastOutSlowInEasing),
                        label = "barHeight_${day.dayIndex}"
                    )

                    val barColor = when {
                        day.isExceeded -> RaqeemColors.CoralRose
                        day.totalAmount > 0.0 -> RaqeemColors.EmeraldGreen
                        else -> RaqeemColors.SurfaceElevated
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Bottom,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (isDragged) {
                                    RaqeemColors.SurfaceElevated.copy(alpha = 0.45f)
                                } else {
                                    Color.Transparent
                                }
                            )
                            .padding(vertical = 4.dp)
                    ) {
                        // Bar Track & Active Fill
                        Box(
                            modifier = Modifier
                                .width(14.dp)
                                .height(86.dp),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            // Background Track
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(RaqeemColors.SurfaceElevated.copy(alpha = 0.45f))
                            )

                            // Active Value Bar
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(animatedHeight)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(barColor)
                                    .border(
                                        width = if (isDragged) 1.5.dp else 0.dp,
                                        color = if (isDragged) RaqeemColors.TextPrimary.copy(alpha = 0.85f) else Color.Transparent,
                                        shape = RoundedCornerShape(7.dp)
                                    )
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Day Label (>= 12sp)
                        Text(
                            text = day.dayShortName,
                            color = when {
                                day.isToday -> RaqeemColors.EmeraldGreen
                                isDragged -> RaqeemColors.TextPrimary
                                else -> RaqeemColors.TextTertiary
                            },
                            fontSize = 12.sp,
                            fontWeight = if (day.isToday || isDragged) FontWeight.Bold else FontWeight.Normal
                        )

                        // Today Indicator Dot
                        if (day.isToday) {
                            Spacer(modifier = Modifier.height(3.dp))
                            Box(
                                modifier = Modifier
                                    .size(4.dp)
                                    .clip(CircleShape)
                                    .background(RaqeemColors.EmeraldGreen)
                            )
                        } else {
                            Spacer(modifier = Modifier.height(7.dp))
                        }
                    }
                }
            }
        }
    }
}
