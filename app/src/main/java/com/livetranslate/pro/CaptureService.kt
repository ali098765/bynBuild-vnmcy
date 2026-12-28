package com.livetranslate.pro

import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import android.os.PowerManager
import android.net.ConnectivityManager
import android.net.Network
import com.faqxd.livesub.android.service.CaptionOverlayView
import com.faqxd.livesub.android.data.AppSettings
import com.faqxd.livesub.android.data.CaptionMode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.log10
import kotlin.math.sqrt

class CaptureService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var projection: MediaProjection? = null
    private val records = mutableListOf<AudioRecord>()

    private val translators = mutableListOf<Translator>()
    private var overlay: CaptionOverlayView? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == STOP) { stopSelf(); return START_NOT_STICKY }
        if (Bus.running.value) return START_NOT_STICKY
        val s = Bus.settings.value
        try {
            var type = 0
            if (s.source != Source.MEDIA) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (s.source != Source.MIC) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            startForeground(1, notification(), type)
            Bus.failed.value = false
            Bus.mediaRing.clear(); Bus.micRing.clear()
            if (s.source != Source.MIC) {
                val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(
                    intent.getIntExtra("code", 0),
                    intent.getParcelableExtra("data", Intent::class.java)!!
                )!!
                p.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() = stopSelf()
                }, null)
                projection = p
                val config = AudioPlaybackCaptureConfiguration.Builder(p)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                val r = AudioRecord.Builder().setAudioFormat(format)
                    .setBufferSizeInBytes(12800)
                    .setAudioPlaybackCaptureConfig(config).build()
                read(r, Bus.mediaLevel, Bus.mediaRing)
            }
            if (s.source != Source.MEDIA) {
                val echo = needsEcho(s.source) && AcousticEchoCanceler.isAvailable()
                val r = AudioRecord.Builder().setAudioFormat(format)
                    .setBufferSizeInBytes(12800)
                    .setAudioSource(
                        if (echo) MediaRecorder.AudioSource.VOICE_COMMUNICATION
                        else MediaRecorder.AudioSource.VOICE_RECOGNITION
                    ).build()
                if (echo) AcousticEchoCanceler.create(r.audioSessionId)?.enabled = true
                read(r, Bus.micLevel, Bus.micRing)
            }
            Bus.running.value = true
            stayAwake()
            watchNetwork()
            showOverlay()
        } catch (e: Exception) {
            Bus.failed.value = true
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun showOverlay() {
        if (!android.provider.Settings.canDrawOverlays(this)) return
        val s = AppSettings(this)
        lateinit var view: CaptionOverlayView
        view = CaptionOverlayView(this, s, object : CaptionOverlayView.Callbacks {
            override fun onToggleClicked() {
                Captions.paused = !Captions.paused
                view.setRunningState(!Captions.paused)
            }
            override fun onClearClicked() { view.clear(); Captions.lines.value = emptyList() }
            override fun onSettingsClicked() {
                startActivity(Intent(this@CaptureService, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            override fun onCloseClicked() { stopSelf() }
            override fun onToggleDirectionClicked() {
                val next = if (s.normalizedTargetLanguage == "ar") "en" else "ar"
                Cfg(this@CaptureService).put("lang", next)
                view.clear()
                view.refreshDirection(s); view.applyStyle()
                translators.forEach { it.reconnect() }
            }
            override fun onCaptionModeClicked() {
                s.captionMode = CaptionMode.values()[(s.captionMode.ordinal + 1) % 3]
                s.saveMode()
                view.updateSettings(s); view.applyStyle()
            }
            override fun onClickThroughChanged(enabled: Boolean) {}
            override fun onExportClicked() {
                val text = Captions.lines.value.joinToString("\n\n") { "${it.original}\n${it.translated}" }
                val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                startActivity(Intent.createChooser(share, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        })
        view.attach()
        view.refreshDirection(s)
        view.applyStyle()
        view.setRunningState(true)
        overlay = view
        Captions.listener = { o, t -> main.post { overlay?.setInput(o); overlay?.setOutput(t) } }
        scope.launch(Dispatchers.Main) {
            Captions.status.collect {
                val kind = when (it) {
                    "✓" -> CaptionOverlayView.StatusKind.CONNECTED
                    "…" -> CaptionOverlayView.StatusKind.CONNECTING
                    else -> CaptionOverlayView.StatusKind.ERROR
                }
                overlay?.setStatus(if (it == "✓") "Live" else it, kind)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.onScreenChanged()
    }

    private val format = AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setSampleRate(16000)
        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
        .build()

    /** Echo cancelling only helps when the phone's own speaker is playing something. */
    private fun needsEcho(source: Source): Boolean {
        val am = getSystemService(AudioManager::class.java)
        val headphones = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type in listOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
        return !headphones && (source == Source.BOTH || am.isMusicActive || Cfg(this).b("dub", false))
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var network: ConnectivityManager.NetworkCallback? = null

    @SuppressLint("WakelockTimeout")
    private fun stayAwake() {
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "f:listen").apply { acquire() }
    }

    /** Reconnects at once when the internet comes back or changes (Wi-Fi/mobile). */
    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java)
        var last: Network? = cm.activeNetwork
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                if (n != last) { last = n; translators.forEach { it.reconnect() } }
            }
            override fun onLost(n: Network) { last = null }
        }
        cm.registerDefaultNetworkCallback(callback, main)
        network = callback
    }

    /** Reads 100 ms chunks (3200 bytes). */
    private fun read(r: AudioRecord, level: MutableStateFlow<Float>, ring: Ring) {
        check(r.state == AudioRecord.STATE_INITIALIZED)
        records += r
        r.startRecording()
        val translator = Translator(Cfg(this)).also { translators += it; it.connect() }
        scope.launch {
            val b = ByteArray(3200)
            val enhancer = SpeechEnhancer(16_000)
            try {
                while (isActive) {
                    val n = r.read(b, 0, b.size)
                    if (n < 0) { Bus.failed.value = true; stopSelf(); break }
                    enhancer.process(b.copyOf(n)).copyInto(b)
                    var sum = 0.0
                    var i = 0
                    while (i + 1 < n) {
                        val v = ((b[i + 1].toInt() shl 8) or (b[i].toInt() and 255)).toShort()
                        sum += v.toDouble() * v
                        i += 2
                    }
                    val rms = sqrt(sum / maxOf(1, n / 2)) / 32768
                    // -70 dBFS..0 so that whispers stay visible
                    level.value = ((20 * log10(rms + 1e-9) + 70) / 70).toFloat().coerceIn(0f, 1f)
                    ring.add(b, n)
                    translator.send(b, n)
                }
            } finally {
                r.release()
                level.value = 0f
            }
        }
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("c", "Capture", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, CaptureService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, "c")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.listening))
            .addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        network?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        network = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        translators.forEach { it.close() }
        translators.clear()
        Captions.listener = null
        Captions.paused = false
        overlay?.detach()
        overlay = null
        records.forEach { runCatching { it.stop() } }
        records.clear()
        projection?.stop()
        getSystemService(AudioManager::class.java).clearCommunicationDevice()
        Bus.running.value = false
        super.onDestroy()
    }

    companion object { const val STOP = "stop" }
}
