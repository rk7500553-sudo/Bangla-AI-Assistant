package com.banglaai.assistant

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.provider.AlarmClock
import android.speech.RecognitionListener
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.text.SimpleDateFormat
import java.util.Date
import java.net.URL
import java.net.UnknownHostException
import java.util.Locale

data class ChatMessage(
    val text: String,
    val fromUser: Boolean,
    val isError: Boolean = false
)

class MainActivity : ComponentActivity() {

    private var tts: TextToSpeech? = null
    private var currentUtteranceId: String? = null
    private var pendingDone: (() -> Unit)? = null
    private var utteranceCounter = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    // অ্যাপ সামনে আছে কিনা (অন্য অ্যাপে গেলে ভয়েস শোনা সাময়িক থামে)
    private var inForeground by mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val result = tts?.setLanguage(Locale("bn", "BD"))
                if (result == TextToSpeech.LANG_MISSING_DATA ||
                    result == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    tts?.language = Locale("bn", "IN")
                }

                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}

                    override fun onDone(utteranceId: String?) {
                        finishUtterance(utteranceId)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        finishUtterance(utteranceId)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        finishUtterance(utteranceId)
                    }
                })
            }
        }

        setContent {
            AssistantScreen(
                speak = { text, flush, onDone -> speakText(text, flush, onDone) },
                stopSpeaking = { stopSpeakingNow() },
                appInForeground = inForeground
            )
        }
    }

    // শুধু সর্বশেষ বাক্যটা শেষ হলে callback চলবে
    private fun finishUtterance(utteranceId: String?) {
        runOnUiThread {
            if (utteranceId != null && utteranceId == currentUtteranceId) {
                val callback = pendingDone
                pendingDone = null
                currentUtteranceId = null
                callback?.invoke()
            }
        }
    }

    private fun speakText(text: String, flush: Boolean, onDone: () -> Unit) {
        val engine = tts

        // Markdown চিহ্ন, ইমোজি ইত্যাদি বাদ দিয়ে শুধু পড়ার মতো লেখা রাখা
        val clean = text
            .replace(Regex("[^\\p{L}\\p{N}\\p{M}\\s.,!?।:;()\\-\u200c\u200d]"), "")
            .take(3500)

        if (engine == null || clean.isBlank()) {
            onDone()
            return
        }

        utteranceCounter++
        val id = "utt_$utteranceCounter"
        currentUtteranceId = id
        pendingDone = onDone

        val mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val rc = engine.speak(clean, mode, null, id)

        if (rc == TextToSpeech.ERROR) {
            finishUtterance(id)
            return
        }

        // নিরাপত্তা: কোনো কারণে TTS শেষের সংকেত না দিলে যেন ভয়েস লুপ আটকে না যায়
        mainHandler.postDelayed({ finishUtterance(id) }, 4000L + clean.length * 140L)
    }

    private fun stopSpeakingNow() {
        pendingDone = null
        currentUtteranceId = null
        tts?.stop()
    }

    override fun onResume() {
        super.onResume()
        inForeground = true
    }

    override fun onPause() {
        inForeground = false
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}

// প্রথম মডেল ব্যস্ত বা না পাওয়া গেলে পরেরটায় নিজে থেকে চেষ্টা করবে
private val GEMINI_MODELS = listOf(
    "gemini-3.5-flash-lite",
    "gemini-3.8-flash",
    "gemini-3.6-flash"
)

private class GeminiException(val code: Int, message: String) : Exception(message)

private data class PhoneAction(val name: String, val args: JSONObject)

private data class GeminiReply(val text: String, val actions: List<PhoneAction>)

// ---------------- ফোন কন্ট্রোলের টুল তালিকা (Gemini-কে জানানো হয়) ----------------

private fun prop(type: String, description: String): JSONObject =
    JSONObject().put("type", type).put("description", description)

private fun fn(
    name: String,
    description: String,
    props: JSONObject,
    required: List<String>
): JSONObject =
    JSONObject()
        .put("name", name)
        .put("description", description)
        .put(
            "parameters",
            JSONObject()
                .put("type", "object")
                .put("properties", props)
                .put("required", JSONArray(required))
        )

