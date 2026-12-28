package com.padhaiguru

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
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
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

const val MODEL = "gemini-3.5-flash-lite"

class MainActivity : ComponentActivity() {
    private var tts: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this) { s ->
            if (s == TextToSpeech.SUCCESS) tts?.language = Locale("hi", "IN")
        }
        val prefs = getSharedPreferences("pg", MODE_PRIVATE)
        setContent {
            MaterialTheme {
                Screen(
                    prefs,
                    { t, rate ->
                        tts?.setSpeechRate(rate)
                        val smooth = clean(t).replace(Regex("[।.,;:?!()\\[\\]\"]"), " ").replace(Regex("\\s+"), " ")
                        tts?.speak(smooth.take(3900), TextToSpeech.QUEUE_FLUSH, null, "x")
                    },
                    { tts?.stop() }
                )
            }
        }
    }

    override fun onDestroy() { tts?.shutdown(); super.onDestroy() }
}

fun clean(s: String): String = s.replace("*", "").replace("#", "").replace("_", " ").replace("`", "")

fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

fun updateStreak(p: SharedPreferences): Int {
    val t = today()
    val last = p.getString("lastDay", "") ?: ""
    var streak = p.getInt("streak", 0)
    if (last == t) return streak
    val y = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(System.currentTimeMillis() - 86400000L))
    streak = if (last == y) streak + 1 else 1
    p.edit().putString("lastDay", t).putInt("streak", streak).apply()
    return streak
}

fun loadHistory(p: SharedPreferences): JSONArray = try { JSONArray(p.getString("hist", "[]")) } catch (e: Exception) { JSONArray() }

fun saveHistory(p: SharedPreferences, title: String, body: String) {
    val arr = loadHistory(p)
    val out = JSONArray()
    out.put(JSONObject().put("d", today()).put("t", title).put("b", body))
    for (i in 0 until minOf(arr.length(), 29)) out.put(arr.get(i))
    p.edit().putString("hist", out.toString()).apply()
}

suspend fun askGemini(key: String, history: List<Pair<String, String>>): String = withContext(Dispatchers.IO) {
    try {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/" + MODEL + ":generateContent")
        val c = url.openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("x-goog-api-key", key.trim())
        c.connectTimeout = 15000
        c.readTimeout = 60000
        c.doOutput = true
        val arr = JSONArray()
        for ((role, text) in history) {
            val part = JSONObject().put("text", text)
            arr.put(JSONObject().put("role", role).put("parts", JSONArray().put(part)))
        }
        val body = JSONObject().put("contents", arr).toString()
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        val stream = if (code == 200) c.inputStream else c.errorStream
        val txt = stream.bufferedReader().readText()
        if (code != 200) return@withContext "एरर " + code + ": " + txt.take(300)
        JSONObject(txt).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
    } catch (e: Exception) {
        "गड़बड़: " + e.toString().take(200)
    }
}

val TEACHER = "तुम एक प्यारे, धैर्य वाले टीचर हो। UPSC और सरकारी परीक्षा के छात्र से आमने सामने बात कर रहे हो। बहुत आसान हिंदी में बोलो। कोई स्टार, हैश या मार्कडाउन मत लिखना, सिर्फ़ सादा वाक्य। जवाब छोटे रखो। पाठ को कहानी की तरह समझाओ, कठिन शब्द का मतलब और उदाहरण दो।"

