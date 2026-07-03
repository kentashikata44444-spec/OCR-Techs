package com.example.ocr_techs

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View

class OcrOverlayView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    val boxRect = RectF()
    private val boxPaint = Paint().apply {
        color = Color.GREEN
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }
    private val scrimPaint = Paint().apply {
        color = Color.parseColor("#99000000") // 半透明の黒
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // 画面中央に幅80%、高さ20%の四角形を配置
        val widthOffset = w * 0.1f
        val heightOffset = h * 0.4f
        boxRect.set(widthOffset, heightOffset, w - widthOffset, h - heightOffset)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // 1. 全体を暗く塗る
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
        // 2. 四角形の中央だけをくり抜く（透過させる）
        scrimPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        canvas.drawRect(boxRect, scrimPaint)
        scrimPaint.xfermode = null
        // 3. 枠線を描画
        canvas.drawRoundRect(boxRect, 16f, 16f, boxPaint)
    }
}