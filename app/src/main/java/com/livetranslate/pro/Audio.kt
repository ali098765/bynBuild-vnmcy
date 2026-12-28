package com.livetranslate.pro

import kotlinx.coroutines.flow.MutableStateFlow

enum class Source { MEDIA, MIC, BOTH }

data class Settings(
    val source: Source = Source.MEDIA,
)

/** Last 10 s of 16 kHz mono PCM16, in memory only. */
class Ring {
    private val buf = ByteArray(320_000)
    private var pos = 0
    private var full = false
    @Synchronized fun add(b: ByteArray, n: Int) {
        for (i in 0 until n) { buf[pos] = b[i]; pos = (pos + 1) % buf.size; if (pos == 0) full = true }
    }
    @Synchronized fun snapshot(): ByteArray =
        if (full) buf.copyOfRange(pos, buf.size) + buf.copyOfRange(0, pos) else buf.copyOf(pos)
    @Synchronized fun clear() { pos = 0; full = false }
}

object Bus {
    val settings = MutableStateFlow(Settings())
    val running = MutableStateFlow(false)
    val failed = MutableStateFlow(false)
    val mediaLevel = MutableStateFlow(0f)
    val micLevel = MutableStateFlow(0f)
    val mediaRing = Ring()
    val micRing = Ring()
}
