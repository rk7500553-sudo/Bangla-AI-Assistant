
package com.banglaai.assistant

import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
                    tts?.speak(
                        text,
                        TextToSpeech.QUEUE_FLUSH,
                        null,
                        "assistant_reply"
                    )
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

private suspend fun askGemini(prompt: String): String =
    withContext(Dispatchers.IO) {

        val apiKey = BuildConfig.GEMINI_API_KEY

        if (apiKey.isBlank()) {
            return@withContext "Gemini API Key পাওয়া যায়নি। GitHub Secret পরীক্ষা করো।"
        }

        val url = URL(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent"
        )

        val connection = url.openConnection() as HttpURLConnection

        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 20000
            connection.readTimeout = 60000
            connection.doOutput = true

            connection.setRequestProperty(
                "Content-Type",
                "application/json"
            )

            connection.setRequestProperty(
                "x-goog-api-key",
                apiKey
            )

            val systemText = """
                তুমি একজন বুদ্ধিমান বাংলা AI Assistant।
                সবসময় সহজ, সুন্দর ও স্বাভাবিক বাংলায় উত্তর দেবে।
                ব্যবহারকারীর প্রশ্ন ভালোভাবে বুঝে সঠিক ও সহায়ক উত্তর দেবে।
                প্রয়োজন হলে ধাপে ধাপে বুঝিয়ে দেবে।
                ব্যবহারকারী ইংরেজিতে চাইলে ইংরেজিতে উত্তর দিতে পারবে।
            """.trimIndent()

            val body = JSONObject().apply {

                put(
                    "systemInstruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(
                            JSONObject().put("text", systemText)
                        )
                    )
                )

                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put("role", "user").put(
                            "parts",
                            JSONArray().put(
                                JSONObject().put("text", prompt)
                            )
                        )
                    )
                )

                put(
                    "generationConfig",
                    JSONObject().apply {
                        put("temperature", 0.7)
                        put("maxOutputTokens", 1000)
                    }
                )
            }

            connection.outputStream.use { output ->
                output.write(body.toString().toByteArray(Charsets.UTF_8))
            }

            val responseCode = connection.responseCode

            val responseStream =
                if (responseCode in 200..299) {
                    connection.inputStream
                } else {
                    connection.errorStream
                }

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

                throw Exception(
                    errorMessage ?: "HTTP Error: $responseCode"
                )
            }

            val response = JSONObject(responseText)

            val parts = response
                .optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")

            val answer = buildString {
                for (i in 0 until (parts?.length() ?: 0)) {
                    append(
                        parts?.optJSONObject(i)
                            ?.optString("text")
                            .orEmpty()
                    )
                }
            }.trim()

            if (answer.isBlank()) {
                "দুঃখিত, এবার উত্তর পাওয়া যায়নি। আবার চেষ্টা করো।"
            } else {
                answer
            }

        } finally {
            connection.disconnect()
        }
    }

@Composable
fun AssistantScreen(speak: (String) -> Unit) {

    var message by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()

    val messages = remember {
        mutableStateListOf(
            "AI: আসসালামু আলাইকুম! আমি তোমার বাংলা AI Assistant।"
        )
    }

    val bg = Color(0xFF090B14)
    val purple = Color(0xFF8B5CF6)

    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->

        val spokenText = result.data
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()

        if (!spokenText.isNullOrBlank()) {
            message = spokenText
        }
    }

    fun sendMessage() {
        if (message.isNotBlank() && !isLoading) {

            val userText = message.trim()

            messages.add("তুমি: $userText")

            message = ""
            isLoading = true

            scope.launch {
                try {
                    val reply = askGemini(userText)

                    messages.add("AI: $reply")
                    speak(reply)

                } catch (e: Exception) {

                    messages.add(
                        "AI: উত্তর পাওয়া যায়নি। ${e.message ?: "ইন্টারনেট সংযোগ পরীক্ষা করো।"}"
                    )

                } finally {
                    isLoading = false
                }
            }
        }
    }

    MaterialTheme {

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(bg)
                .padding(18.dp)
        ) {

            Text(
                "BANGLA AI",
                color = Color.White,
                fontSize = 27.sp
            )

            Text(
                "তোমার ব্যক্তিগত স্মার্ট Assistant",
                color = Color.LightGray,
                fontSize = 14.sp
            )

            Spacer(Modifier.height(25.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .sizeIn(minHeight = 150.dp),
                contentAlignment = Alignment.Center
            ) {

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {

                    Box(
                        modifier = Modifier
                            .size(115.dp)
                            .background(purple, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "AI",
                            color = Color.White,
                            fontSize = 42.sp
                        )
                    }

                    Spacer(Modifier.height(12.dp))

                    Text(
                        if (isLoading) "AI উত্তর তৈরি করছে..."
                        else "আমি তোমার কথা শুনছি",
                        color = Color.White,
                        fontSize = 18.sp
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            Text(
                "CONVERSATION",
                color = Color.LightGray,
                fontSize = 12.sp
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {

                items(messages) { item ->

                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 5.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = Color(0xFF191C2B)
                        )
                    ) {

                        Text(
                            item,
                            color = Color.White,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {

                OutlinedTextField(
                    value = message,
                    onValueChange = { message = it },
                    placeholder = {
                        Text("বাংলায় কিছু লিখো...")
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(18.dp),
                    singleLine = false,
                    enabled = !isLoading
                )

                Spacer(Modifier.width(6.dp))

                Button(
                    onClick = { sendMessage() },
                    enabled = !isLoading,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = purple
                    ),
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Text(if (isLoading) "..." else "➤")
                }
            }

            Spacer(Modifier.height(12.dp))

            Button(
                onClick = {

                    val intent = Intent(
                        RecognizerIntent.ACTION_RECOGNIZE_SPEECH
                    ).apply {

                        putExtra(
                            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                        )

                        putExtra(
                            RecognizerIntent.EXTRA_LANGUAGE,
                            "bn-BD"
                        )

                        putExtra(
                            RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE,
                            "bn-BD"
                        )

                        putExtra(
                            RecognizerIntent.EXTRA_PROMPT,
                            "বাংলায় তোমার নির্দেশ বলো"
                        )
                    }

                    try {
                        voiceLauncher.launch(intent)
                    } catch (e: Exception) {
                        messages.add(
                            "AI: এই ফোনে Voice Recognition সুবিধা পাওয়া যায়নি।"
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(55.dp),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = purple
                )
            ) {
                Text("🎙  কথা বলুন", fontSize = 17.sp)
            }

            Spacer(Modifier.height(12.dp))

            Text(
                "BANGLA AI • GEMINI • VOICE ASSISTANT",
                color = Color.Gray,
                fontSize = 10.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }
    }
}