private fun phoneTools(): JSONArray {
    val decls = JSONArray()

    decls.put(
        fn(
            "open_app",
            "Open an app installed on the phone.",
            JSONObject().put(
                "app_name",
                prop("string", "App name as shown on the phone launcher, usually English, e.g. YouTube, WhatsApp, Camera, Settings, Chrome.")
            ),
            listOf("app_name")
        )
    )

    decls.put(
        fn(
            "set_alarm",
            "Set an alarm at a time of day. It rings at the next occurrence of that time.",
            JSONObject()
                .put("hour", prop("integer", "Hour in 24-hour format, 0 to 23."))
                .put("minute", prop("integer", "Minute, 0 to 59."))
                .put("label", prop("string", "Optional alarm label.")),
            listOf("hour", "minute")
        )
    )

    decls.put(
        fn(
            "set_timer",
            "Start a countdown timer.",
            JSONObject()
                .put("seconds", prop("integer", "Timer length in seconds."))
                .put("label", prop("string", "Optional timer label.")),
            listOf("seconds")
        )
    )

    decls.put(
        fn(
            "dial_number",
            "Open the phone dialer with a number filled in. The user presses the call button.",
            JSONObject().put(
                "phone_number",
                prop("string", "Phone number with digits and optional leading +.")
            ),
            listOf("phone_number")
        )
    )

    decls.put(
        fn(
            "open_maps",
            "Search a place on the map, or start navigation to it.",
            JSONObject()
                .put("query", prop("string", "Place name or address."))
                .put("navigate", prop("boolean", "True to start turn-by-turn navigation, false to only show the place.")),
            listOf("query")
        )
    )

    decls.put(
        fn(
            "web_search",
            "Search the web in the browser.",
            JSONObject().put("query", prop("string", "Search text.")),
            listOf("query")
        )
    )

    decls.put(
        fn(
            "compose_sms",
            "Open the SMS app with a drafted message. The user presses send.",
            JSONObject()
                .put("phone_number", prop("string", "Recipient phone number."))
                .put("message", prop("string", "Message text.")),
            listOf("phone_number", "message")
        )
    )

    decls.put(
        fn(
            "compose_email",
            "Open the email app with a drafted email. The user presses send.",
            JSONObject()
                .put("to", prop("string", "Recipient email address, may be empty."))
                .put("subject", prop("string", "Email subject."))
                .put("body", prop("string", "Email body.")),
            listOf("subject", "body")
        )
    )

    return JSONArray().put(JSONObject().put("functionDeclarations", decls))
}

// ---------------- ফোনে কাজ চালানো ----------------

private fun cleanNumber(raw: String): String = raw.filter { it.isDigit() || it == '+' }

private fun openApp(context: Context, appName: String): String {
    val name = appName.trim()
    if (name.isBlank()) return "❌ কোন অ্যাপ খুলব তা বোঝা যায়নি।"

    val pm = context.packageManager
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val apps = pm.queryIntentActivities(launcher, 0)

    val match = apps.firstOrNull { it.loadLabel(pm).toString().equals(name, ignoreCase = true) }
        ?: apps.firstOrNull { it.loadLabel(pm).toString().contains(name, ignoreCase = true) }
        ?: return "❌ \"$name\" নামে কোনো অ্যাপ ফোনে পাওয়া যায়নি।"

    val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
        ?: return "❌ \"$name\" অ্যাপটা খোলা যায়নি।"

    context.startActivity(launch)
    return "✅ ${match.loadLabel(pm)} খোলা হচ্ছে।"
}

