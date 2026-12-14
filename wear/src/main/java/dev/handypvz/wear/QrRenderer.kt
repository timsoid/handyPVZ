package dev.handypvz.wear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

object QrRenderer {
    /**
     * A white rounded card with the QR centred inside a white quiet zone, plus a soft blue neon
     * glow and a thin light border. The backing fits neatly into the WB frame without touching it.
     *
     * @param size full bitmap side in px (includes the margin reserved for the glow).
     * @param cornerRadiusPx corner radius of the white backing (e.g. 8dp in px).
     */
    fun render(text: String, size: Int, cornerRadiusPx: Float = 0f): Bitmap? {
        val cardSize = (size * CARD_FRACTION).toInt()
        if (cardSize <= 0) return null
        val contentSize = (cardSize * CONTENT_FRACTION).toInt()
        if (contentSize <= 0) return null
        val matrix = matrix(text, contentSize) ?: return null

        val qr = Bitmap.createBitmap(contentSize, contentSize, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(contentSize * contentSize) { i ->
            if (matrix[i % contentSize, i / contentSize]) Color.BLACK else Color.WHITE
        }
        qr.setPixels(pixels, 0, contentSize, 0, 0, contentSize, contentSize)

        val card = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(card)

        val left = (size - cardSize) / 2f
        val top = (size - cardSize) / 2f
        val right = left + cardSize
        val bottom = top + cardSize

        // Keep the rounding strictly inside the white area (card padding + the QR's own
        // quiet-zone modules), so the corners never eat into the black modules.
        val cardPad = (cardSize - contentSize) / 2f
        val qrMargin = matrix.enclosingRectangle?.get(0)?.toFloat() ?: 0f
        val radius = cornerRadiusPx.coerceIn(0f, minOf(cardSize / 2f, cardPad + qrMargin))

        // Wide outer blue halo.
        val glowMargin = (size - cardSize) / 2f
        canvas.drawRoundRect(left, top, right, bottom, radius, radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                setShadowLayer(glowMargin * 0.95f, 0f, 0f, GLOW_OUTER)
            })

        // Dense inner blue glow hugging the card edge (its white body is the card itself).
        canvas.drawRoundRect(left, top, right, bottom, radius, radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                setShadowLayer(glowMargin * 0.45f, 0f, 0f, GLOW_INNER)
            })

        // Light contour on the card edge.
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = cardSize * 0.015f
            color = BORDER_COLOR
        }
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, border)

        // QR centred inside the card.
        val qrOffset = left + cardPad
        canvas.drawBitmap(qr, qrOffset, qrOffset, null)
        qr.recycle()
        return card
    }

    internal fun matrix(text: String, size: Int): BitMatrix? {
        if (text.isEmpty() || size <= 0 || size > MAX_SIZE) return null
        return try {
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                // WB renders with a low/medium level; keep the grid from growing past 25×25.
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
                EncodeHintType.MARGIN to 1
            )
            QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
                .takeIf { it.width == size && it.height == size }
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: com.google.zxing.WriterException) {
            null
        }
    }

    private const val MAX_SIZE = 2048
    private const val CONTENT_FRACTION = 0.97f
    private const val CARD_FRACTION = 0.86f
    private val GLOW_OUTER = 0xCC2563EB.toInt()
    private val GLOW_INNER = 0xFF38BDF8.toInt()
    private val BORDER_COLOR = 0xFF60A5FA.toInt()
}
