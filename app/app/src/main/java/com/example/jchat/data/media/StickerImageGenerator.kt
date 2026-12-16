package com.example.jchat.data.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.io.ByteArrayOutputStream

object StickerImageGenerator {
    fun createJpeg(emoji: String, backgroundColor: Int): ByteArray {
        require(emoji.isNotBlank()) { "El sticker no puede estar vacío." }
        val size = 512
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.WHITE)
            val stickerBounds = RectF(20f, 20f, size - 20f, size - 20f)
            val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = backgroundColor
            }
            canvas.drawRoundRect(stickerBounds, 110f, 110f, backgroundPaint)

            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 12f
            }
            canvas.drawRoundRect(stickerBounds, 110f, 110f, borderPaint)

            val emojiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                textSize = 240f
                typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            }
            val baseline = size / 2f - (emojiPaint.ascent() + emojiPaint.descent()) / 2f
            canvas.drawText(emoji, size / 2f, baseline, emojiPaint)

            return ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output)) {
                    "No se pudo codificar el sticker."
                }
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