private fun executePhoneAction(context: Context, action: PhoneAction): String {
    val a = action.args

    return try {
        when (action.name) {

            "open_app" -> openApp(context, a.optString("app_name"))

            "set_alarm" -> {
                val hour = a.optInt("hour", -1)
                val minute = a.optInt("minute", 0)
                if (hour !in 0..23 || minute !in 0..59) {
                    "❌ অ্যালার্মের সময় বোঝা যায়নি।"
                } else {
                    val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                        putExtra(AlarmClock.EXTRA_HOUR, hour)
                        putExtra(AlarmClock.EXTRA_MINUTES, minute)
                        putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label"))
                        putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    }
                    context.startActivity(intent)
                    "⏰ অ্যালার্ম সেট হয়েছে: " + String.format(Locale.US, "%02d:%02d", hour, minute)
                }
            }

            "set_timer" -> {
                val seconds = a.optInt("seconds", 0)
                if (seconds !in 1..86400) {
                    "❌ টাইমারের সময় বোঝা যায়নি।"
                } else {
                    val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                        putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                        putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label"))
                        putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    }
                    context.startActivity(intent)
                    "⏱ টাইমার চালু হয়েছে: ${seconds / 60} মিনিট ${seconds % 60} সেকেন্ড"
                }
            }

            "dial_number" -> {
                val number = cleanNumber(a.optString("phone_number"))
                if (number.isBlank()) {
                    "❌ ফোন নম্বর পাওয়া যায়নি।"
                } else {
                    context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")))
                    "📞 ডায়ালারে $number নম্বর বসানো হয়েছে, কল বাটন চাপো।"
                }
            }

            "open_maps" -> {
                val query = a.optString("query").trim()
                if (query.isBlank()) {
                    "❌ কোন জায়গা খুঁজব তা বোঝা যায়নি।"
                } else {
                    val uri = if (a.optBoolean("navigate", false)) {
                        Uri.parse("google.navigation:q=" + Uri.encode(query))
                    } else {
                        Uri.parse("geo:0,0?q=" + Uri.encode(query))
                    }
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                    "🗺 ম্যাপে \"$query\" খোলা হচ্ছে।"
                }
            }

            "web_search" -> {
                val query = a.optString("query").trim()
                if (query.isBlank()) {
                    "❌ কী সার্চ করব তা বোঝা যায়নি।"
                } else {
                    val uri = Uri.parse("https://www.google.com/search?q=" + Uri.encode(query))
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                    "🔍 \"$query\" সার্চ করা হচ্ছে।"
                }
            }

            "compose_sms" -> {
                val number = cleanNumber(a.optString("phone_number"))
                if (number.isBlank()) {
                    "❌ ফোন নম্বর পাওয়া যায়নি।"
                } else {
                    val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number")).apply {
                        putExtra("sms_body", a.optString("message"))
                    }
                    context.startActivity(intent)
                    "💬 SMS লেখা হয়েছে, পাঠাতে সেন্ড বাটন চাপো।"
                }
            }

            "compose_email" -> {
                val to = a.optString("to").trim()
                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
                    if (to.isNotBlank()) putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
                    putExtra(Intent.EXTRA_SUBJECT, a.optString("subject"))
                    putExtra(Intent.EXTRA_TEXT, a.optString("body"))
                }
                context.startActivity(intent)
                "✉️ ইমেইল লেখা হয়েছে, পাঠাতে সেন্ড বাটন চাপো।"
            }

            else -> "❌ এই কাজটা এখনও করতে পারি না।"
        }
    } catch (e: ActivityNotFoundException) {
        "❌ এই কাজের জন্য ফোনে উপযুক্ত অ্যাপ পাওয়া যায়নি।"
    } catch (e: Exception) {
        "❌ কাজটা করা যায়নি: ${e.message ?: "অজানা সমস্যা"}"
    }
}

// ---------------- Gemini কল ----------------

private suspend fun askGemini(history: List<ChatMessage>, voiceMode: Boolean): GeminiReply {

    val apiKey = BuildConfig.GEMINI_API_KEY

    if (apiKey.isBlank()) {
        return GeminiReply(
            "Gemini API Key পাওয়া যায়নি। GitHub Secret (GEMINI_API_KEY) পরীক্ষা করো।",
            emptyList()
        )
    }

    var lastError: Exception? = null
    var firstRealError: GeminiException? = null

    for (model in GEMINI_MODELS) {
        for (attempt in 1..2) {
            try {
                return try {
                    callGemini(model, apiKey, history, voiceMode, true)
                } catch (e: GeminiException) {
                    // thinking সেটিং না নিলে (400) সেটিং ছাড়া আবার চেষ্টা
                    if (e.code == 400) callGemini(model, apiKey, history, voiceMode, false)
                    else throw e
                }
            } catch (e: GeminiException) {
                lastError = e
                if (e.code != 404 && firstRealError == null) firstRealError = e
                when (e.code) {
                    // ব্যস্ত/সাময়িক সমস্যা: একই মডেলে একবার আবার, তারপর পরের মডেল
                    429, 500, 502, 503, 504 -> {
                        if (attempt == 1) delay(1500)
                    }
                    // মডেল পাওয়া যায়নি: সরাসরি পরের মডেল
                    404 -> break
                    // ভুল API Key বা ভুল অনুরোধ: আর চেষ্টা করে লাভ নেই
                    else -> throw e
                }
            } catch (e: UnknownHostException) {
                throw Exception("ইন্টারনেট সংযোগ নেই। সংযোগ পরীক্ষা করো।")
            } catch (e: IOException) {
                // টাইমআউট ইত্যাদি: পরের মডেলে চেষ্টা
                lastError = e
                break
            }
        }
    }

    val err: Exception? = firstRealError ?: lastError
    if (err is GeminiException) {
        throw Exception(
            when (err.code) {
                429 -> "এখন অনেক বেশি অনুরোধ হচ্ছে বা সীমা শেষ। কিছুক্ষণ পরে আবার চেষ্টা করো। (429)"
                404 -> "AI মডেল পাওয়া যায়নি। (404)"
                500, 502, 503, 504 -> "Gemini সার্ভার এখন ব্যস্ত। একটু পরে আবার চেষ্টা করো। (${err.code})"
                else -> "${err.message} (${err.code})"
            }
        )
    }
    throw err ?: Exception("অজানা সমস্যা হয়েছে।")
}

