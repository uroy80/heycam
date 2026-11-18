package heycam.feature.account

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.print.pdf.PrintedPdfDocument
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * "Print" on RecoveryKeyRoute (design §4.6): the key on one page through the system print dialog, which also offers
 * "Save as PDF". False when this phone cannot print.
 */
internal fun printRecoveryKey(activity: Activity, groups: List<String>): Boolean {
    val manager = activity.getSystemService(PrintManager::class.java) ?: return false
    val heading = activity.getString(R.string.backup_key_print_heading)
    manager.print(heading, RecoveryKeyPrintAdapter(activity, heading, groups), null)
    return true
}

/** One page: [heading], then the key's 8 groups in mono, 2 rows of 4. Nothing else of the user's is on it. */
internal class RecoveryKeyPrintAdapter(
    private val context: Context,
    private val heading: String,
    private val groups: List<String>,
) : PrintDocumentAdapter() {
    private var attributes: PrintAttributes? = null

    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes,
        cancellationSignal: CancellationSignal?,
        callback: LayoutResultCallback,
        extras: Bundle?,
    ) {
        if (cancellationSignal?.isCanceled == true) {
            callback.onLayoutCancelled()
            return
        }
        attributes = newAttributes
        val info = PrintDocumentInfo.Builder(PRINT_FILE_NAME)
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(1)
            .build()
        callback.onLayoutFinished(info, newAttributes != oldAttributes)
    }

    override fun onWrite(
        pages: Array<out PageRange>,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal?,
        callback: WriteResultCallback,
    ) {
        val printing = attributes
        if (printing == null || cancellationSignal?.isCanceled == true) {
            callback.onWriteCancelled()
            return
        }
        try {
            FileOutputStream(destination.fileDescriptor).use { writeRecoveryKeyPdf(context, printing, heading, groups, it) }
            callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
        } catch (e: IOException) {
            callback.onWriteFailed(null) // no message: it would reach the print dialog, never the key
        }
    }
}

/** Writes the one-page PDF of [RecoveryKeyPrintAdapter] to [out] for paper of [attributes]. */
internal fun writeRecoveryKeyPdf(context: Context, attributes: PrintAttributes, heading: String, groups: List<String>, out: OutputStream) {
    val document = PrintedPdfDocument(context, attributes)
    try {
        val page = document.startPage(0)
        draw(page.canvas, heading, groups)
        document.finishPage(page)
        document.writeTo(out)
    } finally {
        document.close()
    }
}

/** Sizes in points (1/72 in) from the page's top left, half an inch in: a sans heading, then the groups in mono. */
private fun draw(canvas: Canvas, heading: String, groups: List<String>) {
    val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    val title = Paint(ink).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD); textSize = 14f }
    val mono = Paint(ink).apply { typeface = Typeface.MONOSPACE; textSize = 20f }
    var y = MARGIN + title.textSize
    canvas.drawText(heading, MARGIN, y, title)
    groups.chunked(4).forEach { row ->
        y += 34f
        canvas.drawText(row.joinToString("  "), MARGIN, y, mono)
    }
}

private const val MARGIN = 36f
private const val PRINT_FILE_NAME = "heycam-recovery-key.pdf"
