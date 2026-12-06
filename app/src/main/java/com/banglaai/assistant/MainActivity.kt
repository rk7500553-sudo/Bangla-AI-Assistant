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
    "gemini-3.8-flash",
    "gemini-3.7-flash",
    "gemini-2.5-flash"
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

    for (model in GEMINI_MODELS) {
        for (attempt in 1..2) {
            try {
                return callGemini(model, apiKey, history, voiceMode)
            } catch (e: GeminiException) {
                lastError = e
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

    throw lastError ?: Exception("অজানা সমস্যা হয়েছে।")
}

private suspend fun callGemini(
    model: String,
    apiKey: String,
    history: List<ChatMessage>,
    voiceMode: Boolean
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
             