private suspend fun callGemini(
    model: String,
    apiKey: String,
    history: List<ChatMessage>,
    voiceMode: Boolean,
    fast: Boolean
): GeminiReply =
    withContext(Dispatchers.IO) {

        val url = URL(
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        )

        val connection = url.openConnection() as HttpURLConnection

        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 20000
            connection.readTimeout = 40000
            connection.doOutput = true

            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("x-goog-api-key", apiKey)

            val now = SimpleDateFormat("EEEE, d MMMM yyyy, HH:mm", Locale.ENGLISH).format(Date())

            val voiceHint = if (voiceMode) {
                "ব্যবহারকারী এখন ভয়েসে কথা বলছে। উত্তর ছোট (সর্বোচ্চ ২-৩ বাক্য) আর কথোপকথনের ঢঙে দেবে। কোনো কাজ করতে হলে এক বাক্যে জানাবে কী করছ।"
            } else {
                ""
            }

            val systemText = """
                তুমি একজন বুদ্ধিমান বাংলা AI Assistant।
                সবসময় সহজ, সুন্দর ও স্বাভাবিক বাংলায় উত্তর দেবে।
                ব্যবহারকারীর প্রশ্ন ভালোভাবে বুঝে সঠিক ও সহায়ক উত্তর দেবে।
                প্রয়োজন হলে ধাপে ধাপে বুঝিয়ে দেবে।
                ব্যবহারকারী ইংরেজিতে চাইলে ইংরেজিতে উত্তর দিতে পারবে।
                Markdown চিহ্ন (যেমন ** বা #) ব্যবহার করবে না, সাধারণ লেখায় উত্তর দেবে।
                ব্যবহারকারী ফোনের কোনো কাজ করতে বললে (অ্যাপ খোলা, অ্যালার্ম, টাইমার, কল, ম্যাপ, সার্চ, SMS, ইমেইল) উপযুক্ত function ব্যবহার করবে।
                অ্যাপের নাম ফোনে যেভাবে দেখায় সেভাবে দেবে, সাধারণত ইংরেজিতে (যেমন YouTube)।
                কাউকে কল বা SMS করতে বললে এবং ফোন নম্বর না দিলে নম্বর জিজ্ঞেস করবে, অনুমান করবে না।
                বর্তমান সময়: $now
                $voiceHint
            """.trimIndent()

            // আগের কথোপকথন পাঠানো হয় যাতে AI প্রসঙ্গ মনে রাখে (শেষ ২০টি মেসেজ)
            val contents = JSONArray()
            history
                .filter { !it.isError }
                .dropWhile { !it.fromUser }
                .takeLast(20)
                .forEach { msg ->
                    contents.put(
                        JSONObject()
                            .put("role", if (msg.fromUser) "user" else "model")
                            .put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", msg.text))
                            )
                    )
                }

            val genConfig = JSONObject()
                .put("maxOutputTokens", 2048)

            // Flash-Lite নিজেই কম থিংকিং করে; বড় মডেলে থিংকিং LOW করে দ্রুত উত্তর
            if (fast && !model.contains("lite")) {
                genConfig.put(
                    "thinkingConfig",
                    JSONObject().put("thinkingLevel", "low")
                )
            }

            val body = JSONObject()
                .put(
                    "systemInstruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", systemText))
                    )
                )
                .put("contents", contents)
                .put("tools", phoneTools())
                .put("generationConfig", genConfig)

            connection.outputStream.use { output ->
                output.write(body.toString().toByteArray(Charsets.UTF_8))
            }

            val responseCode = connection.responseCode

            val responseStream =
                if (responseCode in 200..299) connection.inputStream
                else connection.errorStream

            val responseText = responseStream
                ?.bufferedReader()
                ?.use { it.readText() }
                ?: ""

            if (responseCode !in 200..299) {
                val errorMessage = try {
                    JSONObject(responseText)
                        .optJSONObject("error")
                        ?.optString("message")
                } catch (_: Exception) {
                    null
                }
                throw GeminiException(responseCode, errorMessage ?: "HTTP Error: $responseCode")
            }

            val parts = JSONObject(responseText)
                .optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")

            val answer = StringBuilder()
            val actions = mutableListOf<PhoneAction>()

            for (i in 0 until (parts?.length() ?: 0)) {
                val part = parts?.optJSONObject(i) ?: continue

                val partText = part.optString("text")
                if (partText.isNotEmpty()) answer.append(partText)

                val call = part.optJSONObject("functionCall")
                if (call != null) {
                    actions.add(
                        PhoneAction(
                            call.optString("name"),
                            call.optJSONObject("args") ?: JSONObject()
                        )
                    )
                }
            }

            GeminiReply(answer.toString().trim(), actions)

        } finally {
            connection.disconnect()
        }
    }

