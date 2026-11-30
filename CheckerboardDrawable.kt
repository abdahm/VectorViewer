package com.abd.xmlviewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.util.TypedValue
import kotlin.math.roundToInt

class CheckerboardDrawable(
    context: Context,
    cellSizeDp: Float = 10f,
    isDarkMode: Boolean = false
) : Drawable() {

    private val cellSizePx: Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        cellSizeDp,
        context.resources.displayMetrics
    ).roundToInt().coerceAtLeast(1)

    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var isDark: Boolean = isDarkMode

    init {
        rebuildShader()
    }

    fun setDarkMode(darkMode: Boolean) {
        if (isDark == darkMode) return
        isDark = darkMode
        rebuildShader()
        invalidateSelf()
    }

    fun isDarkMode(): Boolean = isDark

    private fun rebuildShader() {
        val colorLightA = Color.parseColor("#FFFFFF")
        val colorLightB = Color.parseColor("#E0E0E0")

        val colorDarkA = Color.parseColor("#2A2A2A")
        val colorDarkB = Color.parseColor("#1C1C1C")

        val primaryColor = if (isDark) colorDarkA else colorLightA
        val secondaryColor = if (isDark) colorDarkB else colorLightB

        val tileSize = cellSizePx * 2
        val bitmap = Bitmap.createBitmap(tileSize, tileSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val cellPaint = Paint().apply { style = Paint.Style.FILL }

        // Top-left & bottom-right squares
        cellPaint.color = primaryColor
        canvas.drawRect(0f, 0f, cellSizePx.toFloat(), cellSizePx.toFloat(), cellPaint)
        canvas.drawRect(
            cellSizePx.toFloat(),
            cellSizePx.toFloat(),
            tileSize.toFloat(),
            tileSize.toFloat(),
            cellPaint
        )

        // Top-right & bottom-left squares
        cellPaint.color = secondaryColor
        canvas.drawRect(cellSizePx.toFloat(), 0f, tileSize.toFloat(), cellSizePx.toFloat(), cellPaint)
        canvas.drawRect(0f, cellSizePx.toFloat(), cellSizePx.toFloat(), tileSize.toFloat(), cellPaint)

        tilePaint.shader = BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    override fun draw(canvas: Canvas) {
        canvas.drawRect(bounds, tilePaint)
    }

    override fun setAlpha(alpha: Int) {
        tilePaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        tilePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
