package com.livetranslate.pro

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.widget.TextView

/** White caption text with a black outline, readable over any scene. */
class OutlinedTextView(context: Context, attrs: AttributeSet?) : TextView(context, attrs) {
    override fun onDraw(canvas: Canvas) {
        val l = layout ?: return super.onDraw(canvas)
        val p = paint
        canvas.save()
        canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
        p.style = Paint.Style.STROKE
        p.strokeWidth = 4f * resources.displayMetrics.density
        p.strokeJoin = Paint.Join.ROUND
        p.color = Color.BLACK
        l.draw(canvas)
        p.style = Paint.Style.FILL
        p.color = Color.WHITE
        l.draw(canvas)
        canvas.restore()
    }
}
