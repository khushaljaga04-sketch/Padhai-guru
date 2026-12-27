package com.padhaiguru

import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class MainActivity : ComponentActivity() {
    private var tts: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this) { s ->
            if (s == TextToSpeech.SUCCESS) tts?.language = Locale("hi", "IN")
        }
        val prefs = getSharedPreferences("pg", MODE_PRIVATE)
        setContent {
            MaterialTheme { Screen(prefs, { tts?.speak(it.take(3900), TextToSpeech.QUEUE_FLUSH, null, "x") }, { tts?.stop() }) }
        }
    }

    override fun onDestroy() { tts?.shutdown(); super.onDestroy() }
}

suspend fun askGemini(key: String, prompt: String): String = withContext(Dispatchers.IO) {
    try {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent")
        val c = url.openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("x-goog-api-key", key.trim())
        c.doOutput = true
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
        c.outputStream.write(body.toString().toByteArray())
        val txt = (if (c.responseCode == 200) c.inputStream else c.errorStream).bufferedReader().readText()
        if (c.responseCode != 200) return@withContext "एरर " + c.responseCode + ": " + txt.take(300)
        JSONObject(txt).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
    } catch (e: Exception) { "इंटरनेट नहीं है या कुछ गड़बड़ हुई।" }
}

val TEACHER = "तुम एक प्यारे टीचर हो। UPSC और सरकारी परीक्षा के छात्र को नीचे का पाठ बहुत आसान हिंदी में समझाओ। पहले छोटा सारांश दो। फिर एक एक लाइन कहानी की तरह समझाओ, जैसे घटना आँखों के सामने हो रही हो। कठिन शब्द का मतलब और उदाहरण दो। अंत में याद रखने की तीन ट्रिक दो।"

@Composable
fun Screen(prefs: android.content.SharedPreferences, speak: (String) -> Unit, stop: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf(prefs.getString("key", "") ?: "") }
    var page by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    var doubt by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) scope.launch {
            busy = true
            try {
                val img = InputImage.fromFilePath(ctx, uri)
                val rec = com.google.mlkit.vision.text.TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
                page = rec.process(img).await().text
                answer = if (key.isBlank()) "पहले ऊपर जेमिनी की कुंजी डालो।" else askGemini(key, TEACHER + "\n\nपाठ:\n" + page)
            } catch (e: Exception) { answer = "फ़ोटो पढ़ नहीं पाया।" }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("पढ़ाई गुरु", style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(key, { key = it; prefs.edit().putString("key", it).apply() }, label = { Text("जेमिनी की कुंजी") }, modifier = Modifier.fillMaxWidth())
        Button({ pick.launch("image/*") }, Modifier.fillMaxWidth()) { Text("पन्ने की फ़ोटो चुनो") }
        if (busy) CircularProgressIndicator()
        if (answer.isNotBlank()) {
            Text(answer)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ speak(answer) }) { Text("सुनो") }
                OutlinedButton({ stop() }) { Text("रुको") }
            }
            OutlinedTextField(doubt, { doubt = it }, label = { Text("अपना डाउट पूछो") }, modifier = Modifier.fillMaxWidth())
            Button({
                scope.launch {
                    busy = true
                    answer = askGemini(key, TEACHER + "\n\nपाठ:\n" + page + "\n\nछात्र का डाउट: " + doubt + "\nइसे उदाहरण के साथ बहुत आसान हिंदी में समझाओ।")
                    busy = false
                }
            }) { Text("डाउट समझाओ") }
            Button({
                scope.launch {
                    busy = true
                    answer = askGemini(key, "इस पाठ से UPSC स्तर के 5 सवाल पूछो, एक एक करके, और अंत में उनके जवाब दो।\n\n" + page)
                    busy = false
                }
            }) { Text("मेरा टेस्ट लो") }
        }
    }
}