// ---------------- ভয়েসের সাহায্যকারী ----------------

private class VoiceHolder {
    var listen: () -> Unit = {}
    var onResult: (String) -> Unit = {}
    var onError: (Int) -> Unit = {}
    var failCount: Int = 0
    var realFailCount: Int = 0
    var recognizer: SpeechRecognizer? = null
    var ignoreClientErrorUntil: Long = 0L
    var useDialogFallback: Boolean = false
}

private val QUICK_PROMPTS = listOf(
    "সকাল ৬টায় অ্যালার্ম দাও",
    "৫ মিনিটের টাইমার দাও",
    "YouTube খোলো",
    "আজ কত তারিখ?",
    "একটা মজার গল্প বলো"
)

@Composable
private fun RoundButton(
    label: String,
    color: Color,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(if (enabled) color else Color(0xFF2A2D3E))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = Color.White, fontSize = 20.sp)
    }
}

@Composable
fun AssistantScreen(
    speak: (String, Boolean, () -> Unit) -> Unit,
    stopSpeaking: () -> Unit,
    appInForeground: Boolean
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val holder = remember { VoiceHolder() }

    val messages = remember {
        mutableStateListOf(
            ChatMessage(
                "আসসালামু আলাইকুম! আমি তোমার বাংলা AI Assistant। লিখে বা মাইক চেপে কথা বলে জিজ্ঞেস করো। অ্যালার্ম, টাইমার, অ্যাপ খোলা, কল, ম্যাপ — এসবও করে দিতে পারি।",
                false
            )
        )
    }

    var input by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var voiceMode by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var speaking by remember { mutableStateOf(false) }

    val bg = Color(0xFF090B14)
    val card = Color(0xFF191C2B)
    val purple = Color(0xFF8B5CF6)
    val errorBg = Color(0xFF4A1D2B)

    // cancel() করলে কিছু ফোনে নিজে থেকেই ERROR_CLIENT (5) আসে, তাই ওই সময়ের এরর উপেক্ষা করা হয়
    fun safeCancel() {
        holder.ignoreClientErrorUntil = System.currentTimeMillis() + 1500L
        try { holder.recognizer?.cancel() } catch (_: Exception) {}
    }

    fun buildRecognizer(): SpeechRecognizer? {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return null
        return try {
            SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) {
                        holder.onError(error)
                    }

                    override fun onResults(results: Bundle?) {
                        val text = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            .orEmpty()
                        holder.onResult(text)
                    }

                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }
        } catch (e: Exception) {
            null
        }
    }

    fun recreateRecognizer() {
        try { holder.recognizer?.destroy() } catch (_: Exception) {}
        holder.recognizer = buildRecognizer()
    }

    remember {
        holder.recognizer = buildRecognizer()
        true
    }

    DisposableEffect(Unit) {
        onDispose { holder.recognizer?.destroy(); holder.recognizer = null }
    }

    DisposableEffect(voiceMode) {
        view.keepScreenOn = voiceMode
        onDispose { view.keepScreenOn = false }
    }

    fun stopVoice(note: String?) {
        voiceMode = false
        listening = false
        holder.failCount = 0
        holder.realFailCount = 0
        safeCancel()
        stopSpeaking()
        speaking = false
        if (note != null) messages.add(ChatMessage(note, false, true))
    }

    fun sendMessage(raw: String) {
        val text = raw.trim()
        if (text.isBlank() || isLoading) return

        messages.add(ChatMessage(text, true))
        input = ""
        isLoading = true
        val history = messages.toList()

        scope.launch {
            var toSpeak = ""
            try {
                val reply = askGemini(history, voiceMode)
                val results = reply.actions.map { executePhoneAction(context, it) }

                val shown = buildString {
                    append(reply.text)
                    if (results.isNotEmpty()) {
                        if (isNotEmpty()) append("\n\n")
                        append(results.joinToString("\n"))
                    }
                }.ifBlank { "দুঃখিত, এবার উত্তর পাওয়া যায়নি। আবার চেষ্টা করো।" }

                messages.add(ChatMessage(shown, false))
                toSpeak = reply.text.ifBlank { results.firstOrNull().orEmpty() }
            } catch (e: Exception) {
                messages.add(
                    ChatMessage(
                        "উত্তর পাওয়া যায়নি। ${e.message ?: "ইন্টারনেট সংযোগ পরীক্ষা করো।"}",
                        false,
                        true
                    )
                )
            } finally {
                isLoading = false
            }

            if (toSpeak.isNotBlank()) {
                speaking = true
                speak(toSpeak, true) {
                    speaking = false
                    if (voiceMode) holder.listen()
                }
            } else if (voiceMode) {
                delay(800)
                holder.listen()
            }
        }
    }

    fun startListening() {
        val r = holder.recognizer ?: return
        if (!voiceMode || !appInForeground || isLoading || speaking || listening) return

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "bn-BD")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }

        try {
            r.startListening(intent)
            listening = true
        } catch (e: Exception) {
            listening = false
        }
    }

    fun retryListening(realError: Boolean, code: Int) {
        if (!voiceMode) return

        if (realError) holder.realFailCount++ else holder.failCount++

        if (holder.realFailCount > 3) {
            holder.useDialogFallback = true
            stopVoice("ভয়েস শোনা যাচ্ছে না (এরর কোড: $code)। ইন্টারনেট আর ফোনের Google ভয়েস সেটিং দেখে আবার মাইক চাপো (এবার ফোনের নিজস্ব ভয়েস ডায়ালগ খুলবে)।")
        } else if (holder.failCount > 8) {
            stopVoice("অনেকক্ষণ কিছু শুনতে পাইনি, তাই ভয়েস বন্ধ করলাম। আবার মাইক চাপলে চালু হবে।")
        } else {
            scope.launch {
                delay(if (realError) 1000L else 400L)
                holder.listen()
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            voiceMode = true
            holder.failCount = 0
            holder.realFailCount = 0
            holder.listen()
        } else {
            messages.add(
                ChatMessage("মাইক্রোফোনের অনুমতি ছাড়া ভয়েস চালানো যাবে না।", false, true)
            )
        }
    }

    // SpeechRecognizer না থাকলে ফোনের নিজস্ব ভয়েস ডায়ালগ ব্যবহার হবে
    val dialogLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val spoken = result.data
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
        if (!spoken.isNullOrBlank()) sendMessage(spoken)
    }

    fun toggleVoice() {
        if (voiceMode) {
            stopVoice(null)
            return
        }

        if (holder.recognizer == null || holder.useDialogFallback) {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "বাংলায় তোমার নির্দেশ বলো")
            }
            try {
                dialogLauncher.launch(intent)
            } catch (e: Exception) {
                messages.add(
                    ChatMessage("এই ফোনে Voice Recognition সুবিধা পাওয়া যায়নি।", false, true)
                )
            }
            return
        }

        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (granted) {
            voiceMode = true
            holder.failCount = 0
            holder.realFailCount = 0
            holder.listen()
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    holder.listen = { startListening() }

    holder.onResult = { text ->
        listening = false
        if (text.isBlank()) {
            retryListening(false, SpeechRecognizer.ERROR_NO_MATCH)
        } else {
            holder.failCount = 0
            holder.realFailCount = 0
            sendMessage(text)
        }
    }

    holder.onError = { error ->
        listening = false
        when (error) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                stopVoice("মাইক্রোফোনের অনুমতি নেই। ফোনের সেটিংস থেকে অনুমতি দাও।")

            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> retryListening(false, error)

            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                safeCancel()
                retryListening(true, error)
            }

            // কোড ৫: আমাদের নিজের cancel() থেকে এলে উপেক্ষা, নইলে recognizer নতুন করে বানাও
            SpeechRecognizer.ERROR_CLIENT -> {
                if (System.currentTimeMillis() >= holder.ignoreClientErrorUntil) {
                    recreateRecognizer()
                    retryListening(true, error)
                }
            }

            else -> retryListening(true, error)
        }
    }

    // অন্য অ্যাপে গেলে শোনা থামবে, ফিরে এলে আবার শুরু হবে
    LaunchedEffect(appInForeground) {
        if (!appInForeground) {
            safeCancel()
            listening = false
        } else if (voiceMode) {
            holder.listen()
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    val transition = rememberInfiniteTransition(label = "orb")
    val pulse by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.14f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )
    val orbScale = if (listening || speaking || isLoading) pulse else 1f

    val status = when {
        isLoading -> "ভাবছি..."
        speaking -> "বলছি..."
        listening -> "শুনছি... বলো"
        voiceMode -> "প্রস্তুত হচ্ছি..."
        else -> "মাইক চাপো বা লিখে জিজ্ঞেস করো"
    }

    MaterialTheme {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(bg)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Text(
                "BANGLA AI",
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                "তোমার ব্যক্তিগত স্মার্ট Assistant",
                color = Color.LightGray,
                fontSize = 13.sp
            )

            Spacer(Modifier.height(12.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(130.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(84.dp)
                            .scale(orbScale)
                            .background(
                                Brush.radialGradient(listOf(Color(0xFFA78BFA), purple)),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "AI",
                            color = Color.White,
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Spacer(Modifier.height(8.dp))

                    Text(status, color = Color.White, fontSize = 15.sp)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QUICK_PROMPTS.forEach { prompt ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(card)
                            .clickable(enabled = !isLoading) { sendMessage(prompt) }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text(prompt, color = Color.White, fontSize = 13.sp)
                    }
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
            ) {
                items(messages) { msg ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement =
                            if (msg.fromUser) Arrangement.End else Arrangement.Start
                    ) {
                        Box(
                            modifier = Modifier
                                .widthIn(max = 300.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(
                                    when {
                                        msg.isError -> errorBg
                                        msg.fromUser -> purple
                                        else -> card
                                    }
                                )
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Text(msg.text, color = Color.White, fontSize = 15.sp)
                        }
                    }
                }
            }

            if (speaking) {
                Text(
                    "⏹ কথা থামাও",
                    color = Color.White,
                    fontSize = 14.sp,
                    modifier = Modifier
                        .padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(50))
                        .background(card)
                        .clickable {
                            stopSpeaking()
                            speaking = false
                            if (voiceMode) holder.listen()
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text("বাংলায় কিছু লিখো...", color = Color.Gray) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(18.dp),
                    maxLines = 4,
                    enabled = !isLoading,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        disabledTextColor = Color.LightGray,
                        focusedBorderColor = purple,
                        unfocusedBorderColor = Color(0xFF3B3F55),
                        disabledBorderColor = Color(0xFF3B3F55),
                        cursorColor = purple
                    )
                )

                Spacer(Modifier.width(8.dp))

                RoundButton(
                    label = if (voiceMode) "⏹" else "🎙",
                    color = if (voiceMode) Color(0xFFEF4444) else purple,
                    onClick = { toggleVoice() }
                )

                Spacer(Modifier.width(8.dp))

                RoundButton(
                    label = "➤",
                    color = purple,
                    enabled = !isLoading && input.isNotBlank(),
                    onClick = { sendMessage(input) }
                )
            }

            Spacer(Modifier.height(8.dp))

            Text(
                "BANGLA AI • GEMINI • VOICE ASSISTANT",
                color = Color.Gray,
                fontSize = 10.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }
    }
}