@Composable
fun Screen(prefs: SharedPreferences, speak: (String, Float) -> Unit, stop: () -> Unit) {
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
    var rate by remember { mutableStateOf(0.9f) }
    var streak by remember { mutableStateOf(prefs.getInt("streak", 0)) }
    var showHist by remember { mutableStateOf(false) }
    var weak by remember { mutableStateOf(prefs.getString("weak", "") ?: "") }

    fun send(userText: String) {
        if (key.isBlank()) { shown = "पहले ऊपर जेमिनी की कुंजी डालो।"; return }
        scope.launch {
            busy = true
            chat.add("user" to userText)
            val reply = askGemini(key, chat.toList())
            chat.add("model" to reply)
            shown = reply
            busy = false
            speak(reply, rate)
        }
    }

    fun readImage(uri: Uri) {
        if (key.isBlank()) { shown = "पहले ऊपर जेमिनी की कुंजी डालो।"; return }
        scope.launch {
            busy = true
            shown = ""
            try {
                val img = InputImage.fromFilePath(ctx, uri)
                val rec = TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
                val text = withTimeout(30000) { rec.process(img).await().text }
                if (text.isBlank()) {
                    shown = "फ़ोटो में लिखावट नहीं मिली। साफ़ और पास से फ़ोटो लो।"
                } else {
                    page = text
                    chat.clear()
                    testing = false
                    chat.add("user" to (TEACHER + "\n\nये पाठ है:\n" + page + "\n\nपहले छोटा सारांश दो, फिर एक एक लाइन कहानी की तरह समझाओ।"))
                    val reply = askGemini(key, chat.toList())
                    chat.add("model" to reply)
                    shown = reply
                    saveHistory(prefs, page.take(40).replace("\n", " "), reply)
                    streak = updateStreak(prefs)
                }
            } catch (e: Exception) {
                shown = "फ़ोटो पढ़ नहीं पाया: " + e.toString().take(150)
            }
            busy = false
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { u: Uri? ->
        if (u != null) readImage(u)
    }
    val cam = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) camUri?.let { readImage(it) }
    }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            val said = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!said.isNullOrBlank()) {
                if (testing) send("मेरा जवाब: " + said + "\nबताओ सही है या गलत, गलती कहाँ है, सही जवाब क्या है। फिर अगला सवाल पूछो।")
                else send("छात्र बोला: " + said + "\nइसका आसान हिंदी में जवाब दो।")
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("पढ़ाई गुरु", style = MaterialTheme.typography.headlineMedium)
        Text("लगातार पढ़ाई: " + streak + " दिन")
        OutlinedTextField(
            key, { key = it; prefs.edit().putString("key", it).apply() },
            label = { Text("जेमिनी की कुंजी") }, modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({
                val f = File(ctx.cacheDir, "page.jpg")
                f.createNewFile()
                val u = FileProvider.getUriForFile(ctx, ctx.packageName + ".fp", f)
                camUri = u
                cam.launch(u)
            }) { Text("कैमरा") }
            Button({ pick.launch("image/*") }) { Text("गैलरी") }
            OutlinedButton({ showHist = !showHist }) { Text("पुराने पन्ने") }
        }
        if (showHist) {
            val h = loadHistory(prefs)
            if (h.length() == 0) Text("अभी कोई पन्ना सेव नहीं है।")
            for (i in 0 until h.length()) {
                val o = h.getJSONObject(i)
                OutlinedButton({ shown = o.getString("b"); showHist = false }, Modifier.fillMaxWidth()) {
                    Text(o.getString("d") + "  " + o.getString("t"))
                }
            }
        }
        if (busy) CircularProgressIndicator()
        if (shown.isNotBlank()) {
            Text(clean(shown))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ speak(shown, rate) }) { Text("सुनो") }
                OutlinedButton({ stop() }) { Text("रुको") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ rate = (rate - 0.1f).coerceAtLeast(0.5f) }) { Text("धीरे") }
                OutlinedButton({ rate = (rate + 0.1f).coerceAtMost(1.6f) }) { Text("तेज़") }
            }
        }
        Button({
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            mic.launch(i)
        }, Modifier.fillMaxWidth()) { Text("माइक दबाकर बोलो") }
        OutlinedTextField(
            input, { input = it },
            label = { Text("या यहाँ लिखो") }, modifier = Modifier.fillMaxWidth()
        )
        Button({
            val t = input
            input = ""
            if (t.isNotBlank()) {
                if (testing) send("मेरा जवाब: " + t + "\nबताओ सही है या गलत, गलती कहाँ है, सही जवाब क्या है। फिर अगला सवाल पूछो।")
                else send("छात्र का सवाल: " + t + "\nइसे उदाहरण के साथ बहुत आसान हिंदी में समझाओ।")
            }
        }, Modifier.fillMaxWidth()) { Text("भेजो") }
        Button({
            testing = true
            val extra = if (weak.isNotBlank()) " पहले इन कमज़ोर विषयों में से पूछो: " + weak + "।" else ""
            send("अब मेरा टेस्ट लो। इसी बातचीत के विषय से सिर्फ़ एक सवाल पूछो और रुक जाओ। जवाब का इंतज़ार करो। जवाब मत बताना।" + extra)
        }, Modifier.fillMaxWidth()) { Text("मेरा टेस्ट लो") }
        OutlinedButton({
            testing = false
            scope.launch {
                if (key.isBlank()) { shown = "पहले ऊपर जेमिनी की कुंजी डालो।"; return@launch }
                busy = true
                chat.add("user" to "टेस्ट बंद। मेरे सारे जवाबों को देखकर बताओ मैंने कहाँ कहाँ गलती की और क्या दोबारा पढ़ना चाहिए। आख़िर में एक अलग लाइन में सिर्फ़ ये लिखो: कमज़ोर: और उसके बाद कॉमा से अलग किए दो या तीन विषय।")
                val reply = askGemini(key, chat.toList())
                chat.add("model" to reply)
                val idx = reply.lastIndexOf("कमज़ोर:")
                if (idx >= 0) {
                    weak = reply.substring(idx + 7).trim().take(120)
                    prefs.edit().putString("weak", weak).apply()
                    shown = reply.substring(0, idx).trim()
                } else shown = reply
                busy = false
                speak(shown, rate)
            }
        }, Modifier.fillMaxWidth()) { Text("टेस्ट खत्म, मेरी गलतियाँ बताओ") }
        if (weak.isNotBlank()) Text("याद रखा: " + weak)
    }
}
