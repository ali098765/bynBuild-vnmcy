package com.faqxd.livesub.android.data

import android.content.Context
import com.livetranslate.pro.Cfg

/** Adapter: only what the floating window reads. */
enum class CaptionMode { TRANSLATION, BOTH, ORIGINAL }

class AppSettings(context: Context) {
    private val cfg = Cfg(context)
    var captionMode = CaptionMode.TRANSLATION
    val fontSize = 18
    val bgOpacity = 0.7f
    val normalizedTargetLanguage get() = cfg.s("lang").ifBlank { "ar" }
    val normalizedPairLanguage: String? = null
    val isAutoTwoWay = false
    val canSwapDirection = true
    fun directionLabel() = "→ " + Languages.shortNameFor(normalizedTargetLanguage)
    var overlayX = cfg.f("x", Float.NaN).let { if (it.isNaN()) Int.MIN_VALUE else it.toInt() }
    var overlayY = cfg.f("y", Float.NaN).let { if (it.isNaN()) Int.MIN_VALUE else it.toInt() }
    var overlayWidth = cfg.f("w", Float.NaN).let { if (it.isNaN()) Int.MIN_VALUE else it.toInt() }
    var overlayHeight = cfg.f("h", Float.NaN).let { if (it.isNaN()) Int.MIN_VALUE else it.toInt() }
    fun saveMode() = cfg.put("mode", captionMode.ordinal.toFloat())

    companion object {
        fun saveOverlayGeometry(context: Context, x: Int, y: Int, width: Int, height: Int) {
            val c = Cfg(context)
            listOf("x" to x, "y" to y, "w" to width, "h" to height).forEach { c.put(it.first, it.second.toFloat()) }
        }
    }
}
