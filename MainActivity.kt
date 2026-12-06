package com.banglaai.assistant

import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class ChatMessage(
    val text: String,
    val fromUser: Boolean,
    val isError: Boolean = false
)

class MainActivity : ComponentActivity() {

    private var tts: TextToSpeech? = null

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
            }
        }

        setContent {
            AssistantScreen(
                speak = { text ->
                    // Markdown চিহ্ন বাদ দিয়ে পড়ে শোনানো
                    val clean = text.replace(Regex("[*#`_>~]"), "")
                    tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "assistant_reply")
                }
            )
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}

private const val GEMINI_MODEL = "gemini-3.8-flash"

private suspend fun askGemini(history: List<ChatMessage>): String =
    withContext(Dispatchers.IO) {

        val apiKey = BuildConfig.GEMINI_API_KEY

        if (apiKey.isBlank()) {
            return@withContext "Gemini API Key পাওয়া যায়নি। GitHub Secret (GEMINI_API_KEY) পরীক্ষা করো।"
        }

        val url = URL(
            "https://generativelanguage.googleapis.com/v1beta/models/$GEMINI_MODEL:generateContent"
        )

        val connection = url.openConnection() as HttpURLConnection

        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 20000
            connection.readTimeout = 60000
            connection.doOutput = true

            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("x-goog-api-key", apiKey)

            val systemText = """
                তুমি একজন বুদ্ধিমান বাংলা AI Assistant।
                সবসময় সহজ, সুন্দর ও স্বাভাবিক বাংলায় উত্তর দেবে।
                ব্যবহারকারীর প্রশ্ন ভালোভাবে বুঝে সঠিক ও সহায়ক উত্তর দেবে।
                প্রয়োজন হলে ধাপে ধাপে বুঝিয়ে দেবে।
                ব্যবহারকারী ইংরেজিতে চাইলে ইংরেজিতে উত্তর দিতে পারবে।
                Markdown চিহ্ন (যেমন ** বা #) ব্যবহার করবে না, সাধারণ লেখায় উত্তর দেবে।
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

            val body = JSONObject().apply {
                put(
                    "systemInstruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", systemText))
                    )
                )
                put("contents", contents)
                put(
                    "generationConfig",
                    JSONObject().apply {
                        put("temperature", 0.7)
                        put("maxOutputTokens", 2048)
                    }
                )
            }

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
                } catch (e: Exception) {
                    null
                }

                throw Exception(errorMessage ?: "HTTP Error: $responseCode")
            }

            val response = JSONObject(responseText)

            val parts = response
                .optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")

            val answer = buildString {
                for (i in 0 until (parts?.length() ?: 0)) {
                    append(parts?.optJSONObject(i)?.optString("text").orEmpty())
                }
            }.trim()

            answer.ifBlank { "দুঃখিত, এবার উত্তর পাওয়া যায়নি। আবার চেষ্টা করো।" }

        } finally {
            connection.disconnect()
        }
    }

@Composable
fun AssistantScreen(speak: (String) -> Unit) {

    var message by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val messages = remember {
        mutableStateListOf(
            ChatMessage("আসসালামু আলাইকুম! আমি তোমার বাংলা AI Assistant।", fromUser = false)
        )
    }

    val bg = Color(0xFF090B14)
    val purple = Color(0xFF8B5CF6)
    val userBubble = Color(0xFF3B2A7A)
    val aiBubble = Color(0xFF191C2B)

    // নতুন মেসেজ এলে নিচে স্ক্রল
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    fun sendMessage(text: String) {
        val userText = text.trim()
        if (userText.isBlank() || isLoading) return

        messages.add(ChatMessage(userText, fromUser = true))
        message = ""
        isLoading = true

        val snapshot = messages.toList()

        scope.launch {
            try {
                val reply = askGemini(snapshot)
                messages.add(ChatMessage(reply, fromUser = false))
                speak(reply)
            } catch (e: Exception) {
                messages.add(
                    ChatMessage(
                        "উত্তর পাওয়া যায়নি। ${e.message ?: "ইন্টারনেট সংযোগ পরীক্ষা করো।"}",
                        fromUser = false,
                        isError = true
                    )
                )
            } finally {
                isLoading = false
            }
        }
    }

    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val spokenText = result.data
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()

        if (!spokenText.isNullOrBlank()) {
            sendMessage(spokenText) // বলার পর সরাসরি পাঠিয়ে দেয়
        }
    }

    MaterialTheme {

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(bg)
                .safeDrawingPadding() // status bar, nav bar ও কীবোর্ডের জায়গা ছেড়ে দেয়
                .padding(18.dp)
        ) {

            Text("BANGLA AI", color = Color.White, fontSize = 27.sp)

            Text(
                "তোমার ব্যক্তিগত স্মার্ট Assistant",
                color = Color.LightGray,
                fontSize = 14.sp
            )

            Spacer(Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .background(purple, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text("AI", color = Color.White, fontSize = 18.sp)
                }

                Spacer(Modifier.width(12.dp))

                Text(
                    if (isLoading) "AI উত্তর তৈরি করছে..." else "বলো, আমি শুনছি",
                    color = Color.White,
                    fontSize = 16.sp
                )
            }

            Spacer(Modifier.height(12.dp))

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                items(messages) { item ->

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement =
                            if (item.fromUser) Arrangement.End else Arrangement.Start
                    ) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth(0.85f)
                                .padding(vertical = 5.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = when {
                                    item.isError -> Color(0xFF4A1D1D)
                                    item.fromUser -> userBubble
                                    else -> aiBubble
                                }
                            )
                        ) {
                            Text(
                                item.text,
                                color = Color.White,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {

                OutlinedTextField(
                    value = message,
                    onValueChange = { message = it },
                    placeholder = { Text("বাংলায় কিছু লিখো...") },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(18.dp),
                    maxLines = 4,
                    enabled = !isLoading,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedPlaceholderColor = Color.Gray,
                        unfocusedPlaceholderColor = Color.Gray,
                        focusedBorderColor = purple,
                        unfocusedBorderColor = Color.DarkGray,
                        disabledTextColor = Color.Gray,
                        cursorColor = purple
                    )
                )

                Spacer(Modifier.width(6.dp))

                Button(
                    onClick = { sendMessage(message) },
                    enabled = !isLoading && message.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = purple),
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Text(if (isLoading) "..." else "➤")
                }
            }

            Spacer(Modifier.height(10.dp))

            Button(
                onClick = {
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(
                            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                        )
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "bn-BD")
                        putExtra(RecognizerIntent.EXTRA_PROMPT, "বাংলায় তোমার নির্দেশ বলো")
                    }

                    try {
                        voiceLauncher.launch(intent)
                    } catch (e: Exception) {
                        messages.add(
                            ChatMessage(
                                "এই ফোনে Voice Recognition সুবিধা পাওয়া যায়নি।",
                                fromUser = false,
                                isError = true
                            )
                        )
                    }
                },
                enabled = !isLoading,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(55.dp),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(containerColor = purple)
            ) {
                Text("🎙  কথা বলুন", fontSize = 17.sp)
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
