package com.livetranslate.pro

import android.content.Context
import android.media.*
import android.os.Handler
import android.os.Looper
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.*
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class Line(val id: Long, val original: String = "", val translated: String = "")

object Captions {
    val lines = MutableStateFlow(listOf<Line>())
    val status = MutableStateFlow("")
    @Volatile var listener: ((String, String) -> Unit)? = null
    @Volatile var paused = false
}

class Cfg(c: Context) {
    val p = c.getSharedPreferences("t", Context.MODE_PRIVATE)
    fun s(k: String, d: String = "") = p.getString(k, d)!!
    fun b(k: String, d: Boolean) = p.getBoolean(k, d)
    fun f(k: String, d: Float) = p.getFloat(k, d)
    fun put(k: String, v: Any) = p.edit().apply {
        when (v) { is Boolean -> putBoolean(k, v); is Float -> putFloat(k, v); else -> putString(k, v.toString()) }
    }.apply()
}

private val http = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()

/** One Live Translate session per audio source. */
class Translator(private val cfg: Cfg) {
    @Volatile private var ws: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var closed = false
    private val main = Handler(Looper.getMainLooper())
    private var retries = 0
    private var current = System.nanoTime()
    private var player: AudioTrack? = null
    @Volatile private var handle: String? = null
    @Volatile private var resuming = false
    // Up to 10 s of 16 kHz PCM16 heard while no connection is ready.
    private val pending = PendingAudioBuffer(320_000, 32_000)

