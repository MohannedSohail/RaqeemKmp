package org.mohtech.app.feature.reports

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.mohtech.app.data.storage.AndroidContextHolder
import java.io.ByteArrayOutputStream

actual class PdfReportWriter actual constructor(context: Any?) {

    private val appContext: Context? = (context as? Context) ?: AndroidContextHolder.context
    actual val supportsPdf: Boolean = true

    // Standard A4 dimensions in PostScript points (72 dpi)
    private val pageWidth = 595
    private val pageHeight = 842
    private val margin = 36f
    private val contentWidth = pageWidth - (2 * margin)

    actual fun generatePdf(report: ReportData): ByteArray? {
        val document = PdfDocument()
        val timeZone = TimeZone.currentSystemDefault()

        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(20, 24, 33)
            textSize = 10f
            typeface = Typeface.DEFAULT
        }

        val headerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0, 196, 140) // Fintech Emerald
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
        }

        val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(100, 116, 139)
            textSize = 10f
            typeface = Typeface.DEFAULT
        }

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        var pageNumber = 1
        var pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
        var page = document.startPage(pageInfo)
        var canvas = page.canvas

        var y = margin

        // Draw Header
        fun drawHeader() {
            // Brand seal square
            fillPaint.color = Color.rgb(24, 32, 50)
            canvas.drawRoundRect(RectF(pageWidth - margin - 32f, y, pageWidth - margin, y + 32f), 8f, 8f, fillPaint)
            fillPaint.color = Color.rgb(0, 196, 140)
            fillPaint.textSize = 18f
            fillPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("ر", pageWidth - margin - 16f, y + 23f, fillPaint)

            // Title
            val titleLayout = createRtlLayout("رقيم • تقرير المصروفات", headerPaint, contentWidth.toInt() - 40)
            canvas.save()
            canvas.translate(margin, y)
            titleLayout.draw(canvas)
            canvas.restore()

            y += 20f
            val subText = "${report.periodTitle} • صادر بتاريخ: ${report.generatedDateFormatted}"
            val subLayout = createRtlLayout(subText, subtitlePaint, contentWidth.toInt() - 40)
            canvas.save()
            canvas.translate(margin, y)
            subLayout.draw(canvas)
            canvas.restore()

            y += 24f

            // Divider line
            fillPaint.color = Color.rgb(226, 232, 240)
            canvas.drawRect(margin, y, pageWidth - margin, y + 1f, fillPaint)
            y += 12f
        }

        drawHeader()

        try {
            // 1. Currency Totals Summary Box (مصروفي، لي، عليّ، المسدد، المتبقي)
            if (report.currencySummaries.isNotEmpty() || report.totalsByCurrency.isNotEmpty()) {
                val summarySb = StringBuilder()
                if (report.currencySummaries.isNotEmpty()) {
                    report.currencySummaries.forEach { (curr, s) ->
                        summarySb.append(
                            "[$curr] مصروفي: ${formatPdfNum(s.myExpenseTotal)} | لي: ${formatPdfNum(s.receivableTotal)} | عليّ: ${formatPdfNum(s.payableTotal)} | المسدد: ${formatPdfNum(s.settledTotal)} | المتبقي: ${formatPdfNum(s.remainingTotal)}\n"
                        )
                    }
                } else {
                    summarySb.append("الإجماليات: ")
                    report.totalsByCurrency.forEach { (curr, sum) ->
                        summarySb.append("${formatPdfNum(sum)} $curr   ")
                    }
                }
                summarySb.append("(${report.totalOperationsCount} عمليات)")

                val sumPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(15, 23, 42)
                    textSize = 9.5f
                    typeface = Typeface.DEFAULT_BOLD
                }
                val sumLayout = createRtlLayout(summarySb.toString().trim(), sumPaint, contentWidth.toInt() - 16)
                val boxHeight = (sumLayout.height + 16f).coerceAtLeast(36f)
                fillPaint.color = Color.rgb(248, 250, 252)
                canvas.drawRoundRect(RectF(margin, y, pageWidth - margin, y + boxHeight), 6f, 6f, fillPaint)
                canvas.save()
                canvas.translate(margin + 8f, y + 8f)
                sumLayout.draw(canvas)
                canvas.restore()

                y += boxHeight + 10f
            }

            // 2. Table Header
            fun drawTableHeader() {
                fillPaint.color = Color.rgb(241, 245, 249)
                canvas.drawRoundRect(RectF(margin, y, pageWidth - margin, y + 22f), 4f, 4f, fillPaint)

                val thPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(71, 85, 105)
                    textSize = 7.5f
                    typeface = Typeface.DEFAULT_BOLD
                }

                // Columns right-to-left across 515pt width
                drawCellRtl(canvas, "التاريخ واليوم", thPaint, margin + 435f, y + 4f, 76)
                drawCellRtl(canvas, "البند", thPaint, margin + 350f, y + 4f, 82)
                drawCellRtl(canvas, "الكلي/حصتي", thPaint, margin + 292f, y + 4f, 55)
                drawCellRtl(canvas, "الطرف", thPaint, margin + 235f, y + 4f, 54)
                drawCellRtl(canvas, "لي/عليّ", thPaint, margin + 195f, y + 4f, 36)
                drawCellRtl(canvas, "الدين/المسدد/المتبقي", thPaint, margin + 105f, y + 4f, 86)
                drawCellRtl(canvas, "الحالة", thPaint, margin + 54f, y + 4f, 48)
                drawCellRtl(canvas, "آخر سداد", thPaint, margin + 4f, y + 4f, 48)

                y += 24f
            }

            drawTableHeader()

            val rowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(30, 41, 59)
                textSize = 7.5f
                typeface = Typeface.DEFAULT
            }

            fun ensureSpace(neededHeight: Float) {
                if (y + neededHeight > pageHeight - margin - 30f) {
                    drawFooter(canvas, pageNumber)
                    document.finishPage(page)

                    pageNumber++
                    pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
                    page = document.startPage(pageInfo)
                    canvas = page.canvas
                    y = margin

                    drawHeader()
                    drawTableHeader()
                }
            }

            for (row in report.unifiedRows) {
                val dateLayout = createRtlLayout(if (row.isSubRow) "↳" else row.dateAndDay, rowPaint, 76)
                val titleLayout = createRtlLayout(if (row.isSubRow) "↳ ${row.title}" else row.title, rowPaint, 82)
                val amtText = if (row.isSubRow) "—" else "${formatPdfNum(row.totalAmount)} / ${formatPdfNum(row.myShare)} ${row.currency}"
                val amtLayout = createRtlLayout(amtText, rowPaint, 55)
                val partyLayout = createRtlLayout(row.partyName, rowPaint, 54)
                val dirLayout = createRtlLayout(row.direction.labelArabic, rowPaint, 36)
                val debtText = if (row.debtAmount > 0.0) {
                    "${formatPdfNum(row.debtAmount)} / ${formatPdfNum(row.settledAmount)} / ${formatPdfNum(row.remainingAmount)}"
                } else {
                    "—"
                }
                val debtLayout = createRtlLayout(debtText, rowPaint, 86)
                val statusLayout = createRtlLayout(row.status.labelArabic, rowPaint, 48)
                val lastSettleLayout = createRtlLayout(row.lastSettledDate, rowPaint, 48)

                val rowHeight = maxOf(
                    16f,
                    dateLayout.height.toFloat(),
                    titleLayout.height.toFloat(),
                    amtLayout.height.toFloat(),
                    partyLayout.height.toFloat(),
                    debtLayout.height.toFloat(),
                    lastSettleLayout.height.toFloat()
                ) + 6f

                ensureSpace(rowHeight)

                fun drawPrebuilt(layout: StaticLayout, x: Float, top: Float) {
                    canvas.save()
                    canvas.translate(x, top)
                    layout.draw(canvas)
                    canvas.restore()
                }

                drawPrebuilt(dateLayout, margin + 435f, y + 2f)
                drawPrebuilt(titleLayout, margin + 350f, y + 2f)
                drawPrebuilt(amtLayout, margin + 292f, y + 2f)
                drawPrebuilt(partyLayout, margin + 235f, y + 2f)
                drawPrebuilt(dirLayout, margin + 195f, y + 2f)
                drawPrebuilt(debtLayout, margin + 105f, y + 2f)
                drawPrebuilt(statusLayout, margin + 54f, y + 2f)
                drawPrebuilt(lastSettleLayout, margin + 4f, y + 2f)

                y += rowHeight

                for (settle in row.settlements) {
                    val settleLabel = if (settle.isVoided) {
                        "• ${settle.dateAndDay}: ${formatPdfNum(settle.amount)} ${row.currency} (ملغاة)"
                    } else {
                        "• ${settle.dateAndDay}: سداد ${formatPdfNum(settle.amount)} ${row.currency}"
                    }
                    val settleLayout = createRtlLayout(settleLabel, rowPaint, contentWidth.toInt() - 24)
                    val sHeight = settleLayout.height + 4f
                    ensureSpace(sHeight)
                    drawPrebuilt(settleLayout, margin + 12f, y)
                    y += sHeight
                }

                fillPaint.color = Color.rgb(241, 245, 249)
                canvas.drawRect(margin, y, pageWidth - margin, y + 1f, fillPaint)
                y += 3f
            }

            drawFooter(canvas, pageNumber)
            document.finishPage(page)

            val out = ByteArrayOutputStream()
            document.writeTo(out)
            return out.toByteArray()
        } finally {
            document.close()
        }
    }

    private fun formatPdfNum(value: Double): String {
        val rounded = kotlin.math.round(value * 100.0) / 100.0
        return if (rounded % 1.0 == 0.0) rounded.toLong().toString() else rounded.toString()
    }

    private fun drawCellRtl(
        canvas: android.graphics.Canvas,
        text: String,
        paint: TextPaint,
        x: Float,
        y: Float,
        width: Int = 120
    ) {
        val layout = createRtlLayout(text, paint, width)
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawFooter(canvas: android.graphics.Canvas, pageNumber: Int) {
        val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(148, 163, 184)
            textSize = 8f
            typeface = Typeface.DEFAULT
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("رقيم • صفحة $pageNumber", pageWidth / 2f, pageHeight - margin + 10f, footerPaint)
    }

    private fun createRtlLayout(text: String, paint: TextPaint, width: Int): StaticLayout {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            StaticLayout.Builder.obtain(text, 0, text.length, paint, maxOf(width, 10))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setTextDirection(TextDirectionHeuristics.RTL)
                .setIncludePad(false)
                .build()
        } else {
            @Suppress("DEPRECATION")
            StaticLayout(
                text,
                paint,
                maxOf(width, 10),
                Layout.Alignment.ALIGN_NORMAL,
                1.0f,
                0.0f,
                false
            )
        }
    }
}

