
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
import java.util.Locale

class MainActivity : ComponentActivity() {

    private var tts: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale("bn", "BD")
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

@Composable
fun AssistantScreen(speak: (String) -> Unit) {

    var message by remember { mutableStateOf("") }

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
        if (message.isNotBlank()) {
            val userText = message.trim()

            messages.add("তুমি: $userText")

            val reply =
                "তোমার কথা শুনেছি। Gemini AI সংযোগ পরবর্তী ধাপে যুক্ত হবে।"

            messages.add("AI: $reply")
            speak(reply)

            message = ""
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
                Column(horizontalAlignment = Alignment.CenterHorizontally) {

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
                        "আমি তোমার কথা শুনছি",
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
                    singleLine = false
                )

                Spacer(Modifier.width(6.dp))

                Button(
                    onClick = { sendMessage() },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = purple
                    ),
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Text("➤")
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
                "BANGLA AI • VOICE • SMART ASSISTANT",
                color = Color.Gray,
                fontSize = 10.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }
    }
}
