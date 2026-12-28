package com.livetranslate.pro

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

@Composable
fun Panel(running: Boolean) {
    val context = LocalContext.current
    val cfg = remember { Cfg(context) }
    var version by remember { mutableIntStateOf(0) }
    val lines by Captions.lines.collectAsState()
    val status by Captions.status.collectAsState()
    fun put(k: String, v: Any) { cfg.put(k, v); version++ }
    key(version) {
        Column {
            Text(status)
            var apiKey by remember { mutableStateOf(cfg.s("key")) }
            var result by remember { mutableStateOf("") }
            OutlinedTextField(apiKey, { apiKey = it.trim(); cfg.put("key", apiKey); result = "" },
                Modifier.fillMaxWidth(), label = { Text("مفتاح Gemini API") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), enabled = !running)
            Button({ result = "جارٍ الفحص…"; checkKey(cfg) { result = it } }, enabled = !running) {
                Text("فحص المفتاح")
            }
            Text(result)
            listOf("model" to "النموذج / Model", "lang" to "لغة الترجمة / Target (ar, en, tr…)",
                "style" to "الأسلوب / Style"
            ).forEach { (k, label) ->
                val d = when (k) { "model" -> "gemini-4-live-translate"; "lang" -> "ar"; else -> "" }
                var text by remember { mutableStateOf(cfg.s(k, d)) }
                OutlinedTextField(text, { text = it; cfg.put(k, it.trim()) }, Modifier.fillMaxWidth(),
                    label = { Text(label) }, enabled = !running)
            }
            Row {
                Text("دبلجة صوتية / Dubbing", Modifier.weight(1f))
                Switch(cfg.b("dub", false), { put("dub", it) }, enabled = !running)
            }
            Text("صوت الدبلجة")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("female" to "بنت", "male" to "شاب", "both" to "الاثنين").forEach { (k, label) ->
                    FilterChip(cfg.s("voice", "both") == k, { put("voice", k) }, { Text(label) }, enabled = !running)
                }
            }
            lines.takeLast(20).forEach { Text("${it.original}\n${it.translated}\n") }
        }
    }
}
