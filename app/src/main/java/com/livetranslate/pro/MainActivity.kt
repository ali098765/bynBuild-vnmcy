package com.livetranslate.pro

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    private val projectionRequest = registerForActivityResult(StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) start(it.resultCode, it.data) else Bus.failed.value = true
    }
    private val permissions = registerForActivityResult(RequestMultiplePermissions()) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            Bus.failed.value = true
        else if (Bus.settings.value.source == Source.MIC) start(0, null)
        else projectionRequest.launch(
            getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent()
        )
    }

    private fun start(code: Int, data: Intent?) {
        startForegroundService(
            Intent(this, CaptureService::class.java).putExtra("code", code).putExtra("data", data)
        )
    }

    private fun save(s: Settings) {
        Bus.settings.value = s
        getPreferences(MODE_PRIVATE).edit()
            .putString("src2", s.source.name).apply()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val p = getPreferences(MODE_PRIVATE)
        if (!Bus.running.value) Bus.settings.value = Settings(
            Source.valueOf(p.getString("src2", "MEDIA")!!)
        )
        setContent { MaterialTheme(darkColorScheme()) { Surface(Modifier.fillMaxSize()) { Screen() } } }
    }

    @Composable
    private fun Screen() {
        val s by Bus.settings.collectAsState()
        val running by Bus.running.collectAsState()
        val failed by Bus.failed.collectAsState()
        val media by Bus.mediaLevel.collectAsState()
        val mic by Bus.micLevel.collectAsState()
        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Source.entries.zip(listOf(R.string.media, R.string.mic, R.string.both)).forEach { (src, name) ->
                FilterChip(s.source == src, { save(s.copy(source = src)) },
                    { Text(stringResource(name)) }, enabled = !running)
            }
            Text(stringResource(R.string.media))
            LinearProgressIndicator({ media }, Modifier.fillMaxWidth())
            Text(stringResource(R.string.mic))
            LinearProgressIndicator({ mic }, Modifier.fillMaxWidth())
            Text(stringResource(R.string.consent))
            if (failed) Text(stringResource(R.string.error), color = MaterialTheme.colorScheme.error)
            Button({
                if (running) stopService(Intent(this@MainActivity, CaptureService::class.java))
                else {
                    Bus.failed.value = false
                    if (!android.provider.Settings.canDrawOverlays(this@MainActivity)) {
                        startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            android.net.Uri.parse("package:$packageName")))
                        return@Button
                    }
                    permissions.launch(arrayOf(
                        Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS
                    ))
                }
            }, Modifier.fillMaxWidth()) {
                Text(stringResource(if (running) R.string.stop else R.string.start))
            }
            Panel(running)
            if (!running) {
                TextButton({ save(Settings()) }) { Text(stringResource(R.string.reset)) }
            }
        }
    }
}
