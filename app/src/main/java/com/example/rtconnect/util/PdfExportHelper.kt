package com.example.rtconnect.util

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.widget.Toast
import androidx.core.content.FileProvider
import com.example.rtconnect.data.model.StatusIuran
import com.example.rtconnect.data.model.TagihanIuran
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object PdfExportHelper {
    fun exportSaldoIuranPdf(context: Context, tagihanList: List<TagihanIuran>) {
        try {
            val pdfDocument = PdfDocument()
            val pageWidth = 595 // A4 width in points
            val pageHeight = 842 // A4 height in points

            val titlePaint = Paint().apply {
                color = Color.parseColor("#0F2C4C")
                textSize = 16f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val subtitlePaint = Paint().apply {
                color = Color.DKGRAY
                textSize = 10f
            }
            val headerPaint = Paint().apply {
                color = Color.WHITE
                textSize = 9.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val headerBgPaint = Paint().apply {
                color = Color.parseColor("#0F2C4C")
            }
            val rowPaint = Paint().apply {
                color = Color.BLACK
                textSize = 9f
            }
            val linePaint = Paint().apply {
                color = Color.LTGRAY
                strokeWidth = 0.8f
            }

            val totalLunas = tagihanList.filter { it.status == StatusIuran.LUNAS }.sumOf { it.nominal }
            val totalBelum = tagihanList.filter { it.status != StatusIuran.LUNAS }.sumOf { it.nominal }
            val dateNow = SimpleDateFormat("dd MMM yyyy HH:mm", Locale("id", "ID")).format(Date())

            var pageNumber = 1
            var pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
            var page = pdfDocument.startPage(pageInfo)
            var canvas = page.canvas

            var y = 45f
            canvas.drawText("LAPORAN ADMINISTRASI & SALDO IURAN RT 06", 32f, y, titlePaint)
            y += 16f
            canvas.drawText("Dicetak pada: $dateNow", 32f, y, subtitlePaint)
            y += 14f
            canvas.drawText(
                "Total Saldo Masuk (Lunas): Rp${String.format("%,d", totalLunas).replace(',', '.')}   |   Belum Lunas: Rp${String.format("%,d", totalBelum).replace(',', '.')}",
                32f,
                y,
                subtitlePaint
            )
            y += 18f

            fun drawTableHeader(startY: Float): Float {
                canvas.drawRect(32f, startY, pageWidth - 32f, startY + 22f, headerBgPaint)
                val textY = startY + 14f
                canvas.drawText("No", 38f, textY, headerPaint)
                canvas.drawText("Nama Warga", 62f, textY, headerPaint)
                canvas.drawText("Kategori", 195f, textY, headerPaint)
                canvas.drawText("Periode", 270f, textY, headerPaint)
                canvas.drawText("Nominal", 355f, textY, headerPaint)
                canvas.drawText("Status", 435f, textY, headerPaint)
                canvas.drawText("Tanggal", 500f, textY, headerPaint)
                return startY + 26f
            }

            y = drawTableHeader(y)

            tagihanList.forEachIndexed { index, item ->
                if (y > pageHeight - 50f) {
                    pdfDocument.finishPage(page)
                    pageNumber++
                    pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
                    page = pdfDocument.startPage(pageInfo)
                    canvas = page.canvas
                    y = drawTableHeader(40f)
                }

                val statusText = if (item.status == StatusIuran.LUNAS) "LUNAS" else "BELUM"
                val nominalText = "Rp${String.format("%,d", item.nominal).replace(',', '.')}"
                val tglText = item.tanggalBayar ?: item.batasWaktu

                canvas.drawText("${index + 1}", 38f, y + 10f, rowPaint)
                canvas.drawText(item.namaWarga.take(22), 62f, y + 10f, rowPaint)
                canvas.drawText(item.kategoriNama.take(12), 195f, y + 10f, rowPaint)
                canvas.drawText(item.periodeNama.take(14), 270f, y + 10f, rowPaint)
                canvas.drawText(nominalText, 355f, y + 10f, rowPaint)
                canvas.drawText(statusText, 435f, y + 10f, rowPaint)
                canvas.drawText(tglText.take(10), 500f, y + 10f, rowPaint)

                canvas.drawLine(32f, y + 16f, pageWidth - 32f, y + 16f, linePaint)
                y += 20f
            }

            pdfDocument.finishPage(page)

            val fileName = "Laporan_Saldo_Iuran_RT06_${System.currentTimeMillis()}.pdf"
            val file = File(context.cacheDir, fileName)
            FileOutputStream(file).use { out ->
                pdfDocument.writeTo(out)
            }
            pdfDocument.close()

            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/pdf")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Buka atau Bagikan PDF Saldo Iuran"))
        } catch (e: Exception) {
            Toast.makeText(context, "Gagal membuat PDF: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}