    fun connect() {
        if (closed) return
        val key = cfg.s("key")
        if (key.isBlank()) { Captions.status.value = "أدخل مفتاح Gemini"; return }
        Captions.status.value = "…"
        resuming = handle != null
        ws = http.newWebSocket(liveRequest(key), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(setup()) }
            override fun onMessage(webSocket: WebSocket, text: String) = handle(webSocket, text)
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(webSocket, bytes.utf8())
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                if (webSocket === ws) retry("$code $reason")
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket === ws) retry("${t.message}")
            }
        })
    }

    fun setup(): String {
        val generation = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
            .put("translationConfig", JSONObject()
                .put("targetLanguageCode", cfg.s("lang").ifBlank { "ar" })
                .put("echoTargetLanguage", false))
        // No speechConfig ("both") keeps the model's default: the dubbed voice follows each speaker.
        val voice = mapOf("female" to "Kore", "male" to "Puck")[cfg.s("voice")]
        if (voice != null) generation.put("speechConfig", JSONObject().put("voiceConfig",
            JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice))))
        val s = JSONObject().put("model", "models/" + cfg.s("model").ifBlank { "gemini-4-live-translate" })
            .put("generationConfig", generation)
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
            .put("sessionResumption", JSONObject().apply { handle?.let { put("handle", it) } })
            .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
        val extra = listOf("الأسلوب" to "style")
            .filter { cfg.s(it.second).isNotBlank() }
            .joinToString(" ") { "${it.first}: ${cfg.s(it.second)}." }
        if (extra.isNotEmpty()) s.put("systemInstruction",
            JSONObject().put("parts", JSONArray().put(JSONObject().put("text", extra))))
        return JSONObject().put("setup", s).toString()
    }

    private fun handle(socket: WebSocket, text: String) {
        if (socket !== ws || closed) return
        val m = runCatching { JSONObject(text) }.getOrNull() ?: return
        if (m.has("setupComplete")) {
            synchronized(pending) {
                pending.drain().forEach { transmit(socket, it, it.size) }
                ready = true
            }
            retries = 0; resuming = false; Captions.status.value = "✓"
        }
        m.optJSONObject("sessionResumptionUpdate")?.let { u ->
            val next = u.optString("newHandle")
            if (u.optBoolean("resumable") && next.isNotEmpty()) handle = next
        }
        if (m.has("goAway")) { ready = false; ws = null; socket.close(1000, null); connect(); return }
        val c = m.optJSONObject("serverContent") ?: return
        c.optJSONObject("inputTranscription")?.optString("text")?.let { add(it, "") }
        c.optJSONObject("outputTranscription")?.optString("text")?.let { add("", it) }
        val parts = c.optJSONObject("modelTurn")?.optJSONArray("parts")
        if (parts != null && cfg.b("dub", false)) for (i in 0 until parts.length()) {
            val data = parts.getJSONObject(i).optJSONObject("inlineData")?.optString("data") ?: continue
            play(Base64.decode(data, Base64.DEFAULT))
        }
        if (c.optBoolean("turnComplete")) current = System.nanoTime()
    }

    private fun add(o: String, t: String) {
        Captions.listener?.invoke(o, t)
        val id = current
        var done = false
        Captions.lines.update { all ->
            val old = all.lastOrNull { it.id == id } ?: Line(id)
            val new = old.copy(original = old.original + o, translated = old.translated + t)
            done = new.translated.length > 80 && new.translated.trimEnd().lastOrNull() in listOf('.', '!', '?', '؟', '。')
            (all.filter { it.id != id } + new).takeLast(1000)
        }
        if (done) current = System.nanoTime()
    }

    // USAGE_ASSISTANT is not captured, so the dubbing does not loop back.
    @Synchronized private fun play(pcm: ByteArray) {
        if (closed) return
        val track = player ?: AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(24000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(96000).build().also { it.play(); player = it }
        track.write(pcm, 0, pcm.size, AudioTrack.WRITE_NON_BLOCKING)
    }

    fun send(b: ByteArray, n: Int) {
        if (Captions.paused || closed) return
        synchronized(pending) {
            val socket = ws
            if (socket == null || !ready) pending.add(b.copyOf(n))
            else if (socket.queueSize() < 1_000_000) transmit(socket, b, n)
        }
    }

    private fun transmit(socket: WebSocket, b: ByteArray, n: Int) {
        val audio = JSONObject().put("data", Base64.encodeToString(b, 0, n, Base64.NO_WRAP))
            .put("mimeType", "audio/pcm;rate=16000")
        socket.send(JSONObject().put("realtimeInput", JSONObject().put("audio", audio)).toString())
    }

    private fun retry(why: String) {
        ready = false; ws = null
        if (closed) return
        // A rejected resume handle must not trap us: the next try starts a new session.
        if (resuming) { handle = null; resuming = false }
        Captions.status.value = why.replace(cfg.s("key"), "***")
        main.postDelayed({ connect() }, minOf(30_000L, 1000L shl minOf(retries++, 5)))
    }

    fun reconnect() {
        ready = false; retries = 0
        val old = ws; ws = null
        old?.close(1000, null)
        main.removeCallbacksAndMessages(null)
        connect()
    }

    @Synchronized fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
        ws?.close(1000, null)
        player?.release(); player = null
    }
}

private fun liveRequest(key: String) = Request.Builder().url(
    "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage." +
        "v1beta.GenerativeService.BidiGenerateContent?key=" + android.net.Uri.encode(key)
).build()

/** Opens a real session with the current settings and reports the outcome once. */
fun checkKey(cfg: Cfg, result: (String) -> Unit) {
    val key = cfg.s("key")
    if (key.isBlank()) return result("✗ أدخل المفتاح أولاً")
    val main = Handler(Looper.getMainLooper())
    var done = false
    fun finish(socket: WebSocket, message: String) {
        main.post {
            if (!done) { done = true; result(message.replace(key, "***")); socket.cancel() }
        }
    }
    val setup = Translator(cfg).setup()
    val socket = http.newWebSocket(liveRequest(key), object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(setup) }
        override fun onMessage(webSocket: WebSocket, text: String) {
            if ("setupComplete" in text) finish(webSocket, "✓ شغّال: المفتاح والنموذج مقبولان")
            else finish(webSocket, "✗ رد غير متوقع: " + text.take(300))
        }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) { onMessage(webSocket, bytes.utf8()) }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) =
            finish(webSocket, "✗ ما يشتغل ($code): $reason")
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
            finish(webSocket, "✗ فشل الاتصال: ${response?.code ?: ""} ${t.message}")
    })
    main.postDelayed({ finish(socket, "✗ انتهت المهلة، تأكد من الإنترنت") }, 15_000)
}
