package com.padhaiguru

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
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
import androidx.core.content.FileProvider
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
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
            MaterialTheme { Screen(prefs, { tts?.speak(clean(it).take(3900), TextToSpeech.QUEUE_FLUSH, null, "x") }, { tts?.stop() }) }
        }
    }

    override fun onDestroy() { tts?.shutdown(); super.onDestroy() }
}

fun clean(s: String): String = s.replace("*", "").replace("#", "").replace("_", " ").replace("`", "")

suspend fun askGemini(key: String, history: List<Pair<String, String>>): String = withContext(Dispatchers.IO) {
    try {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent")
        val c = url.openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("x-goog-api-key", key.trim())
        c.connectTimeout = 15000; c.readTimeout = 60000
        c.doOutput = true
        val arr = JSONArray()
        for ((role, text) in history) {
            arr.put(JSONObject().put("role", role).put("parts", JSONArray().put(JSONObject().put("text", text))))
        }
        c.outputStream.write(JSONObject().put("contents", arr).toString().toByteArray())
        val txt = (if (c.responseCode == 200) c.inputStream else c.errorStream).bufferedReader().readText()
        if (c.responseCode != 200) return@withContext "एरर " + c.responseCode + ": " + txt.take(300)
        JSONObject(txt).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
    } catch (e: Exception) { "इंटरनेट नहीं है या कुछ गड़बड़ हुई।" }
}

val TEACHER = "तुम एक प्यारे, धैर्य वाले टीचर हो। UPSC और सरकारी परीक्षा के छात्र से आमने सामने बात कर रहे हो। बहुत आसान हिंदी में बोलो। कोई स्टार, हैश या मार्कडाउन मत लिखना, सिर्फ़ सादा वाक्य। जवाब छोटे रखो। पाठ को कहानी की तरह समझाओ, कठिन शब्द का मतलब और उदाहरण दो।"

@Composable
fun Screen(prefs: android.content.SharedPreferences, speak: (String) -> Unit, stop: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf(prefs.getString("key", "") ?: "") }
    var page by remember { mutableStateOf("") }
    val chat = remember { mutableStateListOf<Pair<String, String>>() }
    var shown by remember { mutableStateOf("") }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var camUri by remember { mutableStateOf<Uri?>(null) }

    fun send(userText: String, auto: Boolean = true) {
        if (key.isBlank()) { shown = "पहले ऊपर जेमिनी की कुंजी डालो।"; return }
        scope.launch {
            busy = true
            chat.add("user" to userText)
            val reply = askGemini(key, chat.toList())
            chat.add("model" to reply)
            shown = reply
            busy = false
            if (auto) speak(reply)
        }
    }

    fun readImage(uri: Uri) {
        scope.launch {
            busy = true
            try {
                val img = InputImage.fromFilePath(ctx, uri)
                val rec = com.google.mlkit.vision.text.TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
                page = withTimeout(30000) { rec.process(img).await().text }
                if (page.isBlank()) { shown = "फ़ोटो में लिखावट नहीं मिली। साफ़ और पास से फ़ोटो लो।"; busy = false; return@launch }
                chat.clear(); testing = false
                chat.add("user" to (TEACHER + "\n\nये पाठ है:\n" + page + "\n\nपहले छोटा सारांश दो, फिर एक एक लाइन कहानी की तरह समझाओ।"))
                val reply = askGemini(key, chat.toList())
                chat.add("model" to reply); shown = reply
            } catch (e: Exception) { shown = "फ़ोटो पढ़ नहीं पाया।" }
            busy = false
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { u: Uri? -> if (u != null) readImage(u) }
    val cam = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) camUri?.let { readImage(it) } }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            val said = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!said.isNullOrBlank()) {
                val prefix = if (testing) "मेरा जवाब: " else "छात्र बोला: "
                val tail = if (testing) "\nबताओ सही है या गलत, गलती कहाँ है, सही जवाब क्या है। फिर अगला सवाल पूछो।" else "\nइसका आसान हिंदी में जवाब दो।"
                send(prefix + said + tail)
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("पढ़ाई गुरु", style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(key, { key = it; prefs.edit().putString("key", it).apply() }, label = { Text("जेमिनी की कुंजी") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({
                val f = File(ctx.cacheDir, "page.jpg"); f.createNewFile()
                val u = FileProvider.getUriForFile(ctx, ctx.packageName + ".fp", f)
                camUri = u; cam.launch(u)
            }) { Text("कैमरा") }
            Button({ pick.launch("image/*") }) { Text("गैलरी") }
        }
        if (busy) CircularProgressIndicator()
        if (shown.isNotBlank()) {
            Text(clean(shown))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ speak(shown) }) { Text("सुनो") }
                OutlinedButton({ stop() }) { Text("रुको") }
            }
        }
        run {
            Button({
                val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                mic.launch(i)
            }, Modifier.fillMaxWidth()) { Text("माइक दबाकर बोलो") }
            OutlinedTextField(input, { input = it }, label = { Text("या यहाँ लिखो") }, modifier = Modifier.fillMaxWidth())
            Button({
                val t = input; input = ""
                if (testing) send("मेरा जवाब: " + t + "\nबताओ सही है या गलत, गलती कहाँ है, सही जवाब क्या है। फिर अगला सवाल पूछो।")
                else send("छात्र का डाउट: " + t + "\nइसे उदाहरण के साथ बहुत आसान हिंदी में समझाओ।")
            }, Modifier.fillMaxWidth()) { Text("भेजो") }
            Button({
                testing = true
                send("अब मेरा टेस्ट लो। इसी पाठ से सिर्फ़ एक सवाल पूछो और रुक जाओ। जवाब का इंतज़ार करो। जवाब मत बताना।")
            }, Modifier.fillMaxWidth()) { Text("मेरा टेस्ट लो") }
            OutlinedButton({
                testing = false
                send("टेस्ट बंद। पिछले जवाबों के हिसाब से बताओ मैंने कहाँ कहाँ गलती की और क्या दोबारा पढ़ना चाहिए।")
            }, Modifier.fillMaxWidth()) { Text("टेस्ट खत्म, मेरी गलतियाँ बताओ") }
        }
    }
}
