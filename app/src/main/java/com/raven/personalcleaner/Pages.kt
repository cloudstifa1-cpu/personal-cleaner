package com.raven.personalcleaner

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.security.MessageDigest

/** Draws document pages: for the pictures in the list, the full-size view, and comparing PDFs. */
object Pages {

    /** Opens a PDF, or returns null if it's locked or broken. */
    fun <T> pdf(cr: ContentResolver, uri: Uri, use: (PdfRenderer) -> T): T? = try {
        cr.openFileDescriptor(uri, "r")?.use { fd: ParcelFileDescriptor -> PdfRenderer(fd).use(use) }
    } catch (e: java.util.concurrent.CancellationException) { throw e } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }

    fun draw(r: PdfRenderer, page: Int, w: Int, h: Int? = null): Bitmap = r.openPage(page).use { p ->
        val b = Bitmap.createBitmap(w, h ?: (w.toLong() * p.height / maxOf(1, p.width)).toInt().coerceIn(1, w * 3), Bitmap.Config.ARGB_8888)
        b.eraseColor(Color.WHITE)
        p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        b
    }

    /** One page as small gray dots for [Match.samePage]. */
    fun gray(r: PdfRenderer, page: Int): ByteArray {
        val big = draw(r, page, Match.PAGE_W * 2, Match.PAGE_H * 2)
        val small = Bitmap.createScaledBitmap(big, Match.PAGE_W, Match.PAGE_H, true)
        val px = IntArray(Match.PAGE_W * Match.PAGE_H)
        small.getPixels(px, 0, Match.PAGE_W, 0, 0, Match.PAGE_W, Match.PAGE_H)
        big.recycle(); small.recycle()
        return ByteArray(px.size) { i ->
            val c = px[i]
            (((c shr 16 and 255) * 299 + (c shr 8 and 255) * 587 + (c and 255) * 114) / 1000).toByte()
        }
    }

    /** A fingerprint of exactly how one page looks. Null when the page came out empty, so an empty page never counts as proof. */
    fun print(r: PdfRenderer, page: Int): String? {
        val b = draw(r, page, 900)
        val row = IntArray(b.width)
        val bytes = ByteArray(b.width * 4)
        val md = MessageDigest.getInstance("SHA-256")
        md.update("${b.width}x${b.height}".toByteArray())
        var first = 0
        var blank = true
        for (y in 0 until b.height) {
            b.getPixels(row, 0, b.width, 0, y, b.width, 1)
            if (y == 0) first = row[0]
            for (i in row.indices) {
                val c = row[i]
                if (c != first) blank = false
                bytes[i * 4] = (c shr 24).toByte(); bytes[i * 4 + 1] = (c shr 16).toByte(); bytes[i * 4 + 2] = (c shr 8).toByte(); bytes[i * 4 + 3] = c.toByte()
            }
            md.update(bytes)
        }
        b.recycle()
        return if (blank) null else md.digest().joinToString("") { "%02x".format(it) }
    }

    /** The first page of a document as a small picture. Null when it can't be shown. */
    fun face(cr: ContentResolver, item: Item, w: Int): Bitmap? {
        if (Kind.ext(item.name) == "pdf") return pdf(cr, item.uri) { draw(it, 0, w) }
        if (!DocText.canRead(item.name) || item.size > 24_000_000) return null
        val t = text(cr, item)?.trim() ?: return null
        return if (t.isEmpty()) null else paper(t, w)
    }

    fun text(cr: ContentResolver, item: Item): String? =
        try { cr.openInputStream(item.uri)?.use { DocText.read(item.name, it) } } catch (_: Exception) { null }

    /** Dark words on cream paper, like the top of the real page. */
    fun paper(text: String, w: Int): Bitmap {
        val h = w * 13 / 10
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Ui.CREAM)
        val m = w / 14
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.INK; textSize = w / 19f; typeface = Typeface.SERIF }
        val s = text.take(1500).replace(Regex("[ \\t]+"), " ").replace(Regex("\\n\\s*\\n+"), "\n\n")
        c.save(); c.clipRect(0, 0, w, h - m); c.translate(m.toFloat(), m.toFloat())
        StaticLayout.Builder.obtain(s, 0, s.length, p, w - 2 * m).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.15f).build().draw(c)
        c.restore()
        return b
    }
}
